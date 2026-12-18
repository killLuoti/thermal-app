package com.thermal.analysis

import com.thermal.core.ThermalFrame

/**
 * 标定抽象：把一帧的 Y 平面像素值映射为温度。
 *
 * 定位说明：
 *  - 默认实现 [FrameMinMaxCalibrationProvider] 是**温度映射抽象层**：把 SDK 返回的帧级
 *    min/max 温度（辐射测温结果）与 Y 平面扫描 min/max 做线性映射，与 [tempScaleOf] 等价；
 *    它**不是**像素级辐射标定（不做逐像素 NUC/辐射定标），也不声称绝对测温精度。
 *  - 绝对精度标定待黑体源实测（黑体炉 / 参考温度计）后校准。
 *  - [RadianceCalibrationProvider] 是基于 [planckRadiance] / [temperatureFromRadiance] 的
 *    辐射级 provider：把 Y 值线性映射到辐射亮度（两端由帧级 min/max 温度经普朗克公式算得），
 *    再由辐射反演温度（°C）。它仍是帧级两点的映射（不是逐像素定标），但在物理上比线性
 *    温度插值更合理；当帧级 minT==maxT 时返回该常数（不退化 NaN）。
 */
interface CalibrationProvider {
    fun calibrationFor(frame: ThermalFrame): FrameCalibration
}

data class FrameCalibration(
    val minT: Double,
    val maxT: Double,
    val yMin: Int,
    val yMax: Int,
    /** false=线性温度插值（温度映射层）；true=辐射亮度插值后反演（辐射级） */
    val radianceMode: Boolean = false,
    val lambda: Double = 8.9e-6
) {
    fun temperatureOf(y: Int): Double {
        if (yMax == yMin) return minT
        if (!radianceMode) {
            return minT + (y - yMin).toDouble() * (maxT - minT) / (yMax - yMin)
        }
        val clamped = y.toDouble().coerceIn(yMin.toDouble(), yMax.toDouble())
        val rMin = planckRadiance(lambda, minT + 273.15)
        val rMax = planckRadiance(lambda, maxT + 273.15)
        val r = rMin + (clamped - yMin) / (yMax - yMin) * (rMax - rMin)
        return temperatureFromRadiance(r, lambda) - 273.15
    }
}

/** 默认标定：帧级 min/max 温度 + Y 平面 min/max 线性标定（等价于 tempScaleOf）。 */
object FrameMinMaxCalibrationProvider : CalibrationProvider {
    override fun calibrationFor(frame: ThermalFrame): FrameCalibration {
        var mn = 255
        var mx = 0
        for (b in frame.y) {
            val v = b.toInt() and 0xFF
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        val tMin = if (frame.minTemp.isNaN()) 0.0 else frame.minTemp.toDouble()
        val tMax = if (frame.maxTemp.isNaN()) 100.0 else frame.maxTemp.toDouble()
        return FrameCalibration(tMin, tMax, mn, mx)
    }
}

/**
 * 辐射级 provider：与 [FrameMinMaxCalibrationProvider] 使用相同的帧级 min/max 与 Y 平面扫描，
 * 但温度映射走 辐射亮度线性插值 + 普朗克反演。
 * 注：λ 默认 8.9 µm（长波红外）；温度适用范围受 [temperatureFromRadiance] 搜索区间（-20..500 K）限制。
 */
class RadianceCalibrationProvider(private val lambda: Double = 8.9e-6) : CalibrationProvider {
    override fun calibrationFor(frame: ThermalFrame): FrameCalibration {
        var mn = 255
        var mx = 0
        for (b in frame.y) {
            val v = b.toInt() and 0xFF
            if (v < mn) mn = v
            if (v > mx) mx = v
        }
        val tMin = if (frame.minTemp.isNaN()) 0.0 else frame.minTemp.toDouble()
        val tMax = if (frame.maxTemp.isNaN()) 100.0 else frame.maxTemp.toDouble()
        return FrameCalibration(tMin, tMax, mn, mx, radianceMode = true, lambda = lambda)
    }
}
