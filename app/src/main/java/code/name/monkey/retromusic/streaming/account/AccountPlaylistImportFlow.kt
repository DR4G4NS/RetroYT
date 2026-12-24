package code.name.monkey.retromusic.streaming.account

/** Reads at most two pages and preserves their order before returning up to 100 distinct tracks. */
internal suspend fun readAccountPlaylistImport(
    request: suspend (String?) -> AccountPlaylistTracksPage
): AccountPlaylistImport {
    val tracks = mutableListOf<code.name.monkey.retromusic.streaming.StreamingTrack>()
    var pageToken: String? = null
    var pages = 0
    var truncated = false
    do {
        val page = try {
            request(pageToken)
        } catch (error: AccountAccessException) {
            if (pages == 1 && error.failure == AccountFailure.INVALID_RESPONSE && tracks.isNotEmpty()) {
                return AccountPlaylistImport(tracks.distinctBy { it.id }.take(100), truncated = true)
            }
            throw error
        }
        tracks.addAll(page.tracks)
        pageToken = page.nextPageToken
        truncated = page.truncated || tracks.distinctBy { it.id }.size > 100 || pageToken != null
        pages++
    } while (pageToken != null && pages < 2 && tracks.size < 100 && !page.truncated)
    return AccountPlaylistImport(tracks.distinctBy { it.id }.take(100), truncated)
}
