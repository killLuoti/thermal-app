package com.thermal.analysis

import com.thermal.core.ThermalFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RadianceCalibrationTest {

    private val e1 = RadiationParams(emissivity = 1.0, reflectTemperature = 20.0)

    private fun frame4x3(): ThermalFrame {
        val w = 4
        val h = 3
        val y = ByteArray(w * h) { i -> i.toByte() }
        return ThermalFrame(width = w, height = h, y = y, minTemp = 10f, maxTemp = 120f)
    }

    @Test
    fun endpointsMatchFrameMinMax() {
        val cal = RadianceCalibrationProvider().calibrationFor(frame4x3())
        assertTrue(cal.radianceMode)
        assertEquals(10.0, cal.temperatureOf(0), 0.05)
        assertEquals(120.0, cal.temperatureOf(11), 0.05)
    }

    @Test
    fun midpointMatchesPlanckInterpolation() {
        val f = frame4x3()
        val cal = RadianceCalibrationProvider().calibrationFor(f)
        val rMin = planckRadiance(8.9e-6, 10.0 + 273.15)
        val rMax = planckRadiance(8.9e-6, 120.0 + 273.15)
        // y = 5.5 (mid) → 辐射亮度中点 → 反演
        val expected = temperatureFromRadiance((rMin + rMax) / 2.0, 8.9e-6) - 273.15
        assertEquals(expected, cal.temperatureOf(5) + (cal.temperatureOf(6) - cal.temperatureOf(5)) * 0.5, 0.15)
    }

    @Test
    fun monotonicAndDiffersFromLinearInterpolation() {
        val cal = RadianceCalibrationProvider().calibrationFor(frame4x3())
        var prev = Double.NEGATIVE_INFINITY
        for (y in 0..11) {
            val t = cal.temperatureOf(y)
            assertTrue("y=$y must be > prev", t > prev)
            prev = t
        }
        val linearMid = 10.0 + 5.0 * 110.0 / 11.0
        // 辐射级与线性插值不同（普朗克非线性）
        assertTrue("expected radiance-based value != linear", kotlin.math.abs(cal.temperatureOf(5) - linearMid) > 0.1)
    }

    @Test
    fun outOfRangeYIsClamped() {
        val cal = RadianceCalibrationProvider().calibrationFor(frame4x3())
        assertEquals(cal.temperatureOf(0), cal.temperatureOf(-40), 1e-9)
        assertEquals(cal.temperatureOf(11), cal.temperatureOf(250), 1e-9)
    }

    @Test
    fun uniformFrameReturnsConstantNotNaN() {
        val f = ThermalFrame(width = 2, height = 2, y = ByteArray(4) { 100.toByte() }, minTemp = 40f, maxTemp = 40f)
        val cal = RadianceCalibrationProvider().calibrationFor(f)
        for (y in intArrayOf(0, 100, 255)) {
            val t = cal.temperatureOf(y)
            assertFalse(t.isNaN())
            assertEquals(40.0, t, 1e-9)
        }
    }

    @Test
    fun pointTemperatureWithRadianceProviderMatchesCompensation() {
        val f = frame4x3()
        val provider = RadianceCalibrationProvider()
        val expectedBase = provider.calibrationFor(f).temperatureOf(6) // (2,1) → y=6
        val expected = compensateTemperature(expectedBase, RadiationParams(emissivity = 0.5, reflectTemperature = 20.0))
        val actual = pointTemperature(f, 2, 1, RadiationParams(emissivity = 0.5, reflectTemperature = 20.0), provider)!!
        assertEquals(expected, actual, 1e-9)
    }

    @Test
    fun defaultProviderRemainsLinear() {
        val f = frame4x3()
        // 默认 provider 行为不变：e=1 时 (2,1)=70.0
        assertEquals(70.0, pointTemperature(f, 2, 1, e1)!!, 1e-9)
        val cal = FrameMinMaxCalibrationProvider.calibrationFor(f)
        assertFalse(cal.radianceMode)
    }
}
