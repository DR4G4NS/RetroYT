package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Rect
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ScrollView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassBackdropTest {
    @Test fun recordingDoesNotAdvanceOrApplyScrollEdgeEffectsToTheSharedBackdrop() {
        val context = RuntimeEnvironment.getApplication()
        val root = FrameLayout(context)
        val scroll = StatefulScrollView(context)
        val content = PaintedView(context).apply {
            minimumWidth = 300
            minimumHeight = 1000
        }
        scroll.addView(content, FrameLayout.LayoutParams(300, 1000))
        root.addView(scroll, FrameLayout.LayoutParams(300, 600))
        layout(root)
        assertEquals(1000, content.height)
        val scene = GlassBackdrop(root)

        // Holding an overscroll gesture can produce many frames. ScrollView.draw invokes
        // EdgeEffect.draw, which mutates RecordingCanvas.mNode; the shared backdrop must
        // never run that second stateful draw, but must still record the visible content.
        repeat(60) { scene.recordContent() }

        assertEquals(0, scroll.drawCount)
        assertEquals(60, content.drawCount)
        assertNotNull(scene.contentNode())
        assertFalse(scene.recording)
    }

    @Test fun captureCullsContentOutsideTheScrollingViewport() {
        val context = RuntimeEnvironment.getApplication()
        val root = FrameLayout(context)
        val content = FrameLayout(context)
        val first = PaintedView(context)
        val below = PaintedView(context)
        content.addView(first, FrameLayout.LayoutParams(300, 100))
        content.addView(below, FrameLayout.LayoutParams(300, 100).apply { topMargin = 800 })
        root.addView(content, FrameLayout.LayoutParams(300, 1000))
        layout(root)
        val scene = GlassBackdrop(root)

        scene.recordContent()
        assertEquals(1, first.drawCount)
        assertEquals(0, below.drawCount)

        root.scrollTo(0, 700)
        scene.recordContent()
        assertEquals(1, first.drawCount)
        assertEquals(1, below.drawCount)
    }

    @Test fun capturePreservesRoundedContainerOutlineClipping() {
        val context = RuntimeEnvironment.getApplication()
        val root = FrameLayout(context).apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(10, 20, 290, 580, 24f)
                }
            }
        }
        var recordedClip: Rect? = null
        root.addView(object : View(context) {
            override fun onDraw(canvas: Canvas) {
                recordedClip = canvas.clipBounds
            }
        }, FrameLayout.LayoutParams(300, 600))
        layout(root)

        GlassBackdrop(root).recordContent()

        assertEquals(Rect(10, 20, 290, 580), recordedClip)
    }

    @Test fun captureCombinesBounceAndRegularViewTransformsInRenderOrder() {
        val context = RuntimeEnvironment.getApplication()
        val root = FrameLayout(context)
        val container = FrameLayout(context).apply {
            animationMatrix = Matrix().apply { setTranslate(7f, 11f) }
            translationX = 3f
        }
        val recorded = Matrix()
        container.addView(object : View(context) {
            @Suppress("DEPRECATION")
            override fun onDraw(canvas: Canvas) {
                canvas.getMatrix(recorded)
            }
        }, FrameLayout.LayoutParams(50, 50))
        root.addView(container, FrameLayout.LayoutParams(150, 150).apply {
            leftMargin = 40
            topMargin = 60
        })
        layout(root)

        GlassBackdrop(root).recordContent()

        val origin = floatArrayOf(0f, 0f)
        recorded.mapPoints(origin)
        assertEquals(50f, origin[0], .01f)
        assertEquals(71f, origin[1], .01f)
    }

    private fun layout(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 300, 600)
    }

    private class StatefulScrollView(context: Context) : ScrollView(context) {
        var drawCount = 0
        override fun draw(canvas: Canvas) {
            drawCount++
            super.draw(canvas)
        }
    }

    private class PaintedView(context: Context) : View(context) {
        var drawCount = 0
        override fun onDraw(canvas: Canvas) {
            drawCount++
            canvas.drawColor(android.graphics.Color.BLUE)
        }
    }
}
