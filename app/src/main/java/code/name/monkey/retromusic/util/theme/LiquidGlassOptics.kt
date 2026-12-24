package code.name.monkey.retromusic.util.theme

/** One bounded optical profile: clearer glass has less frost and a more distinct curved edge. */
internal data class LiquidGlassOptics(
    val alphaMultiplier: Float,
    val blurSigmaDp: Float,
    val refractionDp: Float,
    val dispersionDp: Float,
    val edgeBandDp: Float,
) {
    /** Preview and live surfaces share one alpha curve, including the 100% endpoint. */
    fun surfaceAlpha(base: Int) = (base * alphaMultiplier).toInt().coerceIn(0, 255)

    val controlBlurSigmaDp get() = blurSigmaDp * 1.2f

    companion object {
        fun fromTransparency(percent: Int): LiquidGlassOptics {
            val clear = percent.coerceIn(0, 100) / 100f
            val frost = 1f - clear
            return LiquidGlassOptics(
                alphaMultiplier = .18f + 2.32f * frost * frost,
                blurSigmaDp = 6.5f - 5.7f * clear,
                refractionDp = 6f + 12f * clear,
                dispersionDp = 1.2f + 4.2f * clear,
                edgeBandDp = 12f + 14f * clear,
            )
        }
    }
}
