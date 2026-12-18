package com.thermal.ai

import com.thermal.analysis.MeasurementEngine
import com.thermal.analysis.RadiationParams
import com.thermal.analysis.regionStats
import com.thermal.core.ThermalFrame

/** 目标区域的热统计（表观温度；不能当人体真实体温）。 */
data class ObjectThermalStats(
    val minT: Double,
    val maxT: Double,
    val avgT: Double,
    val deltaVsBackground: Double
)

/** AI 检测 + 温度融合（ThermalObjectAnalyzer）：对检测框区域做 ROI 温度统计，并给出与背景温差。 */
fun analyzeDetectionThermal(
    frame: ThermalFrame,
    det: AiDetection,
    params: RadiationParams = RadiationParams()
): ObjectThermalStats? {
    if (frame.width <= 0 || frame.height <= 0) return null
    val x = det.left.coerceIn(0, frame.width - 1)
    val y = det.top.coerceIn(0, frame.height - 1)
    val w = det.width.coerceAtLeast(1).coerceAtMost(frame.width - x)
    val h = det.height.coerceAtLeast(1).coerceAtMost(frame.height - y)
    val r = regionStats(frame, x, y, w, h, params)
    val avg = r.avgT ?: return null
    val resMax = r.maxT ?: avg
    val resMin = r.minT ?: avg
    val bg = MeasurementEngine.meanExcludingRect(frame, x, y, w, h, params)
    val delta = if (bg != null) resMax - bg else 0.0
    return ObjectThermalStats(resMin, resMax, avg, delta)
}

/** 带跟踪 ID / 持续时间 / 温度变化的检测结果。 */
data class TrackedDetection(
    val id: Int,
    val label: String,
    val confidence: Double,
    val left: Int,
    val top: Int,
    val width: Int,
    val height: Int,
    val thermal: ObjectThermalStats?,
    val durationMs: Long,
    val deltaMaxSinceFirst: Double?
)

/**
 * 轻量 IoU 目标跟踪（不依赖额外库）：同类标签 + IoU 阈值贪心匹配，
 * 未匹配的检测分配新 ID；超过 maxAgeMs 未出现的轨迹淘汰。
 */
class IouTracker(
    private val iouThreshold: Float = 0.3f,
    private val maxAgeMs: Long = 1500L
) {
    private class Track(
        val id: Int,
        val label: String,
        var box: BoxF,
        var lastSeenMs: Long,
        val firstSeenMs: Long,
        val firstMaxT: Double?
    )

    private var nextId = 1
    private val tracks = ArrayList<Track>()
    var activeTrackCount: Int = 0
        private set

    fun update(
        detections: List<AiDetection>,
        frame: ThermalFrame,
        nowMs: Long,
        params: RadiationParams = RadiationParams()
    ): List<TrackedDetection> {
        // 淘汰过期轨迹
        val it = tracks.iterator()
        while (it.hasNext()) {
            if (nowMs - it.next().lastSeenMs > maxAgeMs) it.remove()
        }
        val nTracks = tracks.size
        val used = BooleanArray(nTracks)
        val result = ArrayList<TrackedDetection>()
        for (det in detections.sortedByDescending { it.confidence }) {
            val box = BoxF(
                det.left.toFloat(), det.top.toFloat(),
                det.width.coerceAtLeast(1).toFloat(), det.height.coerceAtLeast(1).toFloat()
            )
            var bestIdx = -1
            var bestIou = 0f
            for (i in 0 until nTracks) {
                if (used[i]) continue
                val tr = tracks[i]
                if (tr.label != det.label) continue
                val ov = iou(tr.box, box)
                if (ov >= iouThreshold && ov > bestIou) {
                    bestIou = ov
                    bestIdx = i
                }
            }
            val thermal = analyzeDetectionThermal(frame, det, params)
            val tr: Track = if (bestIdx >= 0) {
                used[bestIdx] = true
                tracks[bestIdx].also {
                    it.box = box
                    it.lastSeenMs = nowMs
                }
            } else {
                Track(nextId++, det.label, box, nowMs, nowMs, thermal?.maxT).also { tracks.add(it) }
            }
            val delta = if (tr.firstMaxT != null && thermal != null) thermal.maxT - tr.firstMaxT else null
            result.add(
                TrackedDetection(
                    id = tr.id,
                    label = det.label,
                    confidence = det.confidence,
                    left = det.left,
                    top = det.top,
                    width = det.width,
                    height = det.height,
                    thermal = thermal,
                    durationMs = nowMs - tr.firstSeenMs,
                    deltaMaxSinceFirst = delta
                )
            )
        }
        activeTrackCount = result.size
        return result
    }

    fun reset() {
        tracks.clear()
        nextId = 1
        activeTrackCount = 0
    }
}
