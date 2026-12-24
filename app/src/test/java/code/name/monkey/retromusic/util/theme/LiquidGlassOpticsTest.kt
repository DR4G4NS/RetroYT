package code.name.monkey.retromusic.util.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassOpticsTest {
    @Test fun controlsAndCardsRespectTheSliderWithoutAnExtraOpacityFloor() {
        for (base in listOf(36, 41, 99, 117)) {
            val alphas = (0..100).map { LiquidGlassOptics.fromTransparency(it).surfaceAlpha(base) }
            assertTrue(alphas.zipWithNext().all { (a, b) -> a >= b })
            assertEquals((base * .4642f).toInt(), alphas[65])
            assertEquals((base * .18f).toInt(), alphas.last())
        }
        assertEquals(.96f, LiquidGlassOptics.fromTransparency(100).controlBlurSigmaDp, .0001f)
    }

    @Test fun invalidStoredPercentagesClampToTheSameSafeEndpointsAsTheSlider() {
        val frosted = LiquidGlassOptics.fromTransparency(0)
        val clear = LiquidGlassOptics.fromTransparency(100)
        for (percent in listOf(Int.MIN_VALUE, -100, -1)) {
            assertEquals(frosted, LiquidGlassOptics.fromTransparency(percent))
        }
        for (percent in listOf(101, 200, Int.MAX_VALUE)) {
            assertEquals(clear, LiquidGlassOptics.fromTransparency(percent))
        }
    }

    @Test fun theWholeSliderRangeIsFiniteBoundedAndMovesAllOpticsInTheExpectedDirection() {
        val values = (0..100).map { LiquidGlassOptics.fromTransparency(it) }
        values.forEach { optics ->
            bounded("alpha", optics.alphaMultiplier, .18f, 2.50f)
            bounded("blur", optics.blurSigmaDp, .8f, 6.5f)
            bounded("control blur", optics.controlBlurSigmaDp, .96f, 7.8f)
            bounded("refraction", optics.refractionDp, 6f, 18f)
            bounded("dispersion", optics.dispersionDp, 1.2f, 5.4f)
            bounded("edge band", optics.edgeBandDp, 12f, 26f)
        }
        values.zipWithNext().forEach { (before, after) ->
            assertTrue("Clearer glass must not become more opaque", after.alphaMultiplier <= before.alphaMultiplier)
            assertTrue("Clearer glass must not blur more", after.blurSigmaDp <= before.blurSigmaDp)
            assertTrue("Refraction must not reverse while sliding", after.refractionDp >= before.refractionDp)
            assertTrue("Dispersion must not reverse while sliding", after.dispersionDp >= before.dispersionDp)
            assertTrue("The edge band must not reverse while sliding", after.edgeBandDp >= before.edgeBandDp)
        }
        val default = LiquidGlassOptics.fromTransparency(65)
        assertEquals("The default clears the old 0.5695 veil", .4642f, default.alphaMultiplier, .0001f)
        assertEquals(2.795f, default.blurSigmaDp, .0001f)
        assertTrue(default.alphaMultiplier < values.first().alphaMultiplier)
        assertTrue(default.alphaMultiplier > values.last().alphaMultiplier)
        assertTrue(default.blurSigmaDp < values.first().blurSigmaDp)
        assertTrue(default.blurSigmaDp > values.last().blurSigmaDp)
        assertTrue(default.refractionDp > values.first().refractionDp)
        assertTrue(default.refractionDp < values.last().refractionDp)
    }

    private fun bounded(label: String, value: Float, minimum: Float, maximum: Float) {
        assertTrue("$label must be finite", value.isFinite())
        assertTrue("$label outside its safe optical range", value >= minimum - 1e-5f && value <= maximum + 1e-5f)
    }
}
