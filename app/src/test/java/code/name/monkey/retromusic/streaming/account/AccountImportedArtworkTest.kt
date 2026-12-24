package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.*
import org.junit.Test

/** Checks native imported artwork without network calls. */
class AccountImportedArtworkTest {
    @Test fun missingNativeArtworkUsesTheValidatedTrackIdForItsCanonicalThumbnail() {
        val track = nativeTracks().single()
        assertEquals("abcdefghijk", track.id)
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg", track.thumbnailUrl)
    }

    @Test fun acceptsTheNativeAlternateThumbnailRendererPath() {
        val alternate = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"
        assertEquals(alternate, nativeTracks(alternate = alternate).single().thumbnailUrl)
    }

    @Test fun validPrimaryThumbnailTakesPrecedenceOverTheAlternatePath() {
        val primary = "https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg"
        val alternate = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg"
        assertEquals(primary, nativeTracks(primary = primary, alternate = alternate).single().thumbnailUrl)
    }

    @Test fun neverRetainsSignedArtworkAndUsesTheCanonicalFallbackInstead() {
        val signed = "https://i.ytimg.com/vi/abcdefghijk/hqdefault.jpg?signature=fixture-signature&expire=1"
        val thumbnail = nativeTracks(primary = signed).single().thumbnailUrl
        assertEquals("https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg", thumbnail)
        assertFalse(thumbnail.orEmpty().contains("signature"))
        assertFalse(thumbnail.orEmpty().contains("expire"))
    }

    @Test fun invalidVideoIdProducesNoTrackAndNoArtworkFallback() {
        assertTrue(nativeTracks(id = "bad/redirect?fixture=1").isEmpty())
    }

    private fun nativeTracks(primary: String? = null, alternate: String? = null, id: String = "abcdefghijk") =
        YouTubeMusicLibraryParser.parseTracks("""{"contents":{"sectionListRenderer":{"contents":[{
            "musicPlaylistShelfRenderer":{"contents":[{"musicTwoColumnItemRenderer":{
                "title":{"runs":[{"text":"Synthetic song"}]},
                "navigationEndpoint":{"watchEndpoint":{"videoId":"$id"}},
                "subtitle":{"runs":[{"text":"Synthetic artist"},{"text":" • "},{"text":"3:00"}]}
                ${primary?.let { ",\"thumbnail\":${thumbnail(it)}" }.orEmpty()}
                ${alternate?.let { ",\"thumbnailRenderer\":${thumbnail(it)}" }.orEmpty()}
            }}]}
        }]}}}""").tracks

    private fun thumbnail(url: String) = """{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"$url","width":320,"height":180}]}}}"""
}
