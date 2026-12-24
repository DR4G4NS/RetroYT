package code.name.monkey.retromusic.streaming.account

import org.junit.Assert.*
import org.junit.Test

class AccountLibraryParserTest {
    @Test fun readsPlaylistMetadataAndPaginationWithoutPersistingAccountData() {
        val page = AccountLibraryParser.parse("""{
            "items":[{"id":"PL_123-a","snippet":{"title":"  Mi música  "},
                "contentDetails":{"itemCount":42}}],"nextPageToken":"CAUQAA"
        }""")
        assertEquals(listOf(AccountPlaylist("PL_123-a", "Mi música", 42)), page.playlists)
        assertEquals("CAUQAA", page.nextPageToken)
        assertEquals("https://music.youtube.com/playlist?list=PL_123-a", page.playlists.single().youtubeMusicUrl)
    }

    @Test fun rejectsUntrustedIdsAndMalformedRowsAndDeduplicates() {
        val page = AccountLibraryParser.parse("""{"items":[
            {"id":"../redirect?token=secret","snippet":{"title":"bad"}},
            {"id":"PL_ok","snippet":{"title":"Valid"}},
            {"id":"PL_ok","snippet":{"title":"Duplicate"}},
            {"id":"PL_blank","snippet":{"title":" "}},
            {"id":"PL_object","snippet":{"title":{}}},null,7
        ]}""")
        assertEquals(listOf(AccountPlaylist("PL_ok", "Valid", null)), page.playlists)
    }

    @Test fun limitsPageSizeAndRejectsOverflowCounts() {
        val rows = (0..80).joinToString(",") {
            """{"id":"PL_$it","snippet":{"title":"Song"},"contentDetails":{"itemCount":999999999999}}"""
        }
        val page = AccountLibraryParser.parse("""{"items":[$rows]}""")
        assertEquals(50, page.playlists.size)
        assertTrue(page.playlists.all { it.itemCount == null })
    }

    @Test fun acceptsEmptyLibraryWithoutInventingPagination() {
        val page = AccountLibraryParser.parse("""{"items":[],"nextPageToken":""}""")
        assertTrue(page.playlists.isEmpty())
        assertNull(page.nextPageToken)
    }

    @Test fun distinguishesDeniedAndMalformedResponsesWithoutEchoingResponseBody() {
        for ((json, failure) in listOf(
            """{"error":{"message":"private server response"}}""" to AccountFailure.ACCESS_DENIED,
            "[]" to AccountFailure.INVALID_RESPONSE,
            "broken account response" to AccountFailure.INVALID_RESPONSE,
            "{}" to AccountFailure.INVALID_RESPONSE
        )) {
            try {
                AccountLibraryParser.parse(json)
                fail("Expected sanitized account failure")
            } catch (e: AccountAccessException) {
                assertEquals(failure, e.failure)
                assertEquals("Account request failed", e.message)
                assertNull(e.cause)
            }
        }
    }

    @Test fun rejectsInvalidAuthorizationHeaderValues() {
        assertTrue(isValidAccountToken("ya29.valid-token_123"))
        assertFalse(isValidAccountToken(""))
        assertFalse(isValidAccountToken("Bearer token"))
        assertFalse(isValidAccountToken("token\r\nX-Other: value"))
        assertFalse(isValidAccountToken("secret\u0000token"))
        assertFalse(isValidAccountToken("t".repeat(16_385)))
    }

    @Test fun importsStableTrackMetadataAndSafeArtworkWithoutInventingDuration() {
        val page = AccountLibraryParser.parseTracks("""{"items":[{
            "contentDetails":{"videoId":"dQw4w9WgXcQ"},
            "snippet":{"title":"A song","videoOwnerChannelTitle":"The artist",
                "channelTitle":"Playlist owner","thumbnails":{"medium":{
                    "url":"https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"}}}
        }],"nextPageToken":"PAGE_TWO"}""")
        assertEquals("dQw4w9WgXcQ", page.tracks.single().id)
        assertEquals("The artist", page.tracks.single().artist)
        assertEquals(0L, page.tracks.single().durationMs)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", page.tracks.single().thumbnailUrl)
        assertEquals("PAGE_TWO", page.nextPageToken)
    }

    @Test fun excludesUnavailableEntriesAndDuplicateTracks() {
        val page = AccountLibraryParser.parseTracks("""{"items":[
            {"contentDetails":{"videoId":"abcdefghijk"},"snippet":{"title":"Deleted video"}},
            {"contentDetails":{"videoId":"lmnopqrstuv"},"snippet":{"title":"Private video"}},
            {"contentDetails":{"videoId":"bad/secret"},"snippet":{"title":"Invalid"}},
            {"snippet":{"title":"Valid","resourceId":{"videoId":"dQw4w9WgXcQ"}}},
            {"snippet":{"title":"Duplicate","resourceId":{"videoId":"dQw4w9WgXcQ"}}}
        ]}""")
        assertEquals(1, page.tracks.size)
        assertEquals("Valid", page.tracks.single().title)
        assertEquals("", page.tracks.single().artist)
    }

    @Test fun excludesSignedOrUntrustedArtworkFromPersistedImports() {
        for (url in listOf(
            "https://rr1.googlevideo.com/playback?expire=9999999999",
            "http://i.ytimg.com/image.jpg", "https://evil.example/image.jpg",
            "https://i.ytimg.com/image.jpg?account_token=secret", "https://secret@i.ytimg.com/image.jpg"
        )) {
            val page = AccountLibraryParser.parseTracks("""{"items":[{
                "contentDetails":{"videoId":"dQw4w9WgXcQ"},"snippet":{"title":"Song",
                "thumbnails":{"medium":{"url":"$url"}}}
            }]}""")
            assertNull(page.tracks.single().thumbnailUrl)
        }
    }
}
