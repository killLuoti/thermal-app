package com.thermal.analysis

import com.thermal.core.ThermalFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class MeasurementTest {

    /** 合成帧：4x3，Y = 0..11，minTemp=10°C，maxTemp=120°C → 温度 = 10 + 10*y。 */
    private fun frame4x3(): ThermalFrame {
        val w = 4
        val h = 3
        val y = ByteArray(w * h) { i -> i.toByte() }
        return ThermalFrame(width = w, height = h, y = y, minTemp = 10f, maxTemp = 120f)
    }

    private val e1 = RadiationParams(emissivity = 1.0, reflectTemperature = 20.0)

    @Test
    fun pointTemperatureKnownPixel() {
        val f = frame4x3()
        // (2,1) → y=6 → 10 + 6*10 = 70°C
        assertEquals(70.0, pointTemperature(f, 2, 1, e1)!!, 1e-6)
        assertEquals(10.0, pointTemperature(f, 0, 0, e1)!!, 1e-6)
        assertEquals(120.0, pointTemperature(f, 3, 2, e1)!!, 1e-6)
    }

    @Test
    fun pointTemperatureOutOfBoundsIsNull() {
        val f = frame4x3()
        assertNull(pointTemperature(f, -1, 0, e1))
        assertNull(pointTemperature(f, 0, -1, e1))
        assertNull(pointTemperature(f, 4, 0, e1))
        assertNull(pointTemperature(f, 0, 3, e1))
    }

    @Test
    fun regionStatsMinMaxAvgMaxPoint() {
        val f = frame4x3()
        // region x=1,y=0,w=2,h=2 → pixels 1,2,5,6 → 20,30,60,70
        val r = regionStats(f, 1, 0, 2, 2, e1)
        assertEquals(20.0, r.minT!!, 1e-6)
        assertEquals(70.0, r.maxT!!, 1e-6)
        assertEquals(45.0, r.avgT!!, 1e-6)
        assertNotNull(r.maxPoint)
        assertEquals(2, r.maxPoint!!.x)
        assertEquals(1, r.maxPoint!!.y)
        assertEquals(70.0, r.maxPoint!!.temperature!!, 1e-6)
    }

    @Test
    fun regionStatsClampsToFrameBounds() {
        val f = frame4x3()
        // x=2,y=1,w=5,h=5 → (2,1)=70,(3,1)=80,(2,2)=110,(3,2)=120
        val r = regionStats(f, 2, 1, 5, 5, e1)
        assertEquals(70.0, r.minT!!, 1e-6)
        assertEquals(120.0, r.maxT!!, 1e-6)
        assertEquals(95.0, r.avgT!!, 1e-6)
        assertEquals(3, r.maxPoint!!.x)
        assertEquals(2, r.maxPoint!!.y)
    }

    @Test
    fun regionStatsOutOfFrameIsAllNull() {
        val f = frame4x3()
        val r = regionStats(f, 10, 10, 2, 2, e1)
        assertNull(r.minT)
        assertNull(r.maxT)
        assertNull(r.avgT)
        assertNull(r.maxPoint)
    }

    @Test
    fun lineStatsHorizontal() {
        val f = frame4x3()
        // row 0: y=0..3 → 10,20,30,40
        val r = lineStats(f, 0, 0, 3, 0, e1)
        assertEquals(10.0, r.minT!!, 1e-6)
        assertEquals(40.0, r.maxT!!, 1e-6)
        assertEquals(25.0, r.avgT!!, 1e-6)
        assertEquals(3, r.maxPoint!!.x)
        assertEquals(0, r.maxPoint!!.y)
    }

    @Test
    fun lineStatsVertical() {
        val f = frame4x3()
        // col 1: y=1,5,9 → 20,60,100
        val r = lineStats(f, 1, 0, 1, 2, e1)
        assertEquals(20.0, r.minT!!, 1e-6)
        assertEquals(100.0, r.maxT!!, 1e-6)
        assertEquals(60.0, r.avgT!!, 1e-6)
        assertEquals(1, r.maxPoint!!.x)
        assertEquals(2, r.maxPoint!!.y)
    }

    @Test
    fun lineStatsDiagonalIsBresenhamInclusive() {
        val f = frame4x3()
        // (0,0)->(3,2) Bresenham: (0,0)=0,(1,1)=5,(2,1)=6,(3,2)=11 → 10,60,70,120
        val r = lineStats(f, 0, 0, 3, 2, e1)
        assertEquals(10.0, r.minT!!, 1e-6)
        assertEquals(120.0, r.maxT!!, 1e-6)
        assertEquals(65.0, r.avgT!!, 1e-6)
        assertEquals(3, r.maxPoint!!.x)
        assertEquals(2, r.maxPoint!!.y)
    }

    @Test
    fun lineStatsSinglePoint() {
        val f = frame4x3()
        val r = lineStats(f, 2, 1, 2, 1, e1)
        assertEquals(70.0, r.minT!!, 1e-6)
        assertEquals(70.0, r.maxT!!, 1e-6)
        assertEquals(70.0, r.avgT!!, 1e-6)
        assertEquals(2, r.maxPoint!!.x)
        assertEquals(1, r.maxPoint!!.y)
    }

    @Test
    fun lineStatsSkipsOutOfBoundsEndpoints() {
        val f = frame4x3()
        // (-1,0)->(1,0): samples (-1,0) skipped, (0,0)=10, (1,0)=20
        val r = lineStats(f, -1, 0, 1, 0, e1)
        assertEquals(10.0, r.minT!!, 1e-6)
        assertEquals(20.0, r.maxT!!, 1e-6)
        assertEquals(15.0, r.avgT!!, 1e-6)
    }

    @Test
    fun emissivityCorrectionLowerEmissivityRaisesReading() {
        val f = frame4x3()
        // pixel (1,1) → y=5 → 60°C apparent (e=1)
        val e1Reading = pointTemperature(f, 1, 1, e1)!!
        val e05 = RadiationParams(emissivity = 0.5, reflectTemperature = 20.0)
        val e05Reading = pointTemperature(f, 1, 1, e05)!!

        val tk = 60.0 + 273.15
        val tr = 20.0 + 273.15
        val expected = ((tk.pow(4) - (1 - 0.5) * tr.pow(4)) / 0.5).pow(0.25) - 273.15

        assertEquals(60.0, e1Reading, 1e-6)
        assertEquals(expected, e05Reading, 1e-6)
        assertTrue("e<1 must raise reading above the e=1 reading", e05Reading > e1Reading)
    }

    @Test
    fun reflectTemperatureAffectsCompensation() {
        val f = frame4x3()
        val lowRefl = pointTemperature(f, 1, 1, RadiationParams(emissivity = 0.5, reflectTemperature = 20.0))!!
        val highRefl = pointTemperature(f, 1, 1, RadiationParams(emissivity = 0.5, reflectTemperature = 25.0))!!
        // larger reflectTemperature → larger minus term → lower compensated temperature
        assertTrue(highRefl < lowRefl)
    }

    @Test
    fun emissivityOneIsIdentity() {
        assertEquals(123.4, compensateTemperature(123.4, RadiationParams(emissivity = 1.0)), 1e-9)
    }

    @Test
    fun pointTemperatureUsesInjectedCalibrationProvider() {
        val f = frame4x3()
        // custom calibration: 0°C..255°C linear over y=0..255, ignoring frame min/max
        val custom = object : CalibrationProvider {
            override fun calibrationFor(frame: ThermalFrame) = FrameCalibration(0.0, 255.0, 0, 255)
        }
        // pixel (1,1) → y=5 → 5.0°C
        assertEquals(5.0, pointTemperature(f, 1, 1, e1, custom)!!, 1e-6)
    }

    @Test
    fun defaultProviderMatchesTempScaleOf() {
        val f = frame4x3()
        val cal = FrameMinMaxCalibrationProvider.calibrationFor(f)
        val scale = tempScaleOf(f)
        assertEquals(scale.minT, cal.minT, 1e-9)
        assertEquals(scale.maxT, cal.maxT, 1e-9)
        assertEquals(scale.yMin, cal.yMin)
        assertEquals(scale.yMax, cal.yMax)
        for (y in 0..255) {
            assertEquals(scale.tempOf(y), cal.temperatureOf(y), 1e-9)
        }
    }

    @Test
    fun tempScaleFallsBackWhenFrameMinMaxIsNaN() {
        val f = ThermalFrame(width = 2, height = 1, y = byteArrayOf(0, 255.toByte()))
        val cal = FrameMinMaxCalibrationProvider.calibrationFor(f)
        assertEquals(0.0, cal.minT, 1e-9)
        assertEquals(100.0, cal.maxT, 1e-9)
        assertEquals(0.0, cal.temperatureOf(0), 1e-9)
        assertEquals(100.0, cal.temperatureOf(255), 1e-9)
    }
}
