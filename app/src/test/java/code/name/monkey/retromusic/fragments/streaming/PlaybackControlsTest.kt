package code.name.monkey.retromusic.fragments.streaming

import android.content.res.Configuration
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.core.view.isVisible
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.SheetStreamingPlayerBinding
import code.name.monkey.retromusic.glide.streaming.StreamingPlayerColors
import code.name.monkey.retromusic.glide.streaming.streamingContrastBackground
import code.name.monkey.retromusic.streaming.StreamingTrack
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadChoice
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadRecord
import code.name.monkey.retromusic.streaming.downloads.StreamingDownloadsSheet.Row
import code.name.monkey.retromusic.streaming.downloads.StreamingLocalVideo
import code.name.monkey.retromusic.util.theme.LiquidGlass
import java.lang.reflect.Proxy
import java.util.UUID
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class)
class PlaybackControlsTest {
    @After fun releaseGraph() { stopKoin() }

    @Test fun quickPickArtworkKeepsTheSecondContrastCandidateOpaque() {
        val surface = streamingContrastBackground(0xe81d2b34.toInt(), 0xff0f171d.toInt())
        val text = 0xfff4f8fa.toInt()
        // The first blend falls below 7:1. The next one used to truncate alpha to 254.
        val colors = StreamingPlayerColors.resolve(surface, text, Color.WHITE, 0xff479ea6.toInt())
        assertEquals(0xff2c575f.toInt(), colors.top)
        assertTrue(ColorUtils.calculateContrast(text, colors.top) >= 7.0)
        assertTrue(ColorUtils.calculateContrast(colors.accent, colors.bottom) >= 4.5)
        assertTrue(ColorUtils.calculateContrast(colors.onAccent, colors.accent) >= 4.5)
    }

    @Test fun playerContrastIsSafeAcrossThemeAndCoverChanges() {
        for ((surface, text) in listOf(Color.WHITE to Color.BLACK, Color.BLACK to Color.WHITE)) {
            val theme = ColorUtils.setAlphaComponent(Color.CYAN, 190)
            for (cover in listOf(null, 0xfe2c575f.toInt(), Color.TRANSPARENT, Color.WHITE, Color.BLACK, Color.YELLOW)) {
                val colors = StreamingPlayerColors.resolve(surface, text, theme, cover)
                assertEquals(255, Color.alpha(colors.top))
                assertEquals(255, Color.alpha(colors.bottom))
                assertEquals(255, Color.alpha(colors.accent))
                assertTrue(ColorUtils.calculateContrast(colors.onAccent, colors.accent) >= 4.5)
            }
        }
    }

    @Test fun turningOffAdaptiveColourRestoresTheThemeAndClearsCoverInfluence() {
        val theme = Color.rgb(49, 94, 170)
        for ((surface, text) in listOf(Color.WHITE to Color.BLACK, Color.BLACK to Color.WHITE)) {
            val hot = StreamingPlayerColors.resolve(surface, text, theme, Color.RED)
            val cool = StreamingPlayerColors.resolve(surface, text, theme, Color.BLUE)
            assertNotEquals(hot.top, cool.top)
            assertNotEquals(hot.accent, cool.accent)
            for (palette in listOf(hot, cool)) {
                assertTrue(ColorUtils.calculateContrast(palette.accent, palette.bottom) >= 4.5)
                assertTrue(ColorUtils.calculateContrast(palette.onAccent, palette.accent) >= 4.5)
            }
            assertEquals(StreamingPlayerColors(surface, surface, theme),
                StreamingPlayerColors.resolve(surface, text, theme, null))
        }
    }

    @Test fun previewTransparencyTracksBothLiveMaterialsWithoutChangingTint() {
        val context = RuntimeEnvironment.getApplication()
        for (material in listOf(R.color.glass_control, R.color.glass_pane)) {
            val samples = (0..100).map { LiquidGlass.materialColor(context, material, Color.CYAN, it) }
            assertEquals(1, samples.map { it and 0xffffff }.distinct().size)
            val values = samples.map { Color.alpha(it) }
            assertTrue(values.zipWithNext().all { (a, b) -> a >= b })
            assertTrue(values[0] > values[50] && values[50] > values[100])
            assertEquals((Color.alpha(context.getColor(material)) * .18f).toInt(), values.last())
        }
    }

