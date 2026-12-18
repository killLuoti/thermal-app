package com.thermal.ai

import android.content.Context
import android.util.Log
import com.thermal.analysis.RadiationParams
import com.thermal.analysis.pointTemperature
import com.thermal.core.ThermalFrame
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

/**
 * AI 推理管线（分项提示词 4）：
 *  - 模型来源通过 [ModelProvider] 抽象（默认 [PlaceholderModelProvider]，占位模型只用于打通管线）。
 *  - TFLite [Interpreter] 优先加载 GPU delegate；构造/分配/推理失败时降级到 CPU（多线程解释器）。
 *  - 推理在独立单线程 "AiInference" 上执行，[submit] 只投递最新帧（drop-oldest）并立即返回，
 *    与渲染线程/帧回调线程解耦，不阻塞预览。
 *  - 检测结果的温度来自辐射数据（pointTemperature），不从伪彩色反推。
 */
class InferencePipeline(
    private val context: Context,
    private val provider: ModelProvider = PlaceholderModelProvider()
) : AiEngine {

    companion object {
        private const val TAG = "AiPipeline"
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AiInference").apply { isDaemon = true }
    }
    private val pendingFrame = AtomicReference<ThermalFrame?>(null)
    private val scheduled = AtomicBoolean(false)
    private val latestRef = AtomicReference<List<AiDetection>>(emptyList())

    @Volatile
    var delegate: String = "none"
        private set
    @Volatile
    var modelName: String = "none"
        private set
    @Volatile
    var interpreterReady: Boolean = false
        private set
    @Volatile
    var lastInferenceMs: Double = 0.0
        private set
    @Volatile
    var lastInferenceAtMs: Long = 0L
        private set
    @Volatile
    var inferenceCount: Long = 0L
        private set
    @Volatile
    var error: String? = null
        private set

    private var interpreter: Interpreter? = null
    private var gpuDelegate: GpuDelegate? = null
    private var model: AiModel? = null
    private var modelBytes: ByteArray? = null
    private var cpuOnly = false
    private var modelLoaded = false
    private var yoloMode = false
    private var yoloInputShape: IntArray = IntArray(0)
    private var yoloInBuf: ByteBuffer? = null
    private var yoloOutBuf: ByteBuffer? = null
    private var yoloOutFloats: FloatArray? = null
    private var preMapX: IntArray? = null
    private var preMapY: IntArray? = null
    private var preMapW = -1
    private var preMapH = -1
    private var preMapSize = -1
    private var yoloInputFloats: FloatArray? = null
    private var logEvery = 0
    private var lastInferEndMs = 0L
    private val minInferenceIntervalMs = 300L

    val latest: List<AiDetection>
        get() = latestRef.get()

    /** 在推理线程上加载模型（GPU delegate 优先，失败降级 CPU）。 */
    fun start() {
        try {
            executor.execute {
                ensureModel()
                ensureInterpreter()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "start failed: ${t.message}")
        }
    }

    /** 非阻塞投递：只保留最新帧（drop-oldest），立即返回。 */
    fun submit(frame: ThermalFrame) {
        pendingFrame.set(frame)
        scheduleDrain()
    }

    private fun scheduleDrain() {
        if (!scheduled.compareAndSet(false, true)) return
        try {
            executor.execute {
                try {
                    while (true) {
                        var f = pendingFrame.getAndSet(null) ?: break
                        // 限速：两次推理至少间隔 minInferenceIntervalMs（避免 GPU 持续满载降频），
                        // 等待后取最新帧（drop-oldest，旧帧直接丢弃）
                        val waitMs = lastInferEndMs + minInferenceIntervalMs - System.currentTimeMillis()
                        if (waitMs > 0) {
                            try {
                                Thread.sleep(waitMs)
                            } catch (e: InterruptedException) {
                                Thread.currentThread().interrupt()
                                break
                            }
                            pendingFrame.getAndSet(null)?.let { f = it }
                        }
                        val t0 = System.nanoTime()
                        val res = try {
                            runInference(f)
                        } catch (t: Throwable) {
                            Log.e(TAG, "inference failed: ${t.message}")
                            placeholderDetections(f)
                        }
                        val ms = (System.nanoTime() - t0) / 1_000_000.0
                        lastInferEndMs = System.currentTimeMillis()
                        lastInferenceMs = ms
                        lastInferenceAtMs = System.currentTimeMillis()
                        inferenceCount++
                        latestRef.set(res)
                        if (ms > 25.0) {
                            Log.w(TAG, String.format(Locale.US, "AI inference slow: %.2f ms", ms))
                        }
                        // 首次推理含 GPU shader 编译（warmup），不能用第 1 次判定；看第 3 次是否仍 >500 ms
                        if (delegate == "gpu" && inferenceCount == 1L) {
                            Log.i(TAG, String.format(Locale.US, "GPU warmup inference: %.0f ms", ms))
                        }
                        if (delegate == "gpu" && inferenceCount == 3L && ms > 500.0) {
                            // 量化模型在 GPU delegate 上可能极慢（int8 走 shader 反量化）；太慢则切 CPU/XNNPACK
                            Log.w(TAG, String.format(Locale.US,
                                "GPU delegate too slow for this model (%.0f ms on 3rd inference); switching to CPU", ms))
                            cpuOnly = true
                            closeInterpreter()
                            ensureInterpreter()
                        }
                        logEvery++
                        if (logEvery % 25 == 0) {
                            Log.i(TAG, String.format(Locale.US,
                                "AI pipeline: model=%s delegate=%s ready=%s infer=%.2f ms n=%d dets=%d",
                                modelName, delegate, interpreterReady, ms, inferenceCount, res.size))
                        }
                    }
                } finally {
                    scheduled.set(false)
                    if (pendingFrame.get() != null) scheduleDrain()
                }
            }
        } catch (t: Throwable) {
            scheduled.set(false)
            Log.w(TAG, "executor rejected: ${t.message}")
        }
    }

    override fun detect(frame: ThermalFrame, model: AiModel?): List<AiDetection> = runInference(frame)

    fun close() {
        try {
            executor.shutdownNow()
        } catch (_: Throwable) {
        }
        closeInterpreter()
    }

    // ---- model / interpreter lifecycle (inference thread only) ----

    private fun ensureModel(): Boolean {
        if (modelLoaded) return true
        val spec = provider.provide()
        if (spec == null) {
            error = "no model"
            Log.w(TAG, "model provider returned null")
            return false
        }
        modelName = spec.model.name
        model = spec.model
        modelBytes = try {
            context.assets.open(spec.assetPath).use { it.readBytes() }
        } catch (t: Throwable) {
            error = "asset: ${t.message}"
            Log.w(TAG, "model asset missing: ${spec.assetPath}: ${t.message}")
            return false
        }
        modelLoaded = true
        return true
    }

    private fun directBuf(bytes: ByteArray): ByteBuffer =
        ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            rewind()
        }

    private fun ensureInterpreter(): Boolean {
        if (interpreter != null) return true
        if (!ensureModel()) {
            interpreterReady = false
            return false
        }
        val bytes = modelBytes ?: return false

        // 1) GPU delegate (TFLite GPU)
        if (!cpuOnly) {
            try {
                // 注：GPU delegate 选项在本机 MT6762 上的实测结论（均已回退，使用默认 GpuDelegate()）：
                //  - setSerializationParams（编译缓存）：delegate 初始化挂起（卡在 replacing nodes 之后）
                //  - setInferencePreference(SUSTAINED_SPEED)：同样导致初始化挂起
                //  - setPrecisionLossAllowed(true)：可运行但推理变慢（run median ~166 ms vs 默认 ~123 ms）
                val gpu = GpuDelegate()
                val opts = Interpreter.Options().setNumThreads(2).addDelegate(gpu)
                val itp = Interpreter(directBuf(bytes), opts)
                itp.allocateTensors()
                gpuDelegate = gpu
                interpreter = itp
                configureMode(itp)
                delegate = "gpu"
                interpreterReady = true
                error = null
                Log.i(TAG, "model loaded: model=$modelName delegate=gpu")
                return true
            } catch (t: Throwable) {
                Log.w(TAG, "GPU delegate unavailable, fallback to CPU: ${t.javaClass.simpleName}: ${t.message}")
                delegate = "cpu"
            }
        }

        // 2) CPU fallback
        try {
            val itp = Interpreter(directBuf(bytes), Interpreter.Options().setNumThreads(2))
            itp.allocateTensors()
            interpreter = itp
            configureMode(itp)
            delegate = "cpu"
            interpreterReady = true
            error = null
            Log.i(TAG, "model loaded: model=$modelName delegate=cpu")
            return true
        } catch (t: Throwable) {
            error = "${t.javaClass.simpleName}: ${t.message}"
            interpreterReady = false
            Log.e(TAG, "model load failed: ${t.message}", t)
            return false
        }
    }

    private fun configureMode(itp: Interpreter) {
        val shape = itp.getInputTensor(0).shape()
        yoloInputShape = shape
        yoloMode = shape.size == 4 && shape[3] == 3
        Log.i(TAG, "input shape=${shape.contentToString()} mode=${if (yoloMode) "yolo" else "placeholder"}")
    }

    private fun closeInterpreter() {
        try {
            interpreter?.close()
        } catch (_: Throwable) {
        }
        interpreter = null
        try {
            gpuDelegate?.close()
        } catch (_: Throwable) {
        }
        gpuDelegate = null
        interpreterReady = false
    }

    // ---- inference ----

    private fun runInference(frame: ThermalFrame): List<AiDetection> {
        if (ensureInterpreter()) {
            try {
                return inferOnce(frame)
            } catch (t: Throwable) {
                Log.w(TAG, "inference failed (delegate=$delegate): ${t.javaClass.simpleName}: ${t.message}; retry CPU")
                if (delegate == "gpu") {
                    cpuOnly = true
                    closeInterpreter()
                    if (ensureInterpreter()) {
                        try {
                            return inferOnce(frame)
                        } catch (t2: Throwable) {
                            Log.w(TAG, "CPU fallback inference failed: ${t2.message}")
                        }
                    } else {
                        cpuOnly = true
                        ensureInterpreter()
                    }
                }
            }
        }
        return placeholderDetections(frame)
    }

    private fun inferOnce(frame: ThermalFrame): List<AiDetection> =
        if (yoloMode) runYolo(frame) else {
            runOnce(frame)
            placeholderDetections(frame)
        }

    /** YOLO 路径：letterbox 归一化预处理 → 解释器 → 输出布局推断 → decodeYoloOutput（温度来自辐射数据）。 */
    /** YOLO 路径：letterbox（填充 114/255，灰度复制 RGB）→ 量化输入 → 解释器 → 反量化 → decodeYoloOutput。 */
    private fun runYolo(frame: ThermalFrame): List<AiDetection> {
        val tStart = System.nanoTime()
        val itp = interpreter ?: throw IllegalStateException("interpreter not ready")
        val inTensor = itp.getInputTensor(0)
        val shape = inTensor.shape()
        val h = shape[1]
        val w = shape[2]
        val ch = shape[3]
        if (h != w) throw IllegalStateException("non-square yolo input ${shape.contentToString()}")
        val inputSize = h
        val lb = letterboxTransform(frame.width, frame.height, inputSize)
        val dtype = inTensor.dataType()
        val qp = inTensor.quantizationParams()
        val inScale = if (qp.scale != 0f) qp.scale else 1f / 255f
        val inZp = qp.zeroPoint

        var inBuf = yoloInBuf
        if (inBuf == null || inBuf.capacity() < inTensor.numBytes()) {
            inBuf = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
            yoloInBuf = inBuf
        }
        inBuf.clear()
        val pad = 114f / 255f
        val scale = lb.scale
        val padX = lb.padX
        val padY = lb.padY
        val srcW = frame.width
        val srcH = frame.height
        val yPlane = frame.y

        // 预计算 letterbox 映射（-1 = 填充），避免逐像素浮点除法
        if (preMapW != srcW || preMapH != srcH || preMapSize != inputSize) {
            val mx = IntArray(inputSize)
            val my = IntArray(inputSize)
            for (i in 0 until inputSize) {
                val sxRaw = (i - padX) / scale
                mx[i] = if (sxRaw < 0f || sxRaw >= srcW) -1 else sxRaw.toInt().coerceIn(0, srcW - 1)
                val syRaw = (i - padY) / scale
                my[i] = if (syRaw < 0f || syRaw >= srcH) -1 else syRaw.toInt().coerceIn(0, srcH - 1)
            }
            preMapX = mx
            preMapY = my
            preMapW = srcW
            preMapH = srcH
            preMapSize = inputSize
        }
        val mapX = preMapX!!
        val mapY = preMapY!!

        val elems = inputSize * inputSize * ch
        val ySize = yPlane.size
        if (dtype == DataType.FLOAT32) {
            var floats = yoloInputFloats
            if (floats == null || floats.size < elems) {
                floats = FloatArray(elems)
                yoloInputFloats = floats
            }
            var o = 0
            val inv255 = 1f / 255f
            for (py in 0 until inputSize) {
                val sy = mapY[py]
                val rowBase = if (sy >= 0) sy * srcW else -1
                for (px in 0 until inputSize) {
                    val sx = mapX[px]
                    val v: Float = if (sx < 0 || rowBase < 0) pad else {
                        val idx = rowBase + sx
                        if (idx < ySize) (yPlane[idx].toInt() and 0xFF) * inv255 else pad
                    }
                    if (ch == 3) {
                        floats[o++] = v; floats[o++] = v; floats[o++] = v
                    } else {
                        for (c in 0 until ch) floats[o++] = v
                    }
                }
            }
            val fb = inBuf.asFloatBuffer()
            fb.put(floats, 0, elems)
            inBuf.position(0)
            inBuf.limit(elems * 4)
        } else {
            for (py in 0 until inputSize) {
                val sy = mapY[py]
                val rowBase = if (sy >= 0) sy * srcW else -1
                for (px in 0 until inputSize) {
                    val sx = mapX[px]
                    val v: Float = if (sx < 0 || rowBase < 0) pad else {
                        val idx = rowBase + sx
                        if (idx < ySize) (yPlane[idx].toInt() and 0xFF) / 255f else pad
                    }
                    for (c in 0 until ch) {
                        when (dtype) {
                            DataType.INT8 -> inBuf.put(((v / inScale).roundToInt() + inZp).coerceIn(-128, 127).toByte())
                            DataType.UINT8 -> inBuf.put(((v / inScale).roundToInt() + inZp).coerceIn(0, 255).toByte())
                            else -> throw IllegalStateException("unsupported input type ${inTensor.dataType()}")
                        }
                    }
                }
            }
            inBuf.rewind()
        }
        val tPreEnd = System.nanoTime()

        val outTensor = itp.getOutputTensor(0)
        val outShape = outTensor.shape()
        val outElems = outShape.fold(1) { a, b -> a * b }
        var outBuf = yoloOutBuf
        if (outBuf == null || outBuf.capacity() < outTensor.numBytes()) {
            outBuf = ByteBuffer.allocateDirect(outTensor.numBytes()).order(ByteOrder.nativeOrder())
            yoloOutBuf = outBuf
        }
        outBuf.clear()
        val tRunStart = System.nanoTime()
        itp.run(inBuf, outBuf)
        val tRunEnd = System.nanoTime()
        outBuf.rewind()

        var outFloats = yoloOutFloats
        if (outFloats == null || outFloats.size < outElems) {
            outFloats = FloatArray(outElems)
            yoloOutFloats = outFloats
        }
        val oq = outTensor.quantizationParams()
        when (outTensor.dataType()) {
            DataType.FLOAT32 -> {
                for (i in 0 until outElems) outFloats[i] = outBuf.float
            }
            DataType.UINT8 -> {
                val s = if (oq.scale != 0f) oq.scale else 1f
                for (i in 0 until outElems) outFloats[i] = ((outBuf.get().toInt() and 0xFF) - oq.zeroPoint) * s
            }
            DataType.INT8 -> {
                val s = if (oq.scale != 0f) oq.scale else 1f
                for (i in 0 until outElems) outFloats[i] = (outBuf.get().toInt() - oq.zeroPoint) * s
            }
            else -> throw IllegalStateException("unsupported output type ${outTensor.dataType()}")
        }
        val tCopyEnd = System.nanoTime()
        val layout = yoloLayoutFromShape(outShape)
            ?: throw IllegalStateException("unexpected yolo output shape ${outShape.contentToString()}")
        // 坐标约定自动判断：归一化 (0..1) 还是像素 (0..inputSize)：看前 4 个通道的绝对值最大者
        var maxCoord = 0f
        if (layout.channelFirst) {
            for (c in 0 until 4) {
                val base = c * layout.numAnchors
                for (i in 0 until layout.numAnchors) {
                    val v = kotlin.math.abs(outFloats[base + i])
                    if (v > maxCoord) maxCoord = v
                }
            }
        } else {
            val stride = 4 + layout.numClasses
            for (i in 0 until layout.numAnchors) {
                val base = i * stride
                for (c in 0 until 4) {
                    val v = kotlin.math.abs(outFloats[base + c])
                    if (v > maxCoord) maxCoord = v
                }
            }
        }
        val coordScale = if (maxCoord <= 2.0f) inputSize.toFloat() else 1f
        val labels = model?.classes ?: emptyList()
        val result = decodeYoloOutput(
            output = outFloats,
            numClasses = layout.numClasses,
            numAnchors = layout.numAnchors,
            channelFirst = layout.channelFirst,
            confThreshold = 0.25f,
            labels = labels,
            lb = lb,
            temperatureAt = { x, y -> pointTemperature(frame, x, y, RadiationParams()) },
            iouThreshold = 0.70f,
            maxDetections = 20,
            coordScale = coordScale
        )
        val tEnd = System.nanoTime()
        Log.i(TAG, String.format(Locale.US,
            "AiPipeline timing: pre=%.1f ms, run=%.1f ms, copy=%.1f ms, post=%.1f ms, total=%.1f ms, delegate=%s, dets=%d",
            (tPreEnd - tStart) / 1e6,
            (tRunEnd - tRunStart) / 1e6,
            (tCopyEnd - tRunEnd) / 1e6,
            (tEnd - tCopyEnd) / 1e6,
            (tEnd - tStart) / 1e6,
            delegate, result.size))
        return result
    }

    private fun runOnce(frame: ThermalFrame) {
        val itp = interpreter ?: throw IllegalStateException("interpreter not ready")
        val inTensor = itp.getInputTensor(0)
        val inElems = inTensor.shape().fold(1) { a, b -> a * b }
        val n = minOf(inElems, frame.y.size)
        val inBuf = ByteBuffer.allocateDirect(inTensor.numBytes()).order(ByteOrder.nativeOrder())
        when (inTensor.dataType()) {
            DataType.FLOAT32 -> {
                for (i in 0 until n) inBuf.putFloat((frame.y[i].toInt() and 0xFF) / 255f)
            }
            DataType.UINT8 -> {
                for (i in 0 until n) inBuf.put(frame.y[i])
            }
            DataType.INT8 -> {
                for (i in 0 until n) inBuf.put((frame.y[i].toInt() - 128).toByte())
            }
            DataType.INT32 -> {
                for (i in 0 until n) inBuf.putInt(frame.y[i].toInt() and 0xFF)
            }
            else -> throw IllegalStateException("unsupported input type ${inTensor.dataType()}")
        }
        inBuf.rewind()
        val outTensor = itp.getOutputTensor(0)
        val outBuf = ByteBuffer.allocateDirect(outTensor.numBytes()).order(ByteOrder.nativeOrder())
        itp.run(inBuf, outBuf)
    }

    /**
     * 占位检测：全帧最高温像素（Y 最大值）作为 HOT_SPOT，温度来自辐射数据（pointTemperature）。
     * 真实模型接入后由模型输出替代本函数。
     */
    private fun placeholderDetections(frame: ThermalFrame): List<AiDetection> {
        if (frame.width <= 0 || frame.height <= 0) return emptyList()
        var best = -1
        var bx = 0
        var by = 0
        val n = minOf(frame.y.size, frame.width * frame.height)
        for (i in 0 until n) {
            val v = frame.y[i].toInt() and 0xFF
            if (v > best) {
                best = v
                bx = i % frame.width
                by = i / frame.width
            }
        }
        val t = pointTemperature(frame, bx, by, RadiationParams())
        return listOf(
            AiDetection(
                label = "HOT_SPOT",
                confidence = 0.9,
                left = bx,
                top = by,
                width = 10.coerceAtMost(frame.width),
                height = 10.coerceAtMost(frame.height),
                associatedTemperature = t
            )
        )
    }
}
