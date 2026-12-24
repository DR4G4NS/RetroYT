package code.name.monkey.retromusic.fragments.streaming

import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Rect
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.GENERAL_THEME
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.databinding.SheetStreamingPlayerBinding
import code.name.monkey.retromusic.util.PreferenceUtil
import code.name.monkey.retromusic.util.theme.LiquidGlass
import com.google.android.material.button.MaterialButton
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.koin.core.context.stopKoin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class)
class StreamingPlayerLayoutTest {
    @After fun releaseApplicationGraph() { stopKoin() }

    @Test
    @Config(qualifiers = "w360dp-h700dp-port-mdpi")
    fun portraitKeepsTransportAndQueueVisibleWithLargeFonts() = verify(360, 700)

    @Test
    @Config(qualifiers = "w792dp-h360dp-land-mdpi")
    fun landscapeKeepsTransportAndQueueVisibleWithLargeFonts() = verify(792, 360)

    private fun verify(width: Int, height: Int) {
        val app = RuntimeEnvironment.getApplication()
        val preferences = ReflectionHelpers.getStaticField<SharedPreferences>(
            PreferenceUtil::class.java, "sharedPreferences")
        val original = preferences.getString(GENERAL_THEME, null)
        try {
            for (glass in listOf(false, true)) for (scale in listOf(1.3f, 2f)) {
                preferences.edit().putString(GENERAL_THEME, if (glass) "liquid_glass" else "light").commit()
                val configuration = Configuration(app.resources.configuration).apply { fontScale = scale }
                val context = ContextThemeWrapper(app.createConfigurationContext(configuration),
                    if (glass) R.style.Theme_RetroMusic_LiquidGlass else R.style.Theme_RetroMusic)
                verifyMiniTransport(context, width)
                val binding = SheetStreamingPlayerBinding.inflate(LayoutInflater.from(context))
                binding.title.text = "A long track title that needs room at an enlarged font size"
                binding.artist.text = "Artist with a long display name"
                binding.playbackStatus.visibility = View.VISIBLE
                binding.status.text = context.getString(R.string.jam_playback_buffering)
                listOf(R.string.retro_yt_player_artwork, R.string.retro_yt_player_lyrics, R.string.retro_yt_player_video)
                    .forEach { binding.pages.addTab(binding.pages.newTab().setText(it)) }
                LiquidGlass.applyContent(binding.root)
                binding.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                binding.root.layout(0, 0, width, height)
                val description = "$width x $height, font $scale, glass=$glass"
                val controls = listOf(binding.seek, binding.favorite, binding.previous, binding.playPause, binding.next, binding.queue)
                val before = controls.map { bounds(binding.root, it) }
                val playBounds = bounds(binding.root, binding.playPause)
                assertEquals("$description: Play must be centered", width / 2f,
                    playBounds.exactCenterX(), 0.5f)
                controls.forEachIndexed { index, control ->
                    assertTrue("$description: control outside footer", descendant(control, binding.downloadActions))
                    assertFalse("$description: transport must not scroll", descendant(control, binding.content))
                    val box = before[index]
                    assertTrue("$description: clipped ${control.resources.getResourceEntryName(control.id)}: $box",
                        box.left >= 0 && box.top >= 0 && box.right <= width && box.bottom <= height)
                    assertTrue("$description: touch target too small: $box", box.width() >= 48 && box.height() >= 48)
                }
                assertTrue("$description: content overlaps transport", binding.content.bottom <= binding.downloadActions.top)
                binding.content.scrollTo(0, 2_000)
                assertEquals("$description: transport moved with secondary actions", before,
                    controls.map { bounds(binding.root, it) })
            }
        } finally {
            preferences.edit().apply {
                if (original == null) remove(GENERAL_THEME) else putString(GENERAL_THEME, original)
            }.commit()
        }
    }

    private fun verifyMiniTransport(context: ContextThemeWrapper, width: Int) {
        val card = LayoutInflater.from(context).inflate(R.layout.include_streaming_mini_player, null) as ViewGroup
        LiquidGlass.applySurfaces(card)
        card.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        card.layout(0, 0, width, card.measuredHeight)
        val play = card.findViewById<MaterialButton>(R.id.streamingMiniPlay)
        val next = card.findViewById<MaterialButton>(R.id.streamingMiniNext)
        val playBox = bounds(card, play)
        val nextBox = bounds(card, next)
        assertTrue(playBox.width() >= 48 && playBox.height() >= 48)
        assertTrue(nextBox.width() >= 48 && nextBox.height() >= 48)
        assertFalse(Rect.intersects(playBox, nextBox))
        val enabled = intArrayOf(android.R.attr.state_enabled)
        val icon = requireNotNull(play.iconTint).getColorForState(enabled, 0)
        val surface = requireNotNull(play.backgroundTintList).getColorForState(enabled, 0)
        assertTrue("Compact transport icon must contrast against its own surface",
            ColorUtils.calculateContrast(icon, surface) >= 4.5)
    }

    private fun bounds(root: ViewGroup, child: View): Rect = Rect(0, 0, child.width, child.height).also {
        root.offsetDescendantRectToMyCoords(child, it)
    }

    private fun descendant(child: View, ancestor: View): Boolean {
        var current = child.parent
        while (current is View) {
            if (current === ancestor) return true
            current = current.parent
        }
        return false
    }

}
