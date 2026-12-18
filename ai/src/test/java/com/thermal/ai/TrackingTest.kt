package com.thermal.ai

import com.thermal.analysis.RadiationParams
import com.thermal.core.ThermalFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingTest {

    private fun frame4x3(): ThermalFrame {
        val w = 4
        val h = 3
        return ThermalFrame(w, h, ByteArray(w * h) { i -> i.toByte() }, minTemp = 10f, maxTemp = 120f)
    }

    private fun det(left: Int, top: Int, w: Int, h: Int, label: String = "Person", conf: Double = 0.9) =
        AiDetection(label, conf, left, top, w, h, null)

    @Test
    fun detectionThermalStats() {
        val f = frame4x3()
        val s = analyzeDetectionThermal(f, det(0, 0, 2, 1))!!
        // 与 regionStats 同源（默认 RadiationParams）
        val r = com.thermal.analysis.regionStats(f, 0, 0, 2, 1)
        assertEquals(r.avgT!!, s.avgT, 1e-9)
        assertEquals(r.maxT!!, s.maxT, 1e-9)
        assertTrue(s.minT <= s.avgT && s.avgT <= s.maxT)
        // 背景温差 > 0（框内为低温行，其余含更高温像素）
        assertTrue(s.deltaVsBackground != 0.0)
        // 越界框被裁剪
        val s2 = analyzeDetectionThermal(f, det(-5, -5, 100, 100))
        assertNotNull(s2)
    }

    @Test
    fun iouTrackerKeepsIdAcrossFrames() {
        val f = frame4x3()
        val tr = IouTracker(iouThreshold = 0.3f, maxAgeMs = 1500)
        val r1 = tr.update(listOf(det(0, 0, 2, 2)), f, 1000L)
        assertEquals(1, r1.size)
        val id1 = r1[0].id
        val r2 = tr.update(listOf(det(0, 0, 2, 2)), f, 2000L)
        assertEquals(id1, r2[0].id)
        assertEquals(1000L, r2[0].durationMs)
        assertNotNull(r2[0].thermal)
    }

    @Test
    fun iouTrackerNewIdForNewObjectAndLabel() {
        val f = frame4x3()
        val tr = IouTracker(iouThreshold = 0.3f, maxAgeMs = 500)
        val r1 = tr.update(listOf(det(0, 0, 1, 1, "Person")), f, 0L)
        val id1 = r1[0].id
        // 不同标签 → 新 ID
        val r2 = tr.update(listOf(det(0, 0, 1, 1, "Car")), f, 100L)
        assertNotEquals(id1, r2[0].id)
        // 原轨迹过期后再出现同标签同位置 → 新 ID
        val r3 = tr.update(emptyList(), f, 1000L)
        assertTrue(r3.isEmpty())
        val r4 = tr.update(listOf(det(0, 0, 1, 1, "Person")), f, 1200L)
        assertNotEquals(id1, r4[0].id)
    }

    @Test
    fun iouTrackerDeltaSinceFirst() {
        val f1 = ThermalFrame(4, 3, ByteArray(12) { i -> i.toByte() }, minTemp = 10f, maxTemp = 120f)
        // f2: 框内像素为最大 Y(11→120°C)，其余为 0(→10°C)，避免全同温帧退化为常数
        val f2 = ThermalFrame(4, 3, ByteArray(12) { i -> if ((i % 4) <= 1 && (i / 4) <= 1) 11.toByte() else 0 }, minTemp = 10f, maxTemp = 120f)
        val tr = IouTracker()
        val r1 = tr.update(listOf(det(0, 0, 2, 2)), f1, 0L)
        val r2 = tr.update(listOf(det(0, 0, 2, 2)), f2, 500L)
        assertEquals(r1[0].id, r2[0].id)
        val d = r2[0].deltaMaxSinceFirst
        assertNotNull(d)
        assertTrue(d!! > 0.0)
    }

    @Test
    fun multipleDetectionsSameFrameDoNotCrash() {
        val f = frame4x3()
        val tr = IouTracker()
        val dets = listOf(det(0, 0, 1, 1), det(0, 0, 1, 1), det(2, 2, 1, 1))
        val r = tr.update(dets, f, 0L)
        assertEquals(3, r.size)
        assertEquals(3, r.map { it.id }.distinct().size)
        // 下一帧同位置应复用 ID
        val r2 = tr.update(dets, f, 100L)
        assertEquals(r.map { it.id }.toSet(), r2.map { it.id }.toSet())
    }
}
