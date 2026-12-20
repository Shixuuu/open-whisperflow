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
            left = 0f,
            top = 0f,
            right = 400f,
            bottom = 800f,
            cornerRadius = 40f,
            spacingPx = 20f,
        )

        assertTrue(points.size > 80)
        assertTrue(points.any { it.y <= 5f && it.ny > 0.9f })
        assertTrue(points.any { it.x >= 395f && it.nx < -0.9f })
        assertTrue(points.any { it.y >= 795f && it.ny < -0.9f })
        assertTrue(points.any { it.x <= 5f && it.nx > 0.9f })

        points.forEach { pt ->
            val len = kotlin.math.sqrt(pt.nx * pt.nx + pt.ny * pt.ny)
            assertEquals(1f, len, 0.01f)
            assertTrue(pt.u in 0f..1f)
        }
    }

    @Test
    fun roundedRectInwardDistanceMatchesEdgesCornersAndInterior() {
        val w = 400f
        val h = 800f
        val r = 40f

        assertEquals(0f, roundedRectInwardDistance(200f, 0f, w, h, r), 0.1f)
        assertEquals(20f, roundedRectInwardDistance(200f, 20f, w, h, r), 0.1f)
        assertEquals(20f, roundedRectInwardDistance(20f, 400f, w, h, r), 0.1f)
        assertEquals(20f, roundedRectInwardDistance(380f, 400f, w, h, r), 0.1f)
        assertEquals(20f, roundedRectInwardDistance(200f, 780f, w, h, r), 0.1f)
        assertTrue(roundedRectInwardDistance(0f, 0f, w, h, r) < -10f)
        assertTrue(roundedRectInwardDistance(200f, 400f, w, h, r) > 150f)
    }

    @Test
    fun highAmplitudeExpandsWaveReachDensityAndAlpha() {
        val quietReach = computeWaveReachPx(
            baseDepthPx = 10f,
            dynamicDepthPx = 30f,
            waveHeight = 0.75f,
            amplitude = 0.14f,
        )
        val loudReach = computeWaveReachPx(
            baseDepthPx = 10f,
            dynamicDepthPx = 30f,
            waveHeight = 0.75f,
            amplitude = 0.92f,
        )
        assertTrue(loudReach > quietReach)

        val quietEdge = computeAsciiCellSample(
            inwardDistPx = 4f,
            waveReachPx = quietReach,
            waveHeight = 0.75f,
            amplitude = 0.14f,
        )
        val loudEdge = computeAsciiCellSample(
            inwardDistPx = 4f,
            waveReachPx = loudReach,
            waveHeight = 0.75f,
            amplitude = 0.92f,
        )
        val outsideWave = computeAsciiCellSample(
            inwardDistPx = loudReach + 10f,
            waveReachPx = loudReach,
            waveHeight = 0.75f,
            amplitude = 0.92f,
        )

        assertNotNull(quietEdge)
        assertNotNull(loudEdge)
        assertNull(outsideWave)
        assertTrue(loudEdge!!.alpha > quietEdge!!.alpha)
        assertTrue(loudEdge.intensity > quietEdge.intensity)
        assertTrue(
            ASCII_DENSITY_RAMP.indexOf(loudEdge.glyph) >=
                ASCII_DENSITY_RAMP.indexOf(quietEdge.glyph),
        )
    }

    @Test
    fun densityRampTapersMonotonicallyFromEdgeToCrest() {
        assertEquals(ASCII_DENSITY_RAMP.first(), glyphForDensity(0f))
        assertEquals(ASCII_DENSITY_RAMP.last(), glyphForDensity(1f))

        val edgeSample = computeAsciiCellSample(
            inwardDistPx = 1f,
            waveReachPx = 40f,
            waveHeight = 0.8f,
            amplitude = 0.85f,
        )!!
        val innerSample = computeAsciiCellSample(
            inwardDistPx = 34f,
            waveReachPx = 40f,
            waveHeight = 0.8f,
            amplitude = 0.85f,
        )!!

        assertTrue(edgeSample.alpha > innerSample.alpha)
        assertTrue(
            ASCII_DENSITY_RAMP.indexOf(edgeSample.glyph) >
                ASCII_DENSITY_RAMP.indexOf(innerSample.glyph),
        )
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
