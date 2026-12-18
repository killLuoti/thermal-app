package com.thermal.analysis

import com.thermal.core.ThermalFrame

data class PointResult(val x: Int, val y: Int, val temperature: Double?)
data class RegionResult(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val minT: Double?,
    val maxT: Double?,
    val avgT: Double?,
    val maxPoint: PointResult?
)

data class LineResult(
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
    val minT: Double?,
    val maxT: Double?,
    val avgT: Double?,
    val maxPoint: PointResult?
)

fun pointTemperature(
    frame: ThermalFrame,
    x: Int,
    y: Int,
    params: RadiationParams = RadiationParams(),
    calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
): Double? {
    if (x < 0 || y < 0 || x >= frame.width || y >= frame.height) return null
    val cal = calibration.calibrationFor(frame)
    val v = frame.y[y * frame.width + x].toInt() and 0xFF
    return compensateTemperature(cal.temperatureOf(v), params)
}

fun regionStats(
    frame: ThermalFrame,
    x: Int,
    y: Int,
    w: Int,
    h: Int,
    params: RadiationParams = RadiationParams(),
    calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
): RegionResult {
    val scale = calibration.calibrationFor(frame)
    var minT: Double? = null
    var maxT: Double? = null
    var sum = 0.0
    var count = 0
    var maxPoint: PointResult? = null
    for (row in 0 until h) {
        for (col in 0 until w) {
            val px = x + col
            val py = y + row
            if (px >= 0 && py >= 0 && px < frame.width && py < frame.height) {
                val v = frame.y[py * frame.width + px].toInt() and 0xFF
                val t = compensateTemperature(scale.temperatureOf(v), params)
                if (minT == null || t < minT) minT = t
                if (maxT == null || t > maxT) maxT = t
                sum += t
                count++
                if (maxPoint == null || t > (maxPoint.temperature ?: Double.NEGATIVE_INFINITY)) {
                    maxPoint = PointResult(px, py, t)
                }
            }
        }
    }
    return RegionResult(
        x = x, y = y, width = w, height = h,
        minT = minT, maxT = maxT,
        avgT = if (count > 0) sum / count else null,
        maxPoint = maxPoint
    )
}

/** 线测温：沿 (x1,y1)->(x2,y2) 的 Bresenham 采样点统计 min/max/avg 与最高温点。 */
fun lineStats(
    frame: ThermalFrame,
    x1: Int,
    y1: Int,
    x2: Int,
    y2: Int,
    params: RadiationParams = RadiationParams(),
    calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
): LineResult {
    val cal = calibration.calibrationFor(frame)
    var minT: Double? = null
    var maxT: Double? = null
    var sum = 0.0
    var count = 0
    var maxPoint: PointResult? = null
    var cx = x1
    var cy = y1
    val dx = Math.abs(x2 - x1)
    val dy = Math.abs(y2 - y1)
    val sx = if (x1 < x2) 1 else -1
    val sy = if (y1 < y2) 1 else -1
    var err = dx - dy
    while (true) {
        if (cx >= 0 && cy >= 0 && cx < frame.width && cy < frame.height) {
            val v = frame.y[cy * frame.width + cx].toInt() and 0xFF
            val t = compensateTemperature(cal.temperatureOf(v), params)
            if (minT == null || t < minT) minT = t
            if (maxT == null || t > maxT) maxT = t
            sum += t
            count++
            if (maxPoint == null || t > (maxPoint.temperature ?: Double.NEGATIVE_INFINITY)) {
                maxPoint = PointResult(cx, cy, t)
            }
        }
        if (cx == x2 && cy == y2) break
        val e2 = 2 * err
        if (e2 > -dy) { err -= dy; cx += sx }
        if (e2 < dx) { err += dx; cy += sy }
    }
    return LineResult(
        x1 = x1, y1 = y1, x2 = x2, y2 = y2,
        minT = minT, maxT = maxT,
        avgT = if (count > 0) sum / count else null,
        maxPoint = maxPoint
    )
}
