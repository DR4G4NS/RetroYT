package code.name.monkey.retromusic.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistSeparatorTest {
    @Test fun slashesInsideArtistNamesArePreserved() {
        assertEquals(listOf("AC/DC", "K/DA"), ArtistSeparator.split("AC/DC / K/DA"))
        assertEquals(listOf("AC/DC"), ArtistSeparator.split("AC/DC"))
    }

    @Test fun collaborationSeparatorsStillSplitTrimAndDeduplicate() {
        assertEquals(listOf("K/DA", "Artist", "Guest"),
            ArtistSeparator.split(" K/DA feat. Artist; Guest, Artist "))
        assertEquals(emptyList<String>(), ArtistSeparator.split(null))
    }
}
