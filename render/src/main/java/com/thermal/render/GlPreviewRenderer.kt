package com.thermal.render

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLES30
import android.util.Log
import android.view.Surface
import com.thermal.core.PaletteId
import com.thermal.core.ThermalFrame
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * GL preview renderer (GLES 3 context, GLSL ES 1.00 shaders — legal on GLES 3.0).
 *
 * Contract (steer-fixed):
 *  - constructor(initial: PaletteId? = null)
 *  - submitFrame(frame: ThermalFrame?) only stores the frame (drop-oldest).
 *  - updatePalette(id: PaletteId?) only records the pending palette.
 *  All GL work happens in the Renderer callbacks.
 */
class GlPreviewRenderer(private val initialPalette: PaletteId? = null) {
    companion object {
        private const val TAG = "GlPreviewRenderer"
        // GLSL ES 1.00 (no version line). texture2D / attribute / varying are ES 1.00 features.
        private const val VS = "attribute vec2 aPos;\n" +
                "attribute vec2 aTex;\n" +
                "varying vec2 vTex;\n" +
                "void main(){\n" +
                "  vTex = aTex;\n" +
                "  gl_Position = vec4(aPos, 0.0, 1.0);\n" +
                "}"
        private const val FS = "precision mediump float;\n" +
                "varying vec2 vTex;\n" +
                "uniform sampler2D uSrc;\n" +
                "uniform sampler2D uLut;\n" +
                "uniform vec2 uWin;\n" +
                "uniform vec2 uIso;\n" +
                "void main(){\n" +
                "  float t0 = texture2D(uSrc, vTex).r;\n" +
                "  float t = t0;\n" +
                "  if (uWin.y > uWin.x) {\n" +
                "    t = clamp((t0 - uWin.x) / (uWin.y - uWin.x), 0.0, 1.0);\n" +
                "  }\n" +
                "  vec4 c = texture2D(uLut, vec2(t, 0.5));\n" +
                "  if (uIso.y > uIso.x && t0 >= uIso.x && t0 <= uIso.y) {\n" +
                "    c.rgb = mix(c.rgb, vec3(0.0, 0.55, 1.0), 0.55);\n" +
                "  }\n" +
                "  gl_FragColor = vec4(c.rgb, 1.0);\n" +
                "}"
    }

    // ---- non-GL API state ----
    private val pendingFrame = AtomicReference<ThermalFrame?>(null)
    @Volatile
    private var pendingPaletteId: PaletteId? = null
    @Volatile
    private var appliedPaletteId: PaletteId? = null
    private var paletteRequestNanos = 0L
    // 显示量程（0..1 归一化 Y 比例；lo<hi 生效，否则不启用）与等温区间
    @Volatile private var winLo = 0f
    @Volatile private var winHi = 0f
    @Volatile private var isoLo = 0f
    @Volatile private var isoHi = 0f
    @Volatile private var rangeDirty = false

    // ---- GL state ----
    private var hasGL = false
    private var failed = false
    private var grayTexId = -1
    private var lutTexId = -1
    private var programId = -1
    private var uSrcLoc = -1
    private var uLutLoc = -1
    private var uWinLoc = -1
    private var uIsoLoc = -1
    private var aPosLoc = -1
    private var aTexLoc = -1
    private var grayWidth = -1
    private var grayHeight = -1
    private var lastFrame: ThermalFrame? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    private var surfaceCreatedCount = 0
    // per-second fps accounting (one log line per wall-clock second)
    private val fpsRecvTotal = java.util.concurrent.atomic.AtomicInteger(0)
    private val fpsRenderTotal = java.util.concurrent.atomic.AtomicInteger(0)
    private val fpsDropTotal = java.util.concurrent.atomic.AtomicInteger(0)
    private var lastFpsSecond = -1L
    private var fpsWindowStartMs = 0L

    // vertex buffer (kept alive for the life of the context)
    private var vertexBuf: ByteBuffer? = null
    // reusable direct buffer for gray texture uploads
    private var grayUploadBuf: ByteBuffer? = null

