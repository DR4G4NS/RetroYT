package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.HardwareRenderer
import android.graphics.RenderNode
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.FrameLayout
import code.name.monkey.retromusic.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassAmbientContinuityTest {
    @Test fun downsampledArtworkReachesAllFourEdgesInPortraitAndLandscape() {
        val context = RuntimeEnvironment.getApplication()
        val cover = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val image = checkNotNull(GlassArtworkSnapshot.copy(BitmapDrawable(context.resources, cover)))
        val ambient = GlassAmbientDrawable(View(context), colors = intArrayOf(Color.BLACK, Color.BLACK))
        ambient.setArtworkSnapshot(image)
        for ((width, height) in listOf(720 to 1584, 1584 to 720)) {
            val node = RenderNode("ambient bounds")
            node.setPosition(0, 0, width, height)
            ambient.setBounds(0, 0, width, height)
            ambient.draw(node.beginRecording())
            node.endRecording()
            val copy = snapshot(node)
            val center = Color.red(copy.getPixel(width / 2, height / 2))
            assertTrue(center > 40)
            for (x in listOf(0, width / 2, width - 1)) for (y in listOf(0, height / 2, height - 1)) {
                val edge = Color.red(copy.getPixel(x, y))
                assertTrue("ambient at ($x, $y) is $edge, expected $center", abs(edge - center) <= 3)
            }
            copy.recycle()
        }
    }

    @Test fun compatibilityBackgroundStaysSoftAfterTheLoaderReleasesItsCover() {
        val context = RuntimeEnvironment.getApplication()
        val original = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).apply {
            setPixels(IntArray(128 * 128) { index ->
                if ((index / 128 + index % 128) % 2 == 0) Color.BLACK else Color.WHITE
            }, 0, 128, 0, 0, 128, 128)
        }
        val snapshot = checkNotNull(GlassArtworkSnapshot.copy(BitmapDrawable(context.resources, original)))
        original.recycle()
        val ambient = GlassAmbientDrawable(View(context), colors = intArrayOf(Color.BLACK, Color.BLACK)).apply {
            setArtworkSnapshot(snapshot)
            setBounds(0, 0, 512, 512)
        }
        val output = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        ambient.draw(Canvas(output))

        assertTrue("The material must own its pixels after Glide clears the target", !snapshot.bitmap.isRecycled)
        val samples = (200..300 step 5).flatMap { y -> (200..300 step 5).map { x -> Color.red(output.getPixel(x, y)) } }
        assertTrue("The fallback must keep a softly visible cover", samples.all { it in 20..50 })
        assertTrue("Raw enlarged cover pixels must not reappear in a software draw", samples.max() - samples.min() <= 3)
    }

    @Test fun newWindowsMirrorPlaybackArtworkWithoutPaintingItTwiceInATranslucentPlayer() {
        val context = RuntimeEnvironment.getApplication()
        fun ambient(translucent: Boolean = false) = GlassAmbientDrawable(View(context), translucent,
            intArrayOf(Color.BLACK, Color.BLACK))
        val activity = ambient()
        val cover = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val snapshot = checkNotNull(GlassArtworkSnapshot.copy(BitmapDrawable(context.resources, cover)))
        activity.setArtworkSnapshot(snapshot)
        val sheet = ambient(translucent = true)
        activity.mirrorArtworkTo(sheet)
        assertSame(snapshot, sheet.artworkSnapshot)

        val wash = Color.argb(64, 20, 30, 40)
        sheet.useAsWindowSurface(wash)
        sheet.inheritArtworkFromWindow()
        sheet.setBounds(0, 0, 20, 20)
        val output = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        sheet.draw(Canvas(output))
        val center = output.getPixel(10, 10)
        assertEquals("The activity remains the single album-colour layer", 64, Color.alpha(center))
        assertTrue(abs(Color.red(center) - Color.red(wash)) <= 2)

        activity.setArtworkSnapshot(null)
        assertNull("Clearing the playback queue must update every visible window", sheet.artworkSnapshot)
    }

    @Test fun predictiveBackTransformsContentWhileTheAmbientStaysInTheStationaryWindow() {
        val context = RuntimeEnvironment.getApplication()
        val host = FrameLayout(context)
        val sheet = FrameLayout(context)
        val content = FrameLayout(context)
        val ambient = GlassAmbientDrawable(content, colors = intArrayOf(Color.RED, Color.BLUE))
        content.background = ambient
        sheet.addView(content, FrameLayout.LayoutParams(300, 600))
        host.addView(sheet, FrameLayout.LayoutParams(300, 600))
        layout(host)

        LiquidGlass.moveSheetAmbient(sheet, host, ambient)
        assertSame(ambient, host.background)
        assertSame(ambient, sheet.getTag(R.id.liquid_glass_sheet_ambient))
        assertNull(content.background)
        assertNull("The moving sheet must not paint a shrinking square", sheet.background)
        // A repeated late-layout callback must leave the same backdrop in the same host.
        LiquidGlass.moveSheetAmbient(sheet, host, ambient)
        assertSame(ambient, host.background)

        val stationary = snapshot(checkNotNull(GlassBackdrop(host).ambientNode()))
        sheet.pivotX = 0f
        sheet.pivotY = 0f
        sheet.scaleX = .8f
        sheet.scaleY = .8f
        sheet.translationX = 30f
        val scene = GlassBackdrop(sheet)
        val sampled = snapshot(checkNotNull(scene.ambientNode()))
        scene.recordContent()
        val captured = snapshot(checkNotNull(scene.contentNode()))
        // Local (150,300) now lies at window (150,240). Both kinds of lens must sample
        // that same stationary pixel, including the predictive-back ancestor scale.
        val expected = stationary.getPixel(150, 240)
        for (actual in listOf(sampled.getPixel(150, 300), captured.getPixel(150, 300))) {
            assertTrue(abs(Color.red(expected) - Color.red(actual)) <= 2)
            assertTrue(abs(Color.blue(expected) - Color.blue(actual)) <= 2)
        }
    }

    private fun layout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 300, 600)
    }

    private fun snapshot(node: RenderNode): Bitmap {
        val hardware = HardwareRenderer::class.java.getDeclaredMethod("createHardwareBitmap",
            RenderNode::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            .apply { isAccessible = true }.invoke(null, node, node.width, node.height) as Bitmap
        return try { checkNotNull(hardware.copy(Bitmap.Config.ARGB_8888, false)) }
        finally { hardware.recycle() }
    }
}
