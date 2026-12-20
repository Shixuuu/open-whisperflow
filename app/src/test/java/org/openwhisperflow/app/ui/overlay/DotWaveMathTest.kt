package org.openwhisperflow.app.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DotWaveMathTest {

    @Test
    fun perimeterCoversAllFourEdgesWithUnitInwardNormals() {
        val points = buildRoundedRectPerimeter(
            left = 10f,
            top = 10f,
            right = 410f,
            bottom = 810f,
            cornerRadius = 40f,
            spacingPx = 20f,
        )

        assertTrue(points.size > 80)
        assertTrue(points.any { it.y <= 15f && it.ny > 0.9f })
        assertTrue(points.any { it.x >= 405f && it.nx < -0.9f })
        assertTrue(points.any { it.y >= 805f && it.ny < -0.9f })
        assertTrue(points.any { it.x <= 15f && it.nx > 0.9f })

        points.forEach { pt ->
            val len = kotlin.math.sqrt(pt.nx * pt.nx + pt.ny * pt.ny)
            assertEquals(1f, len, 0.01f)
            assertTrue(pt.u in 0f..1f)
        }
    }

    @Test
    fun highAmplitudeExpandsDepthAndIntensityOverQuietIdle() {
        val quietInner = computeDotSample(
            rowIndex = 0,
            rowCount = 5,
            waveHeight = 0.7f,
            amplitude = 0.14f,
            minRadiusPx = 2f,
            maxRadiusPx = 8f,
        )
        val loudInner = computeDotSample(
            rowIndex = 0,
            rowCount = 5,
            waveHeight = 0.7f,
            amplitude = 0.90f,
            minRadiusPx = 2f,
            maxRadiusPx = 8f,
        )
        val quietOuterRow = computeDotSample(
            rowIndex = 4,
            rowCount = 5,
            waveHeight = 0.7f,
            amplitude = 0.14f,
            minRadiusPx = 2f,
            maxRadiusPx = 8f,
        )
        val loudOuterRow = computeDotSample(
            rowIndex = 4,
            rowCount = 5,
            waveHeight = 0.7f,
            amplitude = 0.90f,
            minRadiusPx = 2f,
            maxRadiusPx = 8f,
        )

        assertNotNull(quietInner)
        assertNotNull(loudInner)
        assertTrue(loudInner!!.radiusPx > quietInner!!.radiusPx)
        assertTrue(loudInner.intensity > quietInner.intensity)
        assertTrue(loudInner.alpha > quietInner.alpha)
        assertNull(quietOuterRow)
        assertNotNull(loudOuterRow)
    }

    @Test
    fun waveHeightTravelsWithPhaseAndStaysNormalized() {
        val samples = (0 until 20).map { i ->
            computeWaveHeight(u = i / 20f, phase = 0.15f)
        }
        assertTrue(samples.all { it in 0f..1f })
        val min = samples.minOrNull() ?: 0f
        val max = samples.maxOrNull() ?: 0f
        assertTrue(max - min > 0.4f)

        val shifted = computeWaveHeight(u = 0.1f, phase = 0.45f)
        val base = computeWaveHeight(u = 0.1f, phase = 0.15f)
        assertTrue(kotlin.math.abs(shifted - base) > 0.05f)
    }
}
