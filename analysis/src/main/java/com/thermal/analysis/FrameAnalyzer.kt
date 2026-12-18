package com.thermal.analysis

import com.thermal.core.ThermalFrame

/** 最高/最低温位置（像素坐标 + 温度 °C） */
data class HotSpot(val x: Int, val y: Int, val temperature: Double)

/** 全帧汇总：max/min/avg + 位置 + 中心点 */
data class FrameSummary(
    val maxT: Double,
    val minT: Double,
    val avgT: Double,
    val maxPoint: HotSpot,
    val minPoint: HotSpot,
    val centerT: Double,
    val centerX: Int,
    val centerY: Int
)

data class CircleResult(
    val cx: Int,
    val cy: Int,
    val r: Int,
    val minT: Double?,
    val maxT: Double?,
    val avgT: Double?,
    val maxPoint: PointResult?
)

data class HistogramResult(
    val minT: Double,
    val maxT: Double,
    val avgT: Double,
    val binEdges: DoubleArray,
    val counts: IntArray
)

/**
 * 统一测温引擎（MeasurementEngine）：所有测温工具（点/多点/线/矩形/圆形/全屏/直方图/等温统计）
 * 共享同一套 [CalibrationProvider] 与 [compensateTemperature] 语义，避免各工具重复实现。
 */
object MeasurementEngine {

    fun analyzeFrame(
        frame: ThermalFrame,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): FrameSummary? {
        val w = frame.width
        val h = frame.height
        val n = minOf(frame.y.size, w * h)
        if (w <= 0 || h <= 0 || n <= 0) return null
        val cal = calibration.calibrationFor(frame)
        var maxT = Double.NEGATIVE_INFINITY
        var minT = Double.POSITIVE_INFINITY
        var sum = 0.0
        var maxI = 0
        var minI = 0
        for (i in 0 until n) {
            val v = frame.y[i].toInt() and 0xFF
            val t = compensateTemperature(cal.temperatureOf(v), params)
            sum += t
            if (t > maxT) {
                maxT = t
                maxI = i
            }
            if (t < minT) {
                minT = t
                minI = i
            }
        }
        val cx = w / 2
        val cy = h / 2
        val ci = cy * w + cx
        val centerT = compensateTemperature(cal.temperatureOf(frame.y[ci].toInt() and 0xFF), params)
        return FrameSummary(
            maxT = maxT,
            minT = minT,
            avgT = sum / n,
            maxPoint = HotSpot(maxI % w, maxI / w, maxT),
            minPoint = HotSpot(minI % w, minI / w, minT),
            centerT = centerT,
            centerX = cx,
            centerY = cy
        )
    }

    fun pointsTemperature(
        frame: ThermalFrame,
        points: List<Pair<Int, Int>>,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): List<PointResult> {
        val cal = calibration.calibrationFor(frame)
        return points.map { (x, y) ->
            if (x < 0 || y < 0 || x >= frame.width || y >= frame.height) {
                PointResult(x, y, null)
            } else {
                val v = frame.y[y * frame.width + x].toInt() and 0xFF
                PointResult(x, y, compensateTemperature(cal.temperatureOf(v), params))
            }
        }
    }

    fun circleStats(
        frame: ThermalFrame,
        cx: Int,
        cy: Int,
        r: Int,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): CircleResult {
        if (r <= 0) return CircleResult(cx, cy, r, null, null, null, null)
        val cal = calibration.calibrationFor(frame)
        val r2 = r * r
        var minT: Double? = null
        var maxT: Double? = null
        var sum = 0.0
        var count = 0
        var maxPoint: PointResult? = null
        val x0 = (cx - r).coerceAtLeast(0)
        val x1 = (cx + r).coerceAtMost(frame.width - 1)
        val y0 = (cy - r).coerceAtLeast(0)
        val y1 = (cy + r).coerceAtMost(frame.height - 1)
        for (py in y0..y1) {
            val dy = py - cy
            for (px in x0..x1) {
                val dx = px - cx
                if (dx * dx + dy * dy <= r2) {
                    val v = frame.y[py * frame.width + px].toInt() and 0xFF
                    val t = compensateTemperature(cal.temperatureOf(v), params)
                    if (minT == null || t < minT) minT = t
                    if (maxT == null || t > maxT) maxT = t
                    sum += t
                    count++
                    if (maxPoint == null || t > (maxPoint!!.temperature ?: Double.NEGATIVE_INFINITY)) {
                        maxPoint = PointResult(px, py, t)
                    }
                }
            }
        }
        return CircleResult(cx, cy, r, minT, maxT, if (count > 0) sum / count else null, maxPoint)
    }

