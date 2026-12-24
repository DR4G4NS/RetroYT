package code.name.monkey.retromusic.util.theme

import android.app.Activity
import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import code.name.monkey.retromusic.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GlassSheetLayoutTest {
    @Test fun lateFullHeightLayoutIsObservedUntilDetachAndCanRegisterAgain() {
        val controller = Robolectric.buildActivity(Activity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val decor = FrameLayout(activity)
            val sheet = FrameLayout(activity).apply { minimumHeight = 100 }
            decor.addView(sheet, FrameLayout.LayoutParams(300, ViewGroup.LayoutParams.WRAP_CONTENT))
            activity.setContentView(decor)
            layout(decor)
            val restoredHeights = ArrayList<Int>()
            val restore: (View) -> Unit = { restoredHeights.add(it.layoutParams.height) }

            // configureDialog may run here: doOnLayout would execute immediately and be gone
            // before the subsequent onShow callback requests a full-height sheet.
            LiquidGlass.restoreSheetAfterLayout(sheet, decor, restore)
            LiquidGlass.restoreSheetAfterLayout(sheet, decor, restore)
            assertNotNull(decor.getTag(R.id.liquid_glass_sheet_layout_listener))
            sheet.layoutParams = sheet.layoutParams.apply { height = ViewGroup.LayoutParams.MATCH_PARENT }
            layout(decor)
            assertEquals(listOf(ViewGroup.LayoutParams.MATCH_PARENT), restoredHeights)

            activity.setContentView(FrameLayout(activity))
            assertNull(decor.getTag(R.id.liquid_glass_sheet_layout_listener))
            activity.setContentView(decor)
            sheet.requestLayout()
            layout(decor)
            assertEquals("The detached listener must have been removed", 1, restoredHeights.size)

            LiquidGlass.restoreSheetAfterLayout(sheet, decor, restore)
            sheet.layoutParams = sheet.layoutParams.apply { height = ViewGroup.LayoutParams.WRAP_CONTENT }
            layout(decor)
            assertEquals(listOf(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT), restoredHeights)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private fun layout(view: View) {
        view.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        view.layout(0, 0, 300, 600)
    }
}
