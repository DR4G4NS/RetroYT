/*
 * Copyright (c) 2019 Hemanth Savarala.
 *
 * Licensed under the GNU General Public License v3
 *
 * This is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by
 *  the Free Software Foundation either version 3 of the License, or (at your option) any later version.
 *
 * This software is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 * without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 * See the GNU General Public License for more details.
 */
package code.name.monkey.retromusic.glide.audiocover

import android.content.Context
import android.media.MediaMetadataRetriever
import code.name.monkey.retromusic.util.MusicUtil
import code.name.monkey.retromusic.streaming.downloads.StreamingOfflineMetadata
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.data.DataFetcher
import java.io.ByteArrayInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

class AudioFileCoverFetcher(
    private val context: Context,
    private val model: AudioFileCover
) : DataFetcher<InputStream> {
    private var stream: InputStream? = null
    @Volatile private var cancelled = false

    override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
        try {
            stream = firstAvailableCover(::embeddedCover, ::downloadedCover, ::fileCover, ::albumCover)
            if (!cancelled) callback.onDataReady(stream)
        } catch (e: Exception) {
            if (!cancelled) callback.onLoadFailed(e)
        }
    }

    private fun embeddedCover(): InputStream? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(model.filePath)
            retriever.embeddedPicture?.takeIf { it.isNotEmpty() }?.let(::ByteArrayInputStream)
        } catch (e: RuntimeException) {
            // Unsupported/missing files may still have folder or MediaStore artwork.
            null
        } finally {
            try {
                retriever.release()
            } catch (ignore: Exception) {
                // Continue to the remaining artwork sources if the decoder cannot release.
            }
        }
    }

    private fun fileCover(): InputStream? = try {
        AudioFileCoverUtils.fallback(model.filePath)
    } catch (e: FileNotFoundException) {
        null
    }

    private fun downloadedCover(): InputStream? = StreamingOfflineMetadata.artworkForPath(context, model.filePath)?.inputStream()

    private fun albumCover(): InputStream? {
        val albumId = model.fallbackAlbumId ?: return null
        return context.contentResolver.openInputStream(MusicUtil.getMediaStoreAlbumCoverUri(albumId))
    }

    override fun cleanup() {
        // already cleaned up in loadData and ByteArrayInputStream will be GC'd
        if (stream != null) {
            try {
                stream?.close()
            } catch (ignore: IOException) {
                // can't do much about it
            }
        }
    }

    override fun cancel() {
        cancelled = true
    }

    override fun getDataClass(): Class<InputStream> {
        return InputStream::class.java
    }

    override fun getDataSource(): DataSource {
        return DataSource.LOCAL
    }
}

/** A failing parser or inaccessible folder must not suppress the MediaStore album fallback. */
internal fun firstAvailableCover(vararg sources: () -> InputStream?): InputStream? {
    for (source in sources) {
        try { source()?.let { return it } }
        catch (_: IOException) { /* Try the next independently owned source. */ }
        catch (_: RuntimeException) { /* Legacy paths/decoders may be unavailable under scoped storage. */ }
    }
    return null
}
