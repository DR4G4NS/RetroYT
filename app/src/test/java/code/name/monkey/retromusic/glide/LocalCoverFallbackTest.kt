package code.name.monkey.retromusic.glide

import code.name.monkey.retromusic.glide.audiocover.firstAvailableCover
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class LocalCoverFallbackTest {
    @Test fun inaccessibleLegacyPathDoesNotHideAnExistingMediaStoreCover() {
        val mediaStore = byteArrayOf(1, 2, 3)
        val cover = firstAvailableCover({ throw SecurityException("Scoped storage") }, { null },
            { throw IllegalArgumentException("Unsupported tag") }, { mediaStore.inputStream() })
        assertArrayEquals(mediaStore, cover!!.readBytes())
    }

    @Test fun unreadablePrivateSidecarCanStillUseTheEmbeddedOrFolderCover() {
        val cover = firstAvailableCover({ null }, { throw IOException("Missing sidecar") },
            { byteArrayOf(4, 5).inputStream() }, { fail("Should not query MediaStore"); null })
        assertArrayEquals(byteArrayOf(4, 5), cover!!.readBytes())
    }

    @Test fun embeddedPerSongArtWinsWithoutOpeningUnrelatedAlbumFiles() {
        val cover = firstAvailableCover({ byteArrayOf(8).inputStream() },
            { fail("Embedded art already resolved"); null })
        assertArrayEquals(byteArrayOf(8), cover!!.readBytes())
        assertNull(firstAvailableCover({ null }, { throw IOException("Missing") }))
    }
}
