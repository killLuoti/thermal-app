package com.thermal.analysis

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadiationTest {

    @Test
    fun planckAndInverseRoundTrip() {
        for (t in doubleArrayOf(280.0, 300.0, 350.0, 400.0)) {
            val rad = planckRadiance(8.9e-6, t)
            val back = temperatureFromRadiance(rad, 8.9e-6)
            assertEquals(t, back, 0.5)
        }
    }

    @Test
    fun planckRadianceIncreasesWithTemperature() {
        val r1 = planckRadiance(8.9e-6, 300.0)
        val r2 = planckRadiance(8.9e-6, 350.0)
        assertTrue(r2 > r1)
    }

    @Test
    fun computeTemperatureAtDefaultReflectTempMatchesInverse() {
        val t = 320.0
        val rad = planckRadiance(8.9e-6, t)
        // default: emissivity 0.95, reflectTemperature 20.0 → compensation term (20-20)=0
        assertEquals(t, computeTemperature(rad, RadiationParams()), 0.5)
    }

    @Test
    fun computeTemperatureReflectCompensation() {
        val t = 320.0
        val rad = planckRadiance(8.9e-6, t)
        val colder = computeTemperature(rad, RadiationParams(emissivity = 0.9, reflectTemperature = 15.0))
        val warmer = computeTemperature(rad, RadiationParams(emissivity = 0.9, reflectTemperature = 25.0))
        assertTrue(warmer > colder)
    }

    @Test
    fun planckRadianceKnownValueAt300K10um() {
        // B(10 µm, 300 K) ≈ 9.901e6 W·sr⁻¹·m⁻²·m⁻¹（≈9.90 W·sr⁻¹·m⁻²·µm⁻¹）
        val r = planckRadiance(10e-6, 300.0)
        assertEquals(9.901e6, r, 9.901e6 * 0.01)
    }

    @Test
    fun wienDisplacementPeakAt300K() {
        var bestLam = 0.0
        var bestV = -1.0
        var lam = 5e-6
        while (lam <= 15e-6) {
            val v = planckRadiance(lam, 300.0)
            if (v > bestV) {
                bestV = v
                bestLam = lam
            }
            lam += 1e-8
        }
        // 维恩位移：λmax = 2898/T µm ≈ 9.66 µm @300K
        assertEquals(9.66, bestLam * 1e6, 0.05)
    }
}
