package com.thermal.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import com.thermal.core.PaletteId
import com.thermal.core.ThermalFrame
import com.thermal.render.GlPreviewRenderer

/**
 * Preview surface based on TextureView (no independent SurfaceView surface).
 * The SurfaceTexture is handed to GlPreviewRenderer, which owns its EGL
 * context/surface and renders on its own thread.
 */
class GlPreviewView(context: Context, private val renderer: GlPreviewRenderer) :
    TextureView(context), TextureView.SurfaceTextureListener {

    init {
        surfaceTextureListener = this
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
    }

    fun submitFrame(frame: ThermalFrame?) {
        renderer.submitFrame(frame)
    }

    fun setPalette(id: PaletteId?) {
        renderer.updatePalette(id)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        renderer.start(surface, width, height)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        renderer.resize(width, height)
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        renderer.release()
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
    }
}