    init {
        pendingPaletteId = initialPalette
        appliedPaletteId = initialPalette
        paletteRequestNanos = 0L
    }

    // ---- contract API ----
    fun submitFrame(frame: ThermalFrame?) {
        // drop-oldest: only the latest pending frame is kept.
        // Copy the Y plane so the GL thread never sees a tearing buffer.
        // drop 触发条件：submitFrame 被调用时已存在 pending 帧（drop-oldest 策略，
        // 只保留最新 pending 帧；队列满即丢弃旧帧，计入 drop）
        if (pendingFrame.get() != null) {
            fpsDropTotal.incrementAndGet()
        }
        if (frame != null) {
            fpsRecvTotal.incrementAndGet()
        }
        pendingFrame.set(frame?.copy(y = frame.y.copyOf()))
        synchronized(lock) { lock.notifyAll() }
    }

    fun updatePalette(id: PaletteId?) {
        if (id != null && id != appliedPaletteId) {
            paletteRequestNanos = System.nanoTime()
        }
        pendingPaletteId = id
        synchronized(lock) { lock.notifyAll() }
    }

    /** alias for updatePalette */
    fun setPalette(id: PaletteId?) = updatePalette(id)

    /** 显示量程（0..1 归一化比例）。lo >= hi 表示不启用量程（自动）。 */
    fun setDisplayWindow(lo: Float, hi: Float) {
        winLo = lo
        winHi = hi
        rangeDirty = true
        synchronized(lock) { lock.notifyAll() }
    }

    /** 等温高亮区间（0..1 归一化比例）。lo >= hi 表示关闭。 */
    fun setIsotherm(lo: Float, hi: Float) {
        isoLo = lo
        isoHi = hi
        rangeDirty = true
        synchronized(lock) { lock.notifyAll() }
    }

    // ---- EGL / render thread state ----
    private val lock = Object()
    @Volatile
    private var running = false
    private var renderThread: Thread? = null
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var eglConfig: EGLConfig? = null
    private var windowSurface: Surface? = null
    @Volatile
    private var sizeDirty = false
    private var startSurfaceTexture: SurfaceTexture? = null

    // ---- TextureView entry points (switch over from GLSurfaceView) ----

    fun start(st: SurfaceTexture, width: Int, height: Int) {
        synchronized(lock) {
            if (running) return
            startSurfaceTexture = st
            surfaceWidth = width
            surfaceHeight = height
            running = true
            val t = Thread({ renderLoop() }, "GlPreviewRender")
            renderThread = t
            t.start()
        }
    }

    fun resize(width: Int, height: Int) {
        synchronized(lock) {
            surfaceWidth = width
            surfaceHeight = height
            sizeDirty = true
            lock.notifyAll()
        }
    }

    fun release() {
        val t: Thread?
        synchronized(lock) {
            running = false
            lock.notifyAll()
            t = renderThread
            renderThread = null
        }
        try {
            t?.join(2000)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    private fun initEgl(st: SurfaceTexture): Boolean {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (eglDisplay == EGL14.EGL_NO_DISPLAY) {
            Log.e(TAG, "eglGetDisplay failed")
            return false
        }
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) {
            Log.e(TAG, "eglInitialize failed")
            return false
        }
        val cfgAttribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfig = IntArray(1)
        if (!EGL14.eglChooseConfig(eglDisplay, cfgAttribs, 0, configs, 0, 1, numConfig, 0) || numConfig[0] <= 0) {
            Log.e(TAG, "eglChooseConfig failed")
            return false
        }
        eglConfig = configs[0]
        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)
        if (eglContext == EGL14.EGL_NO_CONTEXT) {
            Log.e(TAG, "eglCreateContext failed")
            return false
        }
        windowSurface = Surface(st)
        eglSurface = EGL14.eglCreateWindowSurface(eglDisplay, eglConfig, windowSurface, intArrayOf(EGL14.EGL_NONE), 0)
        if (eglSurface == EGL14.EGL_NO_SURFACE) {
            Log.e(TAG, "eglCreateWindowSurface failed")
            return false
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
            Log.e(TAG, "eglMakeCurrent failed")
            return false
        }
        return true
    }

