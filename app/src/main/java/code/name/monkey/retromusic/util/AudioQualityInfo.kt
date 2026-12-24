package code.name.monkey.retromusic.util

import java.text.NumberFormat

/** Validated audio properties. Missing decoder/tag values stay unknown, never zero or negative. */
data class AudioQualityInfo(
    val format: String? = null,
    val durationMs: Long? = null,
    val bitrateKbps: Long? = null,
    val sampleRateHz: Int? = null,
    val bitsPerSample: Int? = null,
    val bitrateEstimated: Boolean = false,
) {
    fun mergeFallback(fallback: AudioQualityInfo): AudioQualityInfo = AudioQualityInfo(
        format = format?.takeIf { it.isNotBlank() } ?: fallback.format,
        durationMs = positive(durationMs) ?: positive(fallback.durationMs),
        bitrateKbps = positive(bitrateKbps) ?: positive(fallback.bitrateKbps),
        sampleRateHz = positive(sampleRateHz) ?: positive(fallback.sampleRateHz),
        bitsPerSample = positive(bitsPerSample) ?: positive(fallback.bitsPerSample),
        bitrateEstimated = if (positive(bitrateKbps) != null) bitrateEstimated else fallback.bitrateEstimated,
    )

    fun estimateMissingBitrate(fileSizeBytes: Long): AudioQualityInfo {
        if (positive(bitrateKbps) != null || fileSizeBytes <= 0L || positive(durationMs) == null) return this
        val estimate = (fileSizeBytes.toDouble() * 8.0 / durationMs!!).toLong()
        return if (estimate > 0L) copy(bitrateKbps = estimate, bitrateEstimated = true) else this
    }

    fun bitrateLabel(): String = positive(bitrateKbps)?.let {
        "${if (bitrateEstimated) "≈ " else ""}$it kb/s"
    } ?: "—"

    fun sampleRateLabel(): String = positive(sampleRateHz)?.let { "$it Hz" } ?: "—"

    fun summary(): String = buildList {
        format?.takeIf { it.isNotBlank() }?.let(::add)
        positive(bitsPerSample)?.let { add("$it-bit") }
        positive(bitrateKbps)?.let { add(bitrateLabel()) }
        positive(sampleRateHz)?.let {
            val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 3 }
            add("${number.format(it / 1000.0)} kHz")
        }
    }.joinToString(" • ").ifEmpty { "—" }

    private fun positive(value: Long?): Long? = value?.takeIf { it > 0L }
    private fun positive(value: Int?): Int? = value?.takeIf { it > 0 }
}
