package com.thermal.analysis

import com.thermal.core.ThermalFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineTest {

    private fun frame4x3(): ThermalFrame {
        val w = 4
        val h = 3
        val y = ByteArray(w * h) { i -> i.toByte() }
        return ThermalFrame(width = w, height = h, y = y, minTemp = 10f, maxTemp = 120f)
    }

    private val e1 = RadiationParams(emissivity = 1.0, reflectTemperature = 20.0)

    @Test
    fun analyzeFrameSummary() {
        val s = MeasurementEngine.analyzeFrame(frame4x3(), e1)!!
        assertEquals(120.0, s.maxT, 1e-6)
        assertEquals(10.0, s.minT, 1e-6)
        assertEquals(65.0, s.avgT, 1e-6)
        assertEquals(3, s.maxPoint.x)
        assertEquals(2, s.maxPoint.y)
        assertEquals(0, s.minPoint.x)
        assertEquals(0, s.minPoint.y)
        assertEquals(70.0, s.centerT, 1e-6)
        assertEquals(2, s.centerX)
        assertEquals(1, s.centerY)
    }

    @Test
    fun analyzeFrameNullOnEmpty() {
        assertNull(MeasurementEngine.analyzeFrame(ThermalFrame(0, 0, ByteArray(0))))
    }

    @Test
    fun pointsTemperatureMulti() {
        val pts = MeasurementEngine.pointsTemperature(frame4x3(), listOf(2 to 1, 0 to 0, -1 to 0), e1)
        assertEquals(3, pts.size)
        assertEquals(70.0, pts[0].temperature!!, 1e-6)
        assertEquals(10.0, pts[1].temperature!!, 1e-6)
        assertNull(pts[2].temperature)
    }

    @Test
    fun circleStatsCross() {
        // center (1,1) r=1: (1,1)=60,(0,1)=50,(2,1)=70,(1,0)=20,(1,2)=100
        val c = MeasurementEngine.circleStats(frame4x3(), 1, 1, 1, e1)
        assertEquals(20.0, c.minT!!, 1e-6)
        assertEquals(100.0, c.maxT!!, 1e-6)
        assertEquals(60.0, c.avgT!!, 1e-6)
        assertEquals(1, c.maxPoint!!.x)
        assertEquals(2, c.maxPoint!!.y)
        assertNull(MeasurementEngine.circleStats(frame4x3(), 1, 1, 0, e1).avgT)
    }

    @Test
    fun histogramUniformBins() {
        val h = MeasurementEngine.histogram(frame4x3(), 11, e1)!!
        assertEquals(10.0, h.minT, 1e-6)
        assertEquals(120.0, h.maxT, 1e-6)
        assertEquals(65.0, h.avgT, 1e-6)
        assertEquals(12, h.binEdges.size)
        assertEquals(12, h.counts.sum())
        assertTrue(h.counts.all { it >= 1 })
        assertEquals(12, h.counts.sum())
    }

    @Test
    fun isothermFractionAndWindowFraction() {
        val frac = MeasurementEngine.isothermFraction(frame4x3(), 50.0, 70.0, e1)
        assertEquals(3.0 / 12.0, frac, 1e-9)
        val cal = FrameMinMaxCalibrationProvider.calibrationFor(frame4x3())
        assertEquals(0.5f, MeasurementEngine.fractionOfTemperature(65.0, cal), 1e-4f)
        assertEquals(0f, MeasurementEngine.fractionOfTemperature(0.0, cal), 1e-4f)
        assertEquals(1f, MeasurementEngine.fractionOfTemperature(200.0, cal), 1e-4f)
    }

    @Test
    fun meanExcludingRect() {
        // exclude row0 cols0-1 (10,20) → mean of 30..120 = 75
        val m = MeasurementEngine.meanExcludingRect(frame4x3(), 0, 0, 2, 1, e1)!!
        assertEquals(75.0, m, 1e-6)
    }

    @Test
    fun alarmThreeLevelWithHysteresisAndSustain() {
        val a = AlarmStateMachine(warningC = 37.3, alarmC = 40.0, hysteresisC = 1.0, sustainedMs = 3000)
        assertEquals(AlarmLevel.NONE, a.update(30.0, 0))
        assertEquals(AlarmLevel.WARNING, a.update(38.0, 100))
        assertEquals(AlarmLevel.ALARM, a.update(41.0, 1000))
        assertEquals(AlarmLevel.ALARM, a.update(41.0, 2000))
        assertEquals(AlarmLevel.SUSTAINED, a.update(41.0, 4000))
        // 迟滞：仍在 alarmC-hysteresis 之上 → 保持
        assertEquals(AlarmLevel.SUSTAINED, a.update(39.5, 5000))
        // 低于 alarmC-hysteresis 但 >= warningC → WARNING
        assertEquals(AlarmLevel.WARNING, a.update(38.0, 6000))
        // 迟滞保持 WARNING
        assertEquals(AlarmLevel.WARNING, a.update(37.0, 7000))
        assertEquals(AlarmLevel.NONE, a.update(30.0, 8000))
        // 再次超限需重新计持续
        assertEquals(AlarmLevel.ALARM, a.update(41.0, 9000))
        assertEquals(AlarmLevel.ALARM, a.update(41.0, 11000))
        assertEquals(AlarmLevel.SUSTAINED, a.update(41.0, 12000))
        a.reset()
        assertEquals(AlarmLevel.NONE, a.level)
    }

    @Test
    fun trendBufferRing() {
        val b = TrendBuffer(3)
        for (i in 1..5) b.add(TrendSample(i * 10L, i.toDouble(), 0.0, 0.5))
        val s = b.snapshot()
        assertEquals(3, s.size)
        assertEquals(3L * 10L, s.first().tMs)
        assertEquals(5L * 10L, s.last().tMs)
        b.clear()
        assertTrue(b.snapshot().isEmpty())
    }

    @Test
    fun recordingRoundTrip() {
        val f = File.createTempFile("threc_test", ".threc")
        try {
            val a = frame4x3()
            val b = ThermalFrame(2, 2, byteArrayOf(1, 2, 3, 4), timestamp = 555L, maxTemp = 30f, minTemp = 5f, centerTemp = 12f)
            ThermalRecorder(f).use { r ->
                r.add(a, 1000L)
                r.add(b, 2000L)
                assertEquals(2, r.framesWritten)
            }
            ThermalRecordingReader(f).use { rd ->
                val frames = rd.readAll()
                assertEquals(2, frames.size)
                assertEquals(1000L, frames[0].timestamp)
                assertEquals(4, frames[0].width)
                assertEquals(3, frames[0].height)
                assertEquals(120f, frames[0].maxTemp, 1e-6f)
                assertEquals(2000L, frames[1].timestamp)
                assertTrue(frames[1].y.contentEquals(byteArrayOf(1, 2, 3, 4)))
            }
            assertEquals(2, ThermalRecordingReader.frameCount(f))
        } finally {
            f.delete()
        }
    }
}