    private fun destroyEgl() {
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        eglSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        windowSurface?.release()
        windowSurface = null
    }

    private fun renderLoop() {
        val st = synchronized(lock) { startSurfaceTexture }
        if (st == null || !initEgl(st)) {
            Log.e(TAG, "EGL init failed")
            return
        }
        try {
            // context (re)creation: reset all GL state
            hasGL = false
            failed = false
            grayTexId = -1
            lutTexId = -1
            programId = -1
            grayWidth = -1
            grayHeight = -1
            lastFrame = null
            vertexBuf = null
            grayUploadBuf = null
            appliedPaletteId = pendingPaletteId ?: initialPalette
            surfaceCreatedCount++
            Log.i(TAG, "onSurfaceCreated #$surfaceCreatedCount")
            initGL()
            synchronized(lock) {
                while (running) {
                    val frame = pendingFrame.get()
                    val palDirty = pendingPaletteId != null && pendingPaletteId != appliedPaletteId
                    if (frame == null && !palDirty && !sizeDirty && !rangeDirty) {
                        try {
                            lock.wait(200)
                        } catch (e: InterruptedException) {
                            Thread.currentThread().interrupt()
                            break
                        }
                        continue
                    }
                    sizeDirty = false
                    rangeDirty = false
                    drawFrame()
                }
            }
        } finally {
            destroyEgl()
        }
    }

    private fun drawFrame() {
        if (!hasGL || failed) {
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            return
        }
        // fps accounting: emit exactly one line per wall-clock second
        emitFpsIfNeeded()
        // drop-oldest read: take the pending frame (if any)
        val frame = pendingFrame.getAndSet(null)
        if (frame != null) {
            ingestFrame(frame)
            lastFrame = frame
            fpsRenderTotal.incrementAndGet()
        }
        if (grayTexId < 0) {
            // no frame ingested yet: nothing to draw
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            EGL14.eglSwapBuffers(eglDisplay, eglSurface)
            return
        }
        // palette change handling (only the LUT texture is re-uploaded)
        val pal = pendingPaletteId
        if (pal != null && pal != appliedPaletteId) {
            appliedPaletteId = pal
            GLES20.glFinish()
            val t0 = System.nanoTime()
            applyPalette(pal)
            GLES20.glFinish()
            val applyMs = (System.nanoTime() - t0) / 1_000_000.0
            if (paletteRequestNanos != 0L) {
                val totalMs = (System.nanoTime() - paletteRequestNanos) / 1_000_000.0
                Log.i(TAG, String.format(Locale.US, "palette %s applied in total=%.1f ms, apply=%.1f ms", pal.name, totalMs, applyMs))
                paletteRequestNanos = 0L
            }
        }
        // per-frame: program, sampler uniforms, viewport, clear, draw
        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, grayTexId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glUniform1i(uSrcLoc, 0)
        GLES20.glUniform1i(uLutLoc, 1)
        if (uWinLoc >= 0) GLES20.glUniform2f(uWinLoc, winLo, winHi)
        if (uIsoLoc >= 0) GLES20.glUniform2f(uIsoLoc, isoLo, isoHi)
        setViewport()
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        EGL14.eglSwapBuffers(eglDisplay, eglSurface)
    }

    private fun emitFpsIfNeeded() {
        val sec = System.currentTimeMillis() / 1000
        if (sec != lastFpsSecond) {
            if (lastFpsSecond >= 0) {
                val elapsedMs = (System.currentTimeMillis() - fpsWindowStartMs)
                val secs = elapsedMs / 1000.0
                val avg = fpsRenderTotal.get() / secs
                Log.i(TAG, String.format(Locale.US, "GlPreview fps=%.1f, recv=%d, render=%d, drop=%d",
                    avg, fpsRecvTotal.get(), fpsRenderTotal.get(), fpsDropTotal.get()))
            }
            lastFpsSecond = sec
            fpsWindowStartMs = sec * 1000L
            fpsRecvTotal.set(0)
            fpsRenderTotal.set(0)
            fpsDropTotal.set(0)
        }
    }

