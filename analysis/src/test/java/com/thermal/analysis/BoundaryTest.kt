package com.thermal.analysis

import com.thermal.core.ThermalFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

class BoundaryTest {

    private fun frame4x3(): ThermalFrame {
        val w = 4
        val h = 3
        val y = ByteArray(w * h) { i -> i.toByte() }
        return ThermalFrame(width = w, height = h, y = y, minTemp = 10f, maxTemp = 120f)
    }

    private val e1 = RadiationParams(emissivity = 1.0, reflectTemperature = 20.0)
    private val e01 = RadiationParams(emissivity = 0.1, reflectTemperature = 20.0)
    private val e05 = RadiationParams(emissivity = 0.5, reflectTemperature = 20.0)

    /** 期望值：Stefan-Boltzmann 近似补偿公式 */
    private fun expectedComp(tC: Double, e: Double, tr: Double): Double {
        val tk = tC + 273.15
        val trk = tr + 273.15
        val t4 = (tk.pow(4) - (1.0 - e) * trk.pow(4)) / e
        return t4.coerceAtLeast(1.0).pow(0.25) - 273.15
    }

    // ---- 发射率边界 e=0.1 / e=1.0 ----

    @Test
    fun emissivityBoundary100_pointAndRoi() {
        val f = frame4x3()
        // e=1.0: 无补偿，point(2,1)=70.0
        assertEquals(70.0, pointTemperature(f, 2, 1, e1)!!, 1e-9)
        val r = regionStats(f, 1, 0, 2, 2, e1)
        assertEquals(20.0, r.minT!!, 1e-9)
        assertEquals(70.0, r.maxT!!, 1e-9)
        assertEquals(45.0, r.avgT!!, 1e-9)
        assertEquals(70.0, r.maxPoint!!.temperature!!, 1e-9)
    }

    @Test
    fun emissivityBoundary01_point() {
        val f = frame4x3()
        // apparent 70°C, e=0.1, tr=20
        val actual = pointTemperature(f, 2, 1, e01)!!
        assertEquals(expectedComp(70.0, 0.1, 20.0), actual, 1e-6)
        assertFalse(actual.isNaN())
        // e 越小（同 apparent 温度）补偿后读数越高
        val e05Reading = pointTemperature(f, 2, 1, e05)!!
        assertTrue(actual > e05Reading)
        assertTrue(e05Reading > 70.0)
    }

    @Test
    fun emissivityBoundary01_roi() {
        val f = frame4x3()
        // region (1,0,2,2) apparent = 20,30,60,70
        val r = regionStats(f, 1, 0, 2, 2, e01)
        val t20 = expectedComp(20.0, 0.1, 20.0)
        val t30 = expectedComp(30.0, 0.1, 20.0)
        val t60 = expectedComp(60.0, 0.1, 20.0)
        val t70 = expectedComp(70.0, 0.1, 20.0)
        assertEquals(t20, r.minT!!, 1e-6)
        assertEquals(t70, r.maxT!!, 1e-6)
        assertEquals((t20 + t30 + t60 + t70) / 4.0, r.avgT!!, 1e-6)
    }

    // ---- 1x1 ROI ----

    @Test
    fun singlePixelRoi() {
        val f = frame4x3()
        val r = regionStats(f, 2, 1, 1, 1, e1)
        assertEquals(70.0, r.minT!!, 1e-9)
        assertEquals(70.0, r.maxT!!, 1e-9)
        assertEquals(70.0, r.avgT!!, 1e-9)
        assertNotNull(r.maxPoint)
        assertEquals(2, r.maxPoint!!.x)
        assertEquals(1, r.maxPoint!!.y)
        assertEquals(70.0, r.maxPoint!!.temperature!!, 1e-9)
        // 1x1 ROI 与点测温一致
        assertEquals(pointTemperature(f, 2, 1, e1)!!, r.avgT!!, 1e-9)
    }

    @Test
    fun singlePixelRoiWithEmissivityCorrection() {
        val f = frame4x3()
        val r = regionStats(f, 2, 1, 1, 1, e05)
        val expected = expectedComp(70.0, 0.5, 20.0)
        assertEquals(expected, r.minT!!, 1e-6)
        assertEquals(expected, r.maxT!!, 1e-6)
        assertEquals(expected, r.avgT!!, 1e-6)
    }

    // ---- 全同温帧 ----

    @Test
    fun uniformFrameCalibrationStaysConstantNotNaN() {
        val w = 3
        val h = 2
        val y = ByteArray(w * h) { 128.toByte() }
        val f = ThermalFrame(width = w, height = h, y = y, minTemp = 50f, maxTemp = 50f)
        val cal = FrameMinMaxCalibrationProvider.calibrationFor(f)
        assertEquals(128, cal.yMin)
        assertEquals(128, cal.yMax)
        assertEquals(50.0, cal.minT, 1e-9)
        assertEquals(50.0, cal.maxT, 1e-9)
        // yMax == yMin → 不退化为 NaN，任何 y 都返回该常数
        for (v in intArrayOf(0, 1, 127, 128, 129, 255)) {
            val t = cal.temperatureOf(v)
            assertFalse("temperatureOf($v) must not be NaN", t.isNaN())
            assertEquals(50.0, t, 1e-9)
        }
        assertEquals(50.0, pointTemperature(f, 1, 1, e1)!!, 1e-9)
        val r = regionStats(f, 0, 0, w, h, e1)
        assertEquals(50.0, r.minT!!, 1e-9)
        assertEquals(50.0, r.maxT!!, 1e-9)
        assertEquals(50.0, r.avgT!!, 1e-9)
        val line = lineStats(f, 0, 0, w - 1, h - 1, e1)
        assertEquals(50.0, line.minT!!, 1e-9)
        assertEquals(50.0, line.maxT!!, 1e-9)
        assertEquals(50.0, line.avgT!!, 1e-9)
    }

    @Test
    fun uniformFrameWithEmissivityCorrection() {
        val y = ByteArray(4) { 100.toByte() }
        val f = ThermalFrame(width = 2, height = 2, y = y, minTemp = 40f, maxTemp = 40f)
        val expected = expectedComp(40.0, 0.1, 20.0)
        assertEquals(expected, pointTemperature(f, 0, 1, e01)!!, 1e-6)
    }

    // ---- °C / °F 换算 ----

    @Test
    fun celsiusFahrenheitConversion() {
        assertEquals(32.0, celsiusToFahrenheit(0.0), 1e-9)
        assertEquals(212.0, celsiusToFahrenheit(100.0), 1e-9)
        assertEquals(-40.0, celsiusToFahrenheit(-40.0), 1e-9)
        assertEquals(98.6, celsiusToFahrenheit(37.0), 1e-9)
        assertEquals(0.0, fahrenheitToCelsius(32.0), 1e-9)
        assertEquals(100.0, fahrenheitToCelsius(212.0), 1e-9)
        // 往返一致
        for (t in doubleArrayOf(-20.0, 0.0, 25.5, 37.3, 100.0)) {
            assertEquals(t, fahrenheitToCelsius(celsiusToFahrenheit(t)), 1e-9)
        }
    }

    @Test
    fun convertForDisplayUnitSwitch() {
        assertEquals(25.0, convertForDisplay(25.0, true), 1e-9)
        assertEquals(77.0, convertForDisplay(25.0, false), 1e-9)
        assertEquals(-4.0, convertForDisplay(-20.0, false), 1e-9)
        assertTrue(convertForDisplay(Double.NaN, false).isNaN())
    }
}
