package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.appcompat.view.ContextThemeWrapper
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class GlassLibraryHeaderTest {
    @Test fun firstRowClearsTheHeaderWhileTheScrollableViewportStaysBehindIt() {
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(),
            com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar)
        val root = CoordinatorLayout(context)
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            setPadding(8, 12, 8, 100)
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 40
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val row = View(parent.context).apply { layoutParams = RecyclerView.LayoutParams(MATCH_PARENT, 64) }
                    return object : RecyclerView.ViewHolder(row) {}
                }
            }
        }
        val header = AppBarLayout(context)
        root.addView(list, CoordinatorLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
            behavior = GlassLibraryHeader(header)
        })
        root.addView(header, CoordinatorLayout.LayoutParams(MATCH_PARENT, 80))
        layout(root)
        assertEquals(0, list.top)
        assertEquals(600, list.bottom)
        assertEquals(80, list.paddingTop)
        assertEquals(100, list.paddingBottom)
        assertFalse(list.clipToPadding)
        assertEquals(80, list.getChildAt(0).top)

        header.offsetTopAndBottom(-20)
        assertEquals(80, list.paddingTop)
        header.layoutParams = header.layoutParams.apply { height = 96 }
        layout(root)
        assertEquals(96, list.paddingTop)
    }

    private fun layout(root: View) {
        root.measure(View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 300, 600)
    }
}
