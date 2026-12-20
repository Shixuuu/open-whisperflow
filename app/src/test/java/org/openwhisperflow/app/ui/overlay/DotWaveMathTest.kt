package org.openwhisperflow.app.ui.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
    fun samplePerimeterPointWrapsSmoothlyAcrossBounds() {
        val p0 = samplePerimeterPoint(0f, 0f, 0f, 400f, 800f, 32f)
        val p1 = samplePerimeterPoint(1f, 0f, 0f, 400f, 800f, 32f)
        val pNeg = samplePerimeterPoint(-0.25f, 0f, 0f, 400f, 800f, 32f)
        val pPos = samplePerimeterPoint(0.75f, 0f, 0f, 400f, 800f, 32f)

        assertEquals(p0.x, p1.x, 0.1f)
        assertEquals(p0.y, p1.y, 0.1f)
        assertEquals(pNeg.x, pPos.x, 0.5f)
        assertEquals(pNeg.y, pPos.y, 0.5f)
    }

    @Test
    fun highAmplitudeExpandsWaveReachAndAuroraParticles() {
        val quietReach = computeWaveReachPx(
            baseDepthPx = 10f,
            dynamicDepthPx = 40f,
            waveHeight = 0.75f,
            amplitude = 0.14f,
        )
        val loudReach = computeWaveReachPx(
            baseDepthPx = 10f,
            dynamicDepthPx = 40f,
            waveHeight = 0.75f,
            amplitude = 0.92f,
        )
        assertTrue(loudReach > quietReach)

        val seed = ParticleSeed(
            baseU = 0.25f,
            driftSpeed = 0.02f,
            floatSpeed = 0.5f,
            phaseOffset = 0.5f,
            reachFactor = 0.8f,
            sizeFactor = 1f,
            lateralSway = 0.005f,
            tintT = 0.5f,
        )
        val quietMote = computeParticleSample(
            seed = seed,
            timeSec = 0f,
            amplitude = 0.15f,
            globalAlphaScale = 1f,
            left = 0f,
            top = 0f,
            right = 400f,
            bottom = 800f,
            cornerRadius = 28f,
            minInwardPx = 4f,
            maxInwardPx = 48f,
            baseCoreRadiusPx = 2f,
        )
        val loudMote = computeParticleSample(
            seed = seed,
            timeSec = 0f,
            amplitude = 0.92f,
            globalAlphaScale = 1f,
            left = 0f,
            top = 0f,
            right = 400f,
            bottom = 800f,
            cornerRadius = 28f,
            minInwardPx = 4f,
            maxInwardPx = 48f,
            baseCoreRadiusPx = 2f,
        )

        assertNotNull(quietMote)
        assertNotNull(loudMote)
        assertTrue(loudMote!!.alpha > quietMote!!.alpha)
        assertTrue(loudMote.coreRadiusPx > quietMote.coreRadiusPx)
        assertTrue(loudMote.haloRadiusPx > loudMote.coreRadiusPx)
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

    @Test
    fun auroraColorStaysWithinLuminousBlueSpectrum() {
        val c1 = auroraColorAt(0.1f, 0.2f)
        val c2 = auroraColorAt(0.6f, 0.2f)
        assertTrue(c1.blue >= c1.red)
        assertTrue(c2.blue >= c2.red)
    }

    @Test
    fun asciiBitParticlesEmitOnlyBinaryGlyphsAndFlipOverTime() {
        val seed = ParticleSeed(
            baseU = 0.4f,
            driftSpeed = 0.005f,
            floatSpeed = 0.1f,
            phaseOffset = 0.2f,
            reachFactor = 0.6f,
            sizeFactor = 1f,
            lateralSway = 0.003f,
            tintT = 0.7f,
        )
        val seen = (0..12).map { step ->
            computeBitGlyph(seed, step * 0.6f)
        }.toSet()
        assertTrue("Expected only binary ASCII glyphs, got $seen", seen.all { it == "0" || it == "1" })
        assertTrue("Expected glyph to flip between 0 and 1 over time, got $seen", seen.size == 2)
    }
}
