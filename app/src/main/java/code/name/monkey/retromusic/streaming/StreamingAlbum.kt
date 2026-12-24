package code.name.monkey.retromusic.streaming

/** A native YouTube Music album playlist, with its own artwork and ordered individual tracks. */
data class StreamingAlbum(
    val id: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val trackCount: Int? = null
) {
    internal fun validated(): StreamingAlbum? = takeIf {
        id.matches(Regex("[A-Za-z0-9_-]{10,150}")) && title.isNotBlank() &&
            title.length <= 512 && artist.length <= 256 &&
            (thumbnailUrl == null || StreamingUrls.isHttps(thumbnailUrl)) &&
            (trackCount == null || trackCount >= 0)
    }

    internal val playlistUrl: String get() = "https://www.youtube.com/playlist?list=$id"
}

data class StreamingAlbumTracks(
    val tracks: List<StreamingTrack>,
    val truncated: Boolean = false
)

data class StreamingAlbumViewState(
    val selected: StreamingAlbum? = null,
    val tracks: List<StreamingTrack> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val failure: StreamingFailure? = null,
    val truncated: Boolean = false
)
