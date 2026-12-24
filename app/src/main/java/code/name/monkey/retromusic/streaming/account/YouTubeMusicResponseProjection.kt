package code.name.monkey.retromusic.streaming.account

/** Keep catalogue fields, including text-run endpoints, while omitting large action menus. */
internal object YouTubeMusicResponseProjection {
    // Text and navigation objects stay intact: links and artist page types live inside their runs.
    private const val CARD = "title,subtitle,navigationEndpoint,thumbnail,thumbnailRenderer,itemCount,isPlayable,musicItemRendererDisplayPolicy"
    private const val RESPONSIVE = "flexColumns,fixedColumns,playlistItemData,navigationEndpoint,overlay,thumbnail,thumbnailRenderer,isPlayable,musicItemRendererDisplayPolicy"
    private const val TRACK_ROWS = "musicTwoColumnItemRenderer($CARD),musicResponsiveListItemRenderer($RESPONSIVE)"
    private const val PLAYLIST_ROWS = "musicTwoRowItemRenderer($CARD),$TRACK_ROWS"
    private const val CURSOR = "continuationItemRenderer(continuationEndpoint)"

    private fun playlistFields(): String {
        val actionRows = "$PLAYLIST_ROWS,$CURSOR"
        val shelf = "contents($actionRows),continuations"
        val grid = "items($actionRows),continuations"
        val section = "contents(gridRenderer($grid)," +
            "musicShelfRenderer($shelf),musicPlaylistShelfRenderer($shelf),musicEmptyStateRenderer),continuations"
        val tabs = "tabs(tabRenderer(selected,content(sectionListRenderer($section))))"
        val continuations = "gridContinuation($grid),sectionListContinuation($section),musicShelfContinuation($shelf)"
        val actions = "appendContinuationItemsAction(continuationItems($actionRows)),reloadContinuationItemsCommand(continuationItems($actionRows))"
        return "contents(singleColumnBrowseResultsRenderer($tabs),twoColumnBrowseResultsRenderer($tabs))," +
            "continuationContents($continuations),onResponseReceivedActions($actions)," +
            "onResponseReceivedCommands($actions),onResponseReceivedEndpoints($actions)"
    }

    // Separate masks prevent repeated nested selectors from creating enormous request URLs.
    val playlistsFields = playlistFields()
    // A narrow shelf-only mask drops Android's itemSectionRenderer/elementRenderer pages.
    // Preserve the native content tree and its cursor but omit framework updates and the header.
    const val tracksFields = "contents,continuationContents,onResponseReceivedActions,onResponseReceivedCommands,onResponseReceivedEndpoints"
}
