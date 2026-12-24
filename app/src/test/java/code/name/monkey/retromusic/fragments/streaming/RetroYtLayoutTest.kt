package code.name.monkey.retromusic.fragments.streaming

import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.DialogWrappedBinding
import code.name.monkey.retromusic.databinding.FragmentStreamingBinding
import code.name.monkey.retromusic.databinding.IncludeWrappedBinding
import code.name.monkey.retromusic.databinding.ItemStreamingPlaylistBinding
import code.name.monkey.retromusic.databinding.ItemStreamingTrackBinding
import code.name.monkey.retromusic.databinding.SheetJamBinding
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class, qualifiers = "es-w360dp-h700dp-port-mdpi")
class RetroYtLayoutTest {
    @After fun close() { stopKoin() }

    private fun View.layoutAt(width: Int, height: Int = 0) {
        measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, if (height == 0) View.MeasureSpec.UNSPECIFIED else View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
    }

    @Test fun libraryRowsKeepMetadataCenteredAndInsideGuttersWithLargeText() {
        val app = RuntimeEnvironment.getApplication()
        for (font in listOf(1f, 1.3f, 2f)) {
            val config = Configuration(app.resources.configuration).apply { fontScale = font }
            val inflater = LayoutInflater.from(ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_RetroMusic))
            val list = ItemStreamingPlaylistBinding.inflate(inflater)
            list.title.text = "Lista de reproducción para un viaje largo"
            list.count.text = "100 canciones"
            list.root.layoutAt(360)
            assertEquals(list.root.height, list.title.top + list.count.bottom, 3)
            assertTrue(list.title.right <= list.chevron.left && list.artwork.left >= 16)
            val track = ItemStreamingTrackBinding.inflate(inflater)
            track.title.text = "Una canción con un título muy muy largo"
            track.subtitle.text = "Una banda"
            track.root.layoutAt(360)
            assertEquals(track.root.height, track.artwork.top + track.artwork.bottom, 3)
            assertEquals(track.root.height, track.title.top + track.subtitle.bottom, 3)
            assertTrue(track.addToQueue.width >= 48 && track.addToQueue.left - track.title.right >= 8)
            val jam = SheetJamBinding.inflate(inflater)
            jam.root.layoutAt(360, 700)
            assertTrue(jam.host.height >= 48 && jam.useInvitation.height >= 48)
        }
    }

    @Test fun standardSpanishLibraryShowsAccountAndHeadersHaveBreathingRoom() {
        val app = RuntimeEnvironment.getApplication()
        val inflater = LayoutInflater.from(ContextThemeWrapper(app, R.style.Theme_RetroMusic))
        val b = FragmentStreamingBinding.inflate(inflater)
        b.libraryFilters.visibility = View.VISIBLE
        b.resultsHeader.visibility = View.VISIBLE
        b.root.layoutAt(360, 700)
        assertTrue("account end ${b.accountCollection.right}, viewport ${b.libraryFilters.width}",
            b.accountCollection.right <= b.libraryFilters.width)
        assertTrue(b.resultsHeader.paddingStart >= 16)
        assertTrue(b.resultsHeader.paddingEnd >= 8)
    }

    @Test fun storyKeepsExitAndNavigationVisibleWithLargeText() {
        val app = RuntimeEnvironment.getApplication()
        for (scale in listOf(1f, 1.3f, 2f)) {
            val config = Configuration(app.resources.configuration).apply { fontScale = scale }
            val themed = ContextThemeWrapper(app.createConfigurationContext(config), R.style.WrappedStory)
            val b = DialogWrappedBinding.inflate(LayoutInflater.from(themed))
            b.wrappedBadge.text = "RetroYT Wrapped · 7 de 8"
            b.share.visibility = View.VISIBLE
            for ((width, height) in listOf(360 to 700, 700 to 360)) {
                b.root.layoutAt(width, height)
                assertTrue(b.close.width >= 48 && b.close.height >= 48)
                assertTrue("navigation clipped at $width, scale $scale", b.next.width >= 48 &&
                    b.next.right <= b.navigation.width && b.navigation.bottom <= height)
                assertTrue(b.story.height > 0 && b.story.bottom <= b.navigation.top)
            }
        }
    }

    @Test fun playButtonAndSleeveShareTheSameCenterOnBothBanners() {
        val app = RuntimeEnvironment.getApplication()
        for (scale in listOf(1f, 2f)) {
            val config = Configuration(app.resources.configuration).apply { fontScale = scale }
            val themed = ContextThemeWrapper(app.createConfigurationContext(config), R.style.WrappedStory)
            for (title in listOf(R.string.wrapped_yt, R.string.wrapped_local)) {
                val b = IncludeWrappedBinding.inflate(LayoutInflater.from(themed))
                b.root.visibility = View.VISIBLE
                b.season.text = themed.getString(R.string.wrapped_in_year, themed.getString(title), 2026)
                b.sleeve.centerOn(b.wrappedPlay)
                for (width in listOf(280, 320, 640)) {
                    b.root.layoutAt(width)
                    val play = b.wrappedPlay
                    assertEquals(b.root.height, play.top + play.bottom, 1)
                    assertEquals((play.left + play.right) * .5f, b.sleeve.buttonCenterX!!, .5f)
                    assertEquals((play.top + play.bottom) * .5f, b.sleeve.buttonCenterY!!, .5f)
                    assertTrue(b.season.right < play.left && play.height >= 48)
                }
            }
        }
    }

    private fun assertEquals(expected: Int, actual: Int, tolerance: Int) =
        assertEquals(expected.toDouble(), actual.toDouble(), tolerance.toDouble())
}
