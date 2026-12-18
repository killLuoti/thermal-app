package com.thermal.core

enum class ThermalDeviceType { UVC, HIKMICRO, INFIRAY, FLIR, SEEK }

enum class DisplayMode { THERMAL, FUSION, PICTURE_IN_PICTURE, EDGE_ENHANCE }

enum class PaletteId { NONE, IR, IR_IRONBOW, IR_RAINBOW, IR_WHITE_HOT, IR_BLACK_HOT, IR_LAVA, IR_ARCTIC, IR_MEDICAL, IR_HIGH_CONTRAST }

data class DeviceCapabilities(
    val deviceType: ThermalDeviceType,
    val supportedDisplayModes: Set<DisplayMode>,
    val supportedPalettes: List<PaletteId>,
    val maxPreviewFps: Int,
    val supportsTemperature: Boolean = true,
    val supportsAi: Boolean = false,
    val supportsReport: Boolean = true,
    val supportsCapture: Boolean = true
)

data class ThermalFrame(
    val width: Int,
    val height: Int,
    val y: ByteArray,
    val u: ByteArray? = null,
    val v: ByteArray? = null,
    val timestamp: Long = 0L,
    val maxTemp: Float = Float.NaN,
    val minTemp: Float = Float.NaN,
    val centerTemp: Float = Float.NaN
)