    /** 温度直方图（按温度分箱，等宽）；返回 binEdges（bins+1）与像素计数。 */
    fun histogram(
        frame: ThermalFrame,
        bins: Int = 32,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): HistogramResult? {
        val n = minOf(frame.y.size, frame.width * frame.height)
        if (n <= 0 || bins <= 0) return null
        val cal = calibration.calibrationFor(frame)
        val temps = DoubleArray(n)
        var minT = Double.POSITIVE_INFINITY
        var maxT = Double.NEGATIVE_INFINITY
        var sum = 0.0
        for (i in 0 until n) {
            val t = compensateTemperature(cal.temperatureOf(frame.y[i].toInt() and 0xFF), params)
            temps[i] = t
            if (t < minT) minT = t
            if (t > maxT) maxT = t
            sum += t
        }
        val span = (maxT - minT).let { if (it <= 1e-9) 1.0 else it }
        val edges = DoubleArray(bins + 1) { minT + span * it / bins }
        val counts = IntArray(bins)
        for (t in temps) {
            val idx = (((t - minT) / span) * bins).toInt().coerceIn(0, bins - 1)
            counts[idx]++
        }
        return HistogramResult(minT, maxT, sum / n, edges, counts)
    }

    /** 全帧平均（排除指定矩形区域），用于目标与背景的温差。 */
    fun meanExcludingRect(
        frame: ThermalFrame,
        exX: Int,
        exY: Int,
        exW: Int,
        exH: Int,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): Double? {
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return null
        val cal = calibration.calibrationFor(frame)
        var sum = 0.0
        var cnt = 0
        for (py in 0 until h) {
            val inY = py >= exY && py < exY + exH
            for (px in 0 until w) {
                if (inY && px >= exX && px < exX + exW) continue
                val i = py * w + px
                if (i >= frame.y.size) continue
                sum += compensateTemperature(cal.temperatureOf(frame.y[i].toInt() and 0xFF), params)
                cnt++
            }
        }
        return if (cnt > 0) sum / cnt else null
    }

    /** 等温区间（lo..hi °C）内像素占全帧的比例。 */
    fun isothermFraction(
        frame: ThermalFrame,
        loT: Double,
        hiT: Double,
        params: RadiationParams = RadiationParams(),
        calibration: CalibrationProvider = FrameMinMaxCalibrationProvider
    ): Double {
        val n = minOf(frame.y.size, frame.width * frame.height)
        if (n <= 0) return 0.0
        val lo = minOf(loT, hiT)
        val hi = maxOf(loT, hiT)
        val cal = calibration.calibrationFor(frame)
        var inBand = 0
        for (i in 0 until n) {
            val t = compensateTemperature(cal.temperatureOf(frame.y[i].toInt() and 0xFF), params)
            if (t >= lo && t <= hi) inBand++
        }
        return inBand.toDouble() / n
    }

    /** 温度 → 显示/纹理归一化 Y 比例（0..1），用于 LUT 窗口（等温显示同用）；对线性标定精确。 */
    fun fractionOfTemperature(tC: Double, cal: FrameCalibration): Float {
        if (cal.yMax == cal.yMin) return 0.5f
        val span = cal.maxT - cal.minT
        if (span <= 1e-9) return 0.5f
        val y = cal.yMin + (tC - cal.minT) / span * (cal.yMax - cal.yMin)
        return ((y - cal.yMin) / (cal.yMax - cal.yMin)).toFloat().coerceIn(0f, 1f)
    }
}
