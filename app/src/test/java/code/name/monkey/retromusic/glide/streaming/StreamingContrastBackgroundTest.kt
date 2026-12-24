package code.name.monkey.retromusic.glide.streaming

import org.junit.Assert.*
import org.junit.Test

class StreamingContrastBackgroundTest {
    @Test fun glassNightAndDayContrastUsesOpaqueCompositeWithoutChangingTheThemeSurface() {
        val cases = listOf(Triple(0xe81d2b34.toInt(), 0xff0f171d.toInt(), 0xff1b2931.toInt()),
            Triple(0xe8f8fafc.toInt(), 0xffedf1f3.toInt(), 0xfff7f9fb.toInt()))
        cases.forEach { (surface, base, expected) ->
            val composite = streamingContrastBackground(surface, base)
            assertEquals(255, composite ushr 24)
            assertEquals(expected, composite)
            assertEquals(232, surface ushr 24)
        }
    }

    @Test fun translucentDialogBaseAlsoCannotCauseThePaletteCallbackToThrow() {
        val surface = 0xad1d2b34.toInt()
        val background = 0xa31d2b34.toInt()
        val opaque = streamingContrastBackground(surface, background)
        assertEquals(255, opaque ushr 24)
        assertEquals(0xff1d2b34.toInt(), opaque)
        assertEquals(0xff123456.toInt(), streamingContrastBackground(0xff123456.toInt(), background))
    }
}
