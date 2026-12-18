package com.thermal.analysis

import kotlin.math.*

data class RadiationParams(
    val emissivity: Double = 0.95,
    val reflectTemperature: Double = 20.0,
    val distance: Double = 0.0
)

private const val H_PLANCK = 6.626e-34
private const val C_LIGHT = 2.998e8
private const val K_BOLTZMANN = 1.38e-23
private const val LAMBDA_REFLECT = 8.9e-6

/** 普朗克黑体光谱辐射亮度（W·sr⁻¹·m⁻²·m⁻¹）：B(λ,T) = 2hc²/λ⁵ / (exp(hc/(λkT)) - 1)，T 单位 K。 */
fun planckRadiance(lambda: Double, temperature: Double): Double {
    val numerator = 2 * H_PLANCK * C_LIGHT * C_LIGHT / Math.pow(lambda, 5.0)
    val denominator = Math.exp(H_PLANCK * C_LIGHT / (lambda * K_BOLTZMANN * temperature)) - 1.0
    return numerator / denominator
}

fun temperatureFromRadiance(radiance: Double, lambda: Double = LAMBDA_REFLECT): Double {
    var low = -20.0
    var high = 500.0
    repeat(50) {
        val mid = (low + high) / 2.0
        if (planckRadiance(lambda, mid) < radiance) low = mid else high = mid
    }
    return (low + high) / 2.0
}

fun computeTemperature(radiance: Double, params: RadiationParams = RadiationParams()): Double {
    var t = temperatureFromRadiance(radiance)
    // Reflectivity compensation
    t += (params.reflectTemperature - 20.0) * (1.0 - params.emissivity)
    return t
}

/** 用 SDK 返回的帧级 min/max 温度对 Y 平面做线性标定，得到逐像素近似温度。 */
data class TempScale(val minT: Double, val maxT: Double, val yMin: Int, val yMax: Int) {
    fun tempOf(y: Int): Double =
        if (yMax == yMin) minT else minT + (y - yMin).toDouble() * (maxT - minT) / (yMax - yMin)
}

fun tempScaleOf(frame: com.thermal.core.ThermalFrame): TempScale {
    var mn = 255
    var mx = 0
    for (b in frame.y) {
        val v = b.toInt() and 0xFF
        if (v < mn) mn = v
        if (v > mx) mx = v
    }
    val tMin = if (frame.minTemp.isNaN()) 0.0 else frame.minTemp.toDouble()
    val tMax = if (frame.maxTemp.isNaN()) 100.0 else frame.maxTemp.toDouble()
    return TempScale(tMin, tMax, mn, mx)
}

/** 发射率/反射温度补偿（Stefan-Boltzmann 近似） */
fun compensateTemperature(tC: Double, params: RadiationParams): Double {
    val e = params.emissivity.coerceIn(0.1, 1.0)
    if (e >= 0.999) return tC
    val tk = tC + 273.15
    val tr = params.reflectTemperature + 273.15
    val t4 = (Math.pow(tk, 4.0) - (1.0 - e) * Math.pow(tr, 4.0)) / e
    return Math.pow(t4.coerceAtLeast(1.0), 0.25) - 273.15
}

/** 温度单位换算：°C → °F。 */
fun celsiusToFahrenheit(c: Double): Double = c * 9.0 / 5.0 + 32.0

/** 温度单位换算：°F → °C。 */
fun fahrenheitToCelsius(f: Double): Double = (f - 32.0) * 5.0 / 9.0

/** 按显示单位换算：celsius=true 原样返回 °C，否则转为 °F。 */
fun convertForDisplay(tC: Double, celsius: Boolean): Double = if (celsius) tC else celsiusToFahrenheit(tC)