    // ---- internals ----

    private fun initGL() {
        if (hasGL) return
        // hasGL is set to true only at the end; on failure onDrawFrame clears the screen.
        // GL_UNPACK_ALIGNMENT must be 1: 240-wide rows are not 4-byte aligned
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glClearColor(0f, 0f, 0f, 1f)

        try {
            // ---- shaders ----
            val vs = GLES20.glCreateShader(GLES20.GL_VERTEX_SHADER)
            GLES20.glShaderSource(vs, VS)
            GLES20.glCompileShader(vs)
            val vsParams = intArrayOf(0)
            GLES20.glGetShaderiv(vs, GLES20.GL_COMPILE_STATUS, vsParams, 0)
            if (vsParams[0] != 1) {
                throw IllegalStateException("vertex shader compile failed: " + GLES20.glGetShaderInfoLog(vs))
            }
            val fs = GLES20.glCreateShader(GLES20.GL_FRAGMENT_SHADER)
            GLES20.glShaderSource(fs, FS)
            GLES20.glCompileShader(fs)
            val fsParams = intArrayOf(0)
            GLES20.glGetShaderiv(fs, GLES20.GL_COMPILE_STATUS, fsParams, 0)
            if (fsParams[0] != 1) {
                throw IllegalStateException("fragment shader compile failed: " + GLES20.glGetShaderInfoLog(fs))
            }

            // ---- program ----
            val prog = GLES20.glCreateProgram()
            GLES20.glAttachShader(prog, vs)
            GLES20.glAttachShader(prog, fs)
            GLES20.glLinkProgram(prog)
            val progParams = intArrayOf(0)
            GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, progParams, 0)
            if (progParams[0] != 1) {
                throw IllegalStateException("program link failed: " + GLES20.glGetProgramInfoLog(prog))
            }
            GLES20.glUseProgram(prog)
            programId = prog

            // ---- attribute locations ----
            aPosLoc = GLES20.glGetAttribLocation(prog, "aPos")
            aTexLoc = GLES20.glGetAttribLocation(prog, "aTex")
            if (aPosLoc < 0 || aTexLoc < 0) {
                throw IllegalStateException("attribute location missing")
            }
            GLES20.glEnableVertexAttribArray(aPosLoc)
            GLES20.glEnableVertexAttribArray(aTexLoc)

            // ---- uniform locations ----
            uSrcLoc = GLES20.glGetUniformLocation(prog, "uSrc")
            uLutLoc = GLES20.glGetUniformLocation(prog, "uLut")
            uWinLoc = GLES20.glGetUniformLocation(prog, "uWin")
            uIsoLoc = GLES20.glGetUniformLocation(prog, "uIso")
            if (uSrcLoc < 0 || uLutLoc < 0) {
                throw IllegalStateException("uniform location missing")
            }

            // ---- vertex attributes: fullscreen quad, texcoords flipped (top -> v=0) ----
            // aPos: size=2, stride=16 bytes; aTex offset = 2 floats = 8 bytes
            vertexBuf = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder())
            val floats = floatArrayOf(
                -1f, 1f, 0f, 0f,
                1f, 1f, 1f, 0f,
                -1f, -1f, 0f, 1f,
                1f, -1f, 1f, 1f
            )
            val buf = vertexBuf!!
            for (i in 0 until 16) {
                buf.putFloat(floats[i])
            }
            buf.position(0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, 16, buf)
            buf.position(8)
            GLES20.glVertexAttribPointer(aTexLoc, 2, GLES20.GL_FLOAT, false, 16, buf)

