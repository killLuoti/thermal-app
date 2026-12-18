package com.thermal.hardware

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.thermal.core.*

/**
 * UVC 数据源。
 * 设备无 /dev/video 节点，故参照防疫宝，直接拉起防疫宝已安装的厂商热成像界面
 * com.hik.mobiletypec.InfraredActivity（该界面通过 HCUSBCameraSDK 调用 USB/vendor 热成像硬件）。
 */
class UvcSource : ThermalSource {
    override val capabilities: DeviceCapabilities = DeviceCapabilities(
        deviceType = ThermalDeviceType.UVC,
        supportedDisplayModes = setOf(DisplayMode.THERMAL, DisplayMode.FUSION, DisplayMode.PICTURE_IN_PICTURE, DisplayMode.EDGE_ENHANCE),
        supportedPalettes = PALETTE_IDS,
        maxPreviewFps = 30,
        supportsTemperature = true,
        supportsAi = true,
        supportsReport = true,
        supportsCapture = true
    )

    override fun open(): Boolean {
        val ctx = context ?: return false
        return try {
            val cn = ComponentName(VENDOR_PACKAGE, VENDOR_ACTIVITY)
            ctx.packageManager.getActivityInfo(cn, 0)
            ctx.startActivity(Intent().setPackage(VENDOR_PACKAGE).setComponent(cn))
            true
        } catch (e: Exception) {
            false
        }
    }

    override fun startPreview(callback: (ThermalFrame) -> Unit) {
        // 帧由防疫宝 InfraredActivity（其 SignleRenderSurfaceView）产出，此处仅占位
    }

    override fun getRadiometricFrame(): ThermalFrame? = null

    override fun close() {
    }

    companion object {
        const val VENDOR_PACKAGE = "com.hik.mobiletypec"
        const val VENDOR_ACTIVITY = "InfraredActivity"

        var context: Context? = null

        fun bind(context: Context) {
            this.context = context
        }

        val PALETTE_IDS = listOf(
            PaletteId.NONE, PaletteId.IR, PaletteId.IR_IRONBOW, PaletteId.IR_RAINBOW,
            PaletteId.IR_WHITE_HOT, PaletteId.IR_BLACK_HOT, PaletteId.IR_LAVA,
            PaletteId.IR_ARCTIC, PaletteId.IR_MEDICAL, PaletteId.IR_HIGH_CONTRAST
        )
    }
}
