package code.name.monkey.retromusic.views

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import code.name.monkey.retromusic.util.StreamingTypography
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowUiAutomation

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StreamingMarqueeTextViewTest {
    private lateinit var controller: ActivityController<Activity>
    private lateinit var parent: FrameLayout
    private lateinit var title: StreamingMarqueeTextView
    private val longTitle = "A long song title that needs to keep scrolling across the player viewport"

    @Before fun setUp() {
        controller = Robolectric.buildActivity(Activity::class.java)
        controller.get().setTheme(com.google.android.material.R.style.Theme_MaterialComponents_Light_NoActionBar)
        controller.setup().windowFocusChanged(true)
        val activity = controller.get()
        parent = FrameLayout(activity)
        title = StreamingMarqueeTextView(activity).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(16, 8, 16, 8)
        }
        StreamingTypography.configure(title, StreamingMarqueeTextView(activity))
        parent.addView(title, FrameLayout.LayoutParams(240, 80))
        activity.setContentView(parent)
    }

    @After fun tearDown() {
        controller.pause().stop().destroy()
    }

    @Test fun centeredOverflowingTitleDrawsInsideTheViewport() {
        setTitle(longTitle)
        assertEquals(longTitle, title.text.toString())
        assertTrue("Centered single-line TextView has a native scroll offset", title.scrollX > 0)
        assertVisibleGlyphs()
    }

    @Test fun startAndRightAlignedOverflowingTitlesStayVisible() {
        for (alignment in listOf(Gravity.START, Gravity.RIGHT)) {
            title.gravity = alignment or Gravity.CENTER_VERTICAL
            setTitle(longTitle)
            assertVisibleGlyphs()
        }
    }

    @Test fun shortTitleRetainsNativeCentering() {
        setTitle("Song")
        val bounds = assertVisibleGlyphs()
        assertEquals(parent.width / 2f, bounds.exactCenterX(), 2f)
    }

    @Test fun replacementAndResizingKeepLongAndShortMetadataVisible() {
        for ((text, width) in listOf(longTitle to 240, "Song" to 240,
            "Canción en español · 東京 🎵 · $longTitle" to 600, longTitle to 320)) {
            setTitle(text, width)
            assertEquals(text, title.text.toString())
            assertVisibleGlyphs()
        }
    }

    @Test fun lossOfFocusUsesVisibleNativeTextAndFocusRestartsTheStrip() {
        setTitle(longTitle)
        assertVisibleGlyphs()
        controller.windowFocusChanged(false)
        assertFalse(title.hasWindowFocus())
        assertVisibleGlyphs()
        controller.windowFocusChanged(true)
        assertTrue(title.hasWindowFocus())
        assertVisibleGlyphs()
    }

    @Test fun disabledAnimationsKeepNativeEllipsisVisible() {
        ShadowUiAutomation.setAnimationScaleCompat(0f)
        assertFalse(ValueAnimator.areAnimatorsEnabled())
        setTitle(longTitle)
        assertTrue(title.layout.getEllipsisCount(0) > 0)
        assertVisibleGlyphs()
    }

    @Test fun rightToLeftTitleKeepsNativeShapingAndMetadata() {
        val text = "أغنية عربية بعنوان طويل للغاية لا يمكن عرضه بالكامل في المساحة المتاحة"
        title.layoutDirection = View.LAYOUT_DIRECTION_RTL
        setTitle(text)
        assertEquals(text, title.text.toString())
        assertEquals(Layout.DIR_RIGHT_TO_LEFT, title.layout.getParagraphDirection(0))
        assertVisibleGlyphs()
    }

    private fun setTitle(text: String, width: Int = 240) {
        StreamingTypography.setText(title, text, animate = false)
        title.layoutParams.width = width
        parent.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, width, 80)
        parent.viewTreeObserver.dispatchOnPreDraw()
    }

    private fun assertVisibleGlyphs(): Rect {
        // Draw through the parent so Android applies the child's real scroll transform
        // and clipping. Calling title.draw() alone would miss the original regression.
        val bitmap = Bitmap.createBitmap(parent.width, parent.height, Bitmap.Config.ARGB_8888)
        parent.draw(Canvas(bitmap))
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val bounds = Rect()
        pixels.forEachIndexed { index, pixel ->
            if (Color.alpha(pixel) > 0) {
                val x = index % bitmap.width
                val y = index / bitmap.width
                bounds.union(x, y, x + 1, y + 1)
            }
        }
        bitmap.recycle()
        assertTrue("The title must paint visible glyphs, scrollX=${title.scrollX}",
            pixels.count { Color.alpha(it) > 0 } > 100)
        assertTrue("Glyphs must stay inside horizontal padding", bounds.left >= title.paddingLeft &&
            bounds.right <= parent.width - title.paddingRight)
        return bounds
    }
}