            // ---- LUT texture: 256 x 1, GL_RGB / GL_UNSIGNED_BYTE ----
            val lutTex = IntArray(1)
            GLES20.glGenTextures(1, lutTex, 0)
            lutTexId = lutTex[0]
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            // seed from the applied palette (already recorded via appliedPaletteId)
            val seedPalette = appliedPaletteId ?: initialPalette
            val seedLut = lutFor(seedPalette)
            val seedBytes = ByteArray(768) { i -> seedLut[i].coerceIn(0, 255).toByte() }
            val seedBuf = ByteBuffer.allocateDirect(768).order(ByteOrder.nativeOrder())
            for (i in 0 until 768) {
                seedBuf.put(seedBytes[i])
            }
            seedBuf.position(0)
            seedBuf.limit(768)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, 6407 /*GL_RGB*/, 256, 1, 0, 6407 /*GL_RGB*/, 5121 /*GL_UNSIGNED_BYTE*/, seedBuf)
        } catch (e: Exception) {
            Log.e(TAG, "initGL failed: " + e.message, e)
            failed = true
            return
        }
        hasGL = true
    }

    /** PaletteId.NONE / null map to identity gray (i/3). */
    private fun lutFor(id: PaletteId?): IntArray {
        if (id == null || id == PaletteId.NONE) {
            return IntArray(768) { i -> (i / 3) }
        }
        val lut = LutBuilder.buildLut(id)
        if (lut.size < 768) {
            return IntArray(768) { i -> if (i < lut.size) lut[i] else 0 }
        }
        return lut
    }

    private fun ingestFrame(f: ThermalFrame) {
        // upload the gray (R8) texture: single channel (RED format)
        val sizeChanged = f.width * f.height != grayWidth * grayHeight
        if (grayTexId < 0 || sizeChanged) {
            if (grayTexId >= 0) {
                GLES20.glDeleteTextures(1, intArrayOf(grayTexId), 0)
            }
            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            grayTexId = tex[0]
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, grayTexId)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            // build a w*h byte buffer from the y plane (clamped)
            val sz = f.width * f.height
            if (grayUploadBuf == null || grayUploadBuf!!.capacity() < sz) {
                grayUploadBuf = ByteBuffer.allocateDirect(sz).order(ByteOrder.nativeOrder())
            }
            val buf = grayUploadBuf!!
            buf.position(0)
            val n = minOf(f.y.size, sz)
            buf.put(f.y, 0, n)
            buf.position(0)
            buf.limit(n)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_R8, f.width, f.height, 0, GLES30.GL_RED, 5121, buf)
            grayWidth = f.width
            grayHeight = f.height
        } else {
            // update in place; must bind the gray texture unit first
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, grayTexId)
            val sz = f.width * f.height
            if (grayUploadBuf == null || grayUploadBuf!!.capacity() < sz) {
                grayUploadBuf = ByteBuffer.allocateDirect(sz).order(ByteOrder.nativeOrder())
            }
            val buf = grayUploadBuf!!
            buf.position(0)
            val n = minOf(f.y.size, sz)
            buf.put(f.y, 0, n)
            buf.position(0)
            buf.limit(n)
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, f.width, f.height, GLES30.GL_RED, 5121, buf)
        }
    }

    private fun applyPalette(pal: PaletteId?) {
        if (pal == null) return
        // PaletteId.NONE / null map to identity gray (i/3)
        val lut = lutFor(pal)
        val bytes = ByteArray(768) { i -> lut[i].coerceIn(0, 255).toByte() }
        val buf = ByteBuffer.allocateDirect(768).order(ByteOrder.nativeOrder())
        for (i in 0 until 768) {
            buf.put(bytes[i])
        }
        buf.position(0)
        buf.limit(768)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTexId)
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, 256, 1, 6407 /*GL_RGB*/, 5121 /*GL_UNSIGNED_BYTE*/, buf)
    }

    private fun setViewport() {
        val f = lastFrame ?: return
        if (surfaceWidth <= 0 || surfaceHeight <= 0) return
        val s = minOf(surfaceWidth.toFloat() / f.width, surfaceHeight.toFloat() / f.height)
        val vw = (f.width * s).toInt()
        val vh = (f.height * s).toInt()
        if (vw <= 0 || vh <= 0) return
        val offX = ((surfaceWidth - vw) / 2f).toInt()
        val offY = ((surfaceHeight - vh) / 2f).toInt()
        GLES20.glViewport(offX, offY, vw, vh)
    }
}
