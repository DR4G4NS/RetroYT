package code.name.monkey.retromusic.streaming

import org.schabi.newpipe.extractor.Image

/** Prefer the largest real provider image, without manufacturing unverified video/album IDs. */
internal fun streamingProviderThumbnail(images: List<Image>): String? = images.asSequence()
    .filter { StreamingUrls.isHttps(it.url) }.maxWithOrNull(compareBy<Image> {
        it.width.coerceAtLeast(0).toLong() * it.height.coerceAtLeast(0)
    }.thenBy { it.height.coerceAtLeast(0) })?.url
