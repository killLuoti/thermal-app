package com.thermal.hardware

import com.thermal.core.*

class SoftwareFrameSource : ThermalSource {
    override val capabilities: DeviceCapabilities = DeviceCapabilities(
        deviceType = ThermalDeviceType.UVC,
        supportedDisplayModes = setOf(DisplayMode.THERMAL, DisplayMode.FUSION, DisplayMode.PICTURE_IN_PICTURE, DisplayMode.EDGE_ENHANCE),
        supportedPalettes = listOf(
            PaletteId.NONE, PaletteId.IR, PaletteId.IR_IRONBOW, PaletteId.IR_RAINBOW,
            PaletteId.IR_WHITE_HOT, PaletteId.IR_BLACK_HOT, PaletteId.IR_LAVA,
            PaletteId.IR_ARCTIC, PaletteId.IR_MEDICAL, PaletteId.IR_HIGH_CONTRAST
        ),
        maxPreviewFps = 30,
        supportsTemperature = true,
        supportsAi = true,
        supportsReport = true,
        supportsCapture = true
    )

    private var callback: ((ThermalFrame) -> Unit)? = null
    private var current: ThermalFrame? = null

    override fun open(): Boolean = true

    override fun startPreview(cb: (ThermalFrame) -> Unit) {
        callback = cb
        emitFrame()
    }

    override fun getRadiometricFrame(): ThermalFrame? = current

    override fun close() {
        callback = null
    }

    private fun emitFrame() {
        val frame = makeFrame()
        current = frame
        callback?.invoke(frame)
    }

    fun makeFrame(): ThermalFrame {
        val w = 256
        val h = 192
        val y = ByteArray(w * h)
        for (i in 0 until w * h) {
            val x = i % w
            y[i] = (100 + 100 * (x / w) + 20 * (x % 20)).toByte()
        }
        val spots = listOf(60 to 60, 180 to 150, 120 to 30)
        for ((cx, cy) in spots) {
            for (dx in -5..5) {
                for (dy in -5..5) {
                    if (dx * dx + dy * dy <= 25) {
                        val idx = cy * w + cx + dx * w + dy
                        if (idx in y.indices) y[idx] = 230.toByte()
                    }
                }
            }
        }
        return ThermalFrame(width = w, height = h, y = y)
    }
}
