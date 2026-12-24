package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "mdpi")
class GlassContentInsetsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun repeatedPanelChangesKeepTheFullViewportAndDoNotAccumulatePadding() {
        val host = FrameLayout(context)
        val scroll = NestedScrollView(context).apply { setPadding(5, 7, 9, 12) }
        scroll.addView(View(context), FrameLayout.LayoutParams(300, 1000))
        host.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT))
        layout(host)
        val insets = GlassContentInsets(host)

        repeat(20) { insets.update(300) }
        layout(host)
        assertEquals(316, scroll.paddingBottom)
        assertFalse(scroll.clipToPadding)
        assertEquals(300, scroll.width)
        assertEquals(600, scroll.height)
        assertEquals(600, host.height)
        assertEquals(5, scroll.paddingLeft)
        assertEquals(7, scroll.paddingTop)
        assertEquals(9, scroll.paddingRight)

        insets.update(100)
        assertEquals(116, scroll.paddingBottom)
        insets.update(0)
        assertEquals(16, scroll.paddingBottom)
    }

    @Test fun anExistingLargerBottomPaddingSurvivesClosingThePlayer() {
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            setPadding(4, 6, 8, 40)
        }
        val insets = GlassContentInsets(list)

        insets.update(300)
        assertEquals(316, list.paddingBottom)
        insets.update(0)
        assertEquals(40, list.paddingBottom)
        assertFalse(list.clipToPadding)
        assertEquals(4, list.paddingLeft)
        assertEquals(6, list.paddingTop)
        assertEquals(8, list.paddingRight)
    }

    @Test fun homeOnlyInsetsItsOuterScrollWithoutAddingAnotherGapToNestedShelves() {
        val host = FrameLayout(context)
        val scroll = ScrollView(context)
        val inner = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            setPadding(1, 2, 3, 24)
        }
        scroll.addView(inner, FrameLayout.LayoutParams(300, 1000))
        host.addView(scroll, FrameLayout.LayoutParams(300, 600))

        GlassContentInsets(host).update(300)

        assertEquals(316, scroll.paddingBottom)
        assertFalse(scroll.clipToPadding)
        assertEquals(24, inner.paddingBottom)
        assertTrue(inner.clipToPadding)
    }

    @Test fun horizontalShelvesKeepTheirOwnPaddingAndClipping() {
        val host = FrameLayout(context)
        val horizontal = HorizontalScrollView(context).apply { setPadding(1, 2, 3, 24) }
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            setPadding(1, 2, 3, 32)
        }
        host.addView(horizontal)
        host.addView(list)

        GlassContentInsets(host).update(300)

        assertEquals(24, horizontal.paddingBottom)
        assertEquals(32, list.paddingBottom)
        assertTrue(horizontal.clipToPadding)
        assertTrue(list.clipToPadding)
    }

    private fun layout(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 300, 600)
    }
}