    @Test fun downloadSearchAndTypeOrStatusMustMatchTogether() {
        val record = StreamingDownloadRecord(UUID.randomUUID(),
            StreamingTrack("abcdefghi01", "Title", "Artist", 12000L, null),
            StreamingDownloadChoice("1", "2", "audio/mp4", "m4a"), 0, false)
        val audio = Row("audio", "Title", "Artist", "", null, 22, true, record)
        assertTrue(audio.matches(R.id.musicFiles, "TiT"))
        assertTrue(audio.matches(R.id.inProgress, "artist"))
        assertFalse(audio.matches(R.id.problems, ""))
        assertFalse(audio.matches(R.id.videoFiles, "Title"))
        assertTrue(audio.copy(active = false).matches(R.id.problems, "title"))
        assertFalse(audio.copy(active = false, record = record.copy(uri = "content://music/1"))
            .matches(R.id.problems, ""))
        val video = audio.copy(active = false, record = null, video = StreamingLocalVideo("content://video/1", "Title", 15))
        assertTrue(video.matches(R.id.videoFiles, "Title"))
        assertFalse(video.matches(R.id.videoFiles, "Other"))
        assertFalse(video.matches(R.id.musicFiles, ""))
    }

    @Test @Config(qualifiers = "es-w360dp-h700dp-port-mdpi")
    fun portraitMovieKeepsControlsVisibleAndCentred() = verifyMovie(360, 700)

    @Test @Config(qualifiers = "es-w792dp-h360dp-land-mdpi")
    fun wideMovieKeepsControlsBesideThePicture() = verifyMovie(792, 360)

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun verifyMovie(width: Int, height: Int) {
        val app = RuntimeEnvironment.getApplication()
        val item = MediaItem.Builder().setMediaId("content://video/1")
            .setMediaMetadata(MediaMetadata.Builder().setTitle("Long title ".repeat(10))
                .setArtist("Artist").setMediaType(MediaMetadata.MEDIA_TYPE_VIDEO).build()).build()
        var position = 6_000L
        val player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> item
                "getVideoSize" -> VideoSize(1920, 1080)
                "isPlaying", "isCurrentMediaItemSeekable" -> true
                "getPlaybackState" -> Player.STATE_READY
                "getPlayerError" -> null
                "getCurrentPosition" -> position
                "getDuration" -> 14_000L
                "seekTo" -> { position = args[0] as Long; null }
                else -> error(method.name)
            }
        } as Player
        for (scale in listOf(1f, 2f)) {
            val config = Configuration(app.resources.configuration).apply { fontScale = scale }
            val theme = if (scale == 1f) R.style.Theme_RetroMusic else R.style.Theme_RetroMusic_LiquidGlass
            val context = ContextThemeWrapper(app.createConfigurationContext(config), theme)
            val sheet = SheetStreamingPlayerBinding.inflate(LayoutInflater.from(context))
            val b = sheet.localVideo
            val windowContent = FrameLayout(context)
            lateinit var controls: LocalVideoControls
            controls = LocalVideoControls(sheet, { player }, { controls.setFullscreen(it, windowContent) }, {}, {})
            controls.attach(true)
            controls.setBottomInset(24)
            controls.render(player, active = true, failed = false)
            b.videoElapsed.text = "1:23:45"
            b.videoDuration.text = "1:24:10"
            fun measure() {
                b.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                b.root.layout(0, 0, width, height)
                assertTrue(b.panel.isVisible)
                assertTrue("panel ${b.panel.top}..${b.panel.bottom}", b.panel.top >= 0 && b.panel.bottom <= height - 24)
                assertTrue(b.videoSeek.width >= 48)
                assertTrue(b.videoPlay.width >= 48 && b.backTen.width >= 48 && b.expand.width >= 48)
                assertEquals(b.panel.width / 2f, b.videoPlay.x + b.videoPlay.width / 2f + b.surface.paddingLeft, 1f)
            }
            measure()
            assertTrue(b.viewport.width > 0 && b.viewport.height > 0)
            assertTrue(if (width > height) b.viewport.right <= b.panel.left else b.viewport.bottom <= b.panel.top)
            assertSame(b.viewport, sheet.video.parent)
            assertFalse(sheet.video.useController)
            b.backTen.performClick()
            assertEquals(0L, position)
            b.aheadTen.performClick()
            b.aheadTen.performClick()
            assertEquals(14_000L, position)
            position = 6_000
            b.fit.performClick()
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, sheet.video.resizeMode)
            b.expand.performClick()
            measure()
            assertSame(windowContent, b.root.parent)
            assertEquals(width, b.viewport.width)
            assertEquals(height, b.viewport.height)
            assertFalse(b.videoToolbar.isVisible)
            b.tapVideo.performClick()
            assertFalse(b.panel.isVisible)
            b.tapVideo.performClick()
            b.expand.performClick()
            measure()
            assertSame(sheet.root, b.root.parent)
            assertTrue(b.videoToolbar.isVisible)
            controls.attach(false)
            assertSame(sheet.artworkPanel, sheet.video.parent)
            assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, sheet.video.resizeMode)
            assertFalse(b.root.keepScreenOn)
        }
    }
}
