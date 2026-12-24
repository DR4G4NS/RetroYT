package code.name.monkey.retromusic.streaming

import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamExtractor
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import java.io.IOException
import java.util.Locale
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization

internal class NewPipeStreamingExtractor(
    private val displayHeight: Int = Int.MAX_VALUE,
    private val canDecode: (org.schabi.newpipe.extractor.stream.VideoStream) -> Boolean = { true }
) : StreamingExtractor {
    private data class Continuation(val handler: SearchQueryHandler, val page: Page)
    private val continuations = StreamingSearchContinuationStore<List<Continuation>>()
    init {
        synchronized(NewPipeStreamingExtractor::class.java) {
            if (NewPipe.getDownloader() == null) {
                val locale = Locale.getDefault()
                NewPipe.init(NewPipeDownloader(), Localization.fromLocale(locale),
                    ContentCountry(locale.country.ifBlank { "US" }))
            }
        }
    }

    override fun search(query: String): List<StreamingTrack> = searchPage(query).tracks

    override fun searchAlbums(query: String): List<StreamingAlbum> {
        val service = ServiceList.YouTube
        val handler = service.searchQHFactory.fromQuery(query,
            listOf(YoutubeSearchQueryHandlerFactory.MUSIC_ALBUMS), "")
        val result = SearchInfo.getInfo(service, handler)
        checkSearchErrors(result.relatedItems, result.errors)
        return result.relatedItems.filterIsInstance<PlaylistInfoItem>().mapNotNull { item ->
            val id = runCatching { service.playlistLHFactory.getId(item.url) }.getOrNull() ?: return@mapNotNull null
            StreamingAlbum(id, item.name.take(512), item.uploaderName.orEmpty().take(256),
                streamingProviderThumbnail(item.thumbnails),
                item.streamCount.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt()).validated()
        }.distinctBy { it.id }.take(20)
    }

    override fun albumTracks(album: StreamingAlbum): StreamingAlbumTracks {
        val service = ServiceList.YouTube
        val info = PlaylistInfo.getInfo(service, album.playlistUrl)
        checkSearchErrors(info.relatedItems, info.errors)
        val tracks = toTracks(info.relatedItems).toMutableList()
        var next = info.nextPage?.takeIf(Page::isValid)
        var pages = 1
        // Albums ordinarily fit in one page. Keep exceptional collections bounded and visible.
        while (next != null && tracks.size < StreamingLibraryLimits.QUEUE && pages++ < 20) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Album load cancelled")
            val current = next
            val page = PlaylistInfo.getMoreItems(service, album.playlistUrl, current)
            checkSearchErrors(page.items, page.errors)
            tracks.addAll(toTracks(page.items))
            next = page.nextPage?.takeIf(Page::isValid)?.takeUnless { samePage(current, it) }
        }
        return StreamingAlbumTracks(tracks.take(StreamingLibraryLimits.QUEUE),
            truncated = next != null || tracks.size > StreamingLibraryLimits.QUEUE)
    }

    override fun searchPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = false)

    override fun searchMusicPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = true)

    override fun searchVideoPage(query: String, continuation: String?): StreamingSearchResultsPage =
        searchPage(query, continuation, musicOnly = false, videoOnly = true)

    private fun searchPage(query: String, continuation: String?, musicOnly: Boolean,
        videoOnly: Boolean = false): StreamingSearchResultsPage {
        val normalized = StreamingSearchQuery.normalize(query)
        // Separate opaque continuation namespaces so an ordinary catalogue cursor cannot enter
        // the radio when the same artist/query has also been searched in the browsing UI.
        val requestKey = (when {
            videoOnly -> "videos\u0000"
            musicOnly -> "music\u0000"
            else -> "browse\u0000"
        }) + normalized
        if (continuation != null) {
            val saved = continuations.get(continuation, requestKey)
                ?: throw StreamingSearchPageExpiredException()
            val source = saved.first()
            val page = SearchInfo.getMoreItems(ServiceList.YouTube, source.handler, source.page)
            checkSearchErrors(page.items, page.errors)
            val next = page.nextPage?.takeIf(Page::isValid)?.takeUnless { samePage(source.page, it) }
            val remaining = saved.drop(1) + listOfNotNull(next?.let { Continuation(source.handler, it) })
            val tracks = toTracks(page.items).let { tracks ->
                if (musicOnly) tracks.filterNot(StreamingMusicDiscovery::isClearlyNonMusic) else tracks
            }
            return StreamingSearchResultsPage(tracks, rememberSources(requestKey, remaining))
        }
        StreamingSearchQuery.videoId(normalized)?.let { id ->
            if (musicOnly) return StreamingSearchResultsPage(emptyList())
            val extractor = ServiceList.YouTube.getStreamExtractor(StreamingUrls.watchUrl(id))
            extractor.fetchPage()
            return StreamingSearchResultsPage(listOf(StreamingTrack(
                id, extractor.name, extractor.uploaderName,
                StreamingUrls.durationMillis(extractor.length),
                streamingProviderThumbnail(extractor.thumbnails)
            )))
        }
        if (videoOnly) {
            val page = fetchSearchPage(normalized, StreamingSearchFilter.MUSIC_VIDEOS, requestKey)
            return StreamingSearchResultsPage(page.tracks, page.nextPageToken)
        }
        var requests = 0
        val result = StreamingCatalogueSearch(musicOnly) { text, filter ->
            if (++requests > 2) {
                // Recovery is optional when earlier catalogues already produced results. A slow
                // third endpoint must not spend the whole deadline and discard those songs.
                NewPipeDownloader.withDeadline(6_000L) { fetchSearchPage(text, filter, requestKey) }
            } else fetchSearchPage(text, filter, requestKey)
        }.searchPage(normalized)
        val sources = result.continuations.flatMap { continuations.get(it, requestKey).orEmpty() }
        result.continuations.forEach(continuations::remove)
        return StreamingSearchResultsPage(result.tracks, rememberSources(requestKey, sources))
    }

    override fun clearSearchPages() = continuations.clear()

    private fun fetchSearchPage(query: String, filter: StreamingSearchFilter, request: String): StreamingSearchPage {
        val service = ServiceList.YouTube
        val queryHandler = service.searchQHFactory.fromQuery(
            query,
            listOf(when (filter) {
                StreamingSearchFilter.SONGS -> YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
                StreamingSearchFilter.MUSIC_VIDEOS -> YoutubeSearchQueryHandlerFactory.MUSIC_VIDEOS
                StreamingSearchFilter.VIDEOS -> YoutubeSearchQueryHandlerFactory.VIDEOS
                StreamingSearchFilter.ALL -> YoutubeSearchQueryHandlerFactory.ALL
            }),
            ""
        )
        val searchInfo = SearchInfo.getInfo(service, queryHandler)
        checkSearchErrors(searchInfo.relatedItems, searchInfo.errors)
        val tracks = toTracks(searchInfo.relatedItems)
        return StreamingSearchPage(tracks, searchInfo.searchSuggestion.orEmpty(),
            remember(request, queryHandler, searchInfo.nextPage))
    }

    private fun checkSearchErrors(items: List<InfoItem>, errors: List<Throwable>) {
        if (items.isEmpty() && errors.isNotEmpty()) {
            // Keep network/blocked/unavailable errors distinguishable at the repository boundary.
            when (val cause = errors.first()) {
                is IOException -> throw cause
                is ExtractionException -> throw cause
                else -> throw ParsingException("YouTube Music catalogue unavailable", cause)
            }
        }
    }

    private fun toTracks(items: List<InfoItem>): List<StreamingTrack> {
        val service = ServiceList.YouTube
        return items
            .filterIsInstance<StreamInfoItem>()
            .mapNotNull { item ->
                val id = runCatching { service.streamLHFactory.getId(item.url) }.getOrNull()
                    ?.takeIf(StreamingUrls::isVideoId) ?: return@mapNotNull null
                StreamingTrack(
                    id = id,
                    title = item.name,
                    artist = item.uploaderName.orEmpty(),
                    durationMs = StreamingUrls.durationMillis(item.duration),
                    thumbnailUrl = streamingProviderThumbnail(item.thumbnails)
                )
            }
    }

    private fun remember(query: String, handler: SearchQueryHandler, page: Page?): String? =
        page?.takeIf(Page::isValid)?.let { rememberSources(query, listOf(Continuation(handler, it))) }

    private fun rememberSources(query: String, sources: List<Continuation>): String? =
        sources.takeIf { it.isNotEmpty() }?.let { continuations.put(query, it) }

    private fun samePage(first: Page, second: Page) = first.url == second.url && first.id == second.id &&
        first.ids == second.ids && (first.body ?: byteArrayOf()).contentEquals(second.body ?: byteArrayOf())

    override fun resolve(videoId: String): ResolvedStreamingAudio =
        resolve(videoId, StreamingQuality.MAXIMUM)

    override fun resolve(videoId: String, quality: StreamingQuality): ResolvedStreamingAudio {
        // StreamInfo also extracts video streams, subtitles and recommendations. Only the audio
        // rendition is needed on ExoPlayer's loading path.
        val extractor = ServiceList.YouTube.getStreamExtractor(StreamingUrls.watchUrl(videoId))
        extractor.fetchPage()
        return audio(extractor, quality)
    }

    private fun audio(extractor: StreamExtractor, quality: StreamingQuality): ResolvedStreamingAudio {
        val stream = selectAudioStream(extractor.audioStreams, quality)
            ?: throw StreamingException(StreamingFailure.UNSUPPORTED)
        return ResolvedStreamingAudio(
            stream.content, stream.format!!.mimeType, stream.bitrateKbps(),
            stream.codec?.takeIf { it.isNotBlank() }, quality
        )
    }

    override fun relatedTracksPage(seedId: String, continuation: String?): StreamingSearchResultsPage {
        try {
            return YouTubeMusicRadio.fetch(seedId, continuation)
        } catch (failure: ParsingException) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Music radio cancelled")
            // Invalid/expired public continuations advance to a fresh seed, rather than retrying
            // an unusable cursor forever. Network/blocked failures keep their original meaning.
        }
        // A channel can publish songs and "I bought a new car". Neither uploader identity nor
        // guessed title keywords establish musical provenance for generic YouTube recommendations.
        // The radio owner can discover other Music songs/videos via searchMusicPage instead.
        return StreamingSearchResultsPage(emptyList())
    }

    override fun resolveVideo(videoId: String, quality: StreamingQuality): ResolvedStreamingVideo {
        val extractor = ServiceList.YouTube.getStreamExtractor(StreamingUrls.watchUrl(videoId))
        extractor.fetchPage()
        return video(extractor, quality, null)
    }

    override fun resolvePair(videoId: String, quality: StreamingQuality): Pair<ResolvedStreamingAudio, ResolvedStreamingVideo?> {
        val page = ServiceList.YouTube.getStreamExtractor(StreamingUrls.watchUrl(videoId))
        page.fetchPage()
        val audio = audio(page, quality)
        val video = try { video(page, quality, audio) } catch (error: StreamingException) {
            if (error.failure != StreamingFailure.UNSUPPORTED) throw error
            null
        }
        return audio to video
    }

    private fun video(extractor: StreamExtractor, quality: StreamingQuality, selectedAudio: ResolvedStreamingAudio?): ResolvedStreamingVideo {
        val video = selectVideoStream(extractor.videoStreams + extractor.videoOnlyStreams, quality,
            maxHeight = displayHeight, supported = canDecode)
            ?: throw StreamingException(StreamingFailure.UNSUPPORTED)
        val audio = if (video.isVideoOnly) selectedAudio ?: audio(extractor, quality) else null
        return ResolvedStreamingVideo(video.content, video.format!!.mimeType,
            audio?.url, audio?.mimeType, video.videoHeight())
    }

    override fun downloadFormats(videoId: String): List<StreamingDownloadFormat> {
        val extractor = ServiceList.YouTube.getStreamExtractor(StreamingUrls.watchUrl(videoId))
        extractor.fetchPage()
        val thumbnail = streamingProviderThumbnail(extractor.thumbnails)
        val audioStreams = originalAudioStreams(extractor.audioStreams)
        // Android MediaMuxer accepts MP4 video with AAC audio. Other original audio formats
        // remain available on their own rather than offering an unplayable mixed container.
        val aac = selectAudioStream(audioStreams.filter { it.format?.mimeType == "audio/mp4" })
        val audio = audioStreams.map { stream ->
            StreamingDownloadFormat("audio-${stream.id}", stream.content, stream.format!!.mimeType,
                stream.format!!.suffix, stream.bitrateKbps(), thumbnailUrl = thumbnail)
        }
        val videos = (extractor.videoStreams + extractor.videoOnlyStreams)
            .filter(::isSupportedVideoStream).filter { !it.isVideoOnly ||
                (it.format?.mimeType == "video/mp4" && aac != null &&
                    it.codec?.startsWith("avc") == true) }
            .map { stream -> StreamingDownloadFormat(
                id = "video-${stream.id}", url = stream.content, mimeType = stream.format!!.mimeType,
                extension = stream.format!!.suffix, bitrateKbps = (stream.bitrate / 1000).coerceAtLeast(0),
                height = stream.videoHeight(), hasAudio = !stream.isVideoOnly || aac != null,
                hasVideo = true, audioUrl = if (stream.isVideoOnly) aac?.content else null,
                audioMimeType = if (stream.isVideoOnly) aac?.format?.mimeType else null,
                thumbnailUrl = thumbnail, fps = stream.fps
            ) }
        return (audio + videos).distinctBy { it.id }
            .sortedWith(compareBy<StreamingDownloadFormat> { it.hasVideo }
                .thenBy { it.height }.thenBy { it.bitrateKbps })
    }
}
