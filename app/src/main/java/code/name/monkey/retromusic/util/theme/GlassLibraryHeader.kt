package code.name.monkey.retromusic.util.theme

import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.RecyclerView

/** Reserve room for the first row without ending the viewport at the glass toolbar. */
internal class GlassLibraryHeader(private val header: View) : CoordinatorLayout.Behavior<RecyclerView>() {
    private var originalTop: Int? = null

    // Coordinator measures the header first but lays out the list at its own origin.
    // The app bar's own behavior can still respond to nested scrolling.
    override fun layoutDependsOn(parent: CoordinatorLayout, child: RecyclerView, dependency: View) =
        dependency === header

    override fun onMeasureChild(parent: CoordinatorLayout, list: RecyclerView, parentWidthMeasureSpec: Int,
        widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int): Boolean {
        val initial = originalTop ?: list.paddingTop.also { originalTop = it }
        val top = maxOf(initial, header.measuredHeight)
        list.clipToPadding = false
        if (list.paddingTop != top) list.updatePadding(top = top)
        return false
    }
}
