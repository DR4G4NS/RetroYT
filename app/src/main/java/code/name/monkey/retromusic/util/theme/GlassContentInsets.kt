package code.name.monkey.retromusic.util.theme

import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.views.insets.InsetsRecyclerView
import java.util.WeakHashMap
import java.lang.ref.WeakReference

/** Keep content behind the floating controls; only the scrollable end needs safe spacing. */
internal class GlassContentInsets(private val host: View) {
    private val originalBottom = WeakHashMap<View, Int>()
    private val gap = (16 * host.resources.displayMetrics.density).toInt()
    private var bottom = 0
    private var footer: WeakReference<View>? = null
    private val footerLayoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update(bottom) }

    fun update(bottom: Int) {
        this.bottom = bottom.coerceAtLeast(0)
        val pageFooter = host.findViewById<View>(R.id.pageFooter)
        val previousFooter = footer?.get()
        if (previousFooter !== pageFooter) {
            previousFooter?.removeOnLayoutChangeListener(footerLayoutListener)
            footer = pageFooter?.let(::WeakReference)
            pageFooter?.addOnLayoutChangeListener(footerLayoutListener)
        }
        if (pageFooter != null) {
            val params = pageFooter.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null && params.bottomMargin != this.bottom) {
                pageFooter.updateLayoutParams<ViewGroup.MarginLayoutParams> { bottomMargin = this@GlassContentInsets.bottom }
            }
            // Pagination floats above the controls too. Results keep their full viewport
            // and scroll under it, with sufficient end padding to reach the final row.
            host.findViewById<View>(R.id.resultsContainer)?.let { results ->
                val constraints = results.layoutParams as? ConstraintLayout.LayoutParams
                if (constraints != null && constraints.bottomToBottom != ConstraintLayout.LayoutParams.PARENT_ID) {
                    results.updateLayoutParams<ConstraintLayout.LayoutParams> {
                        bottomToTop = ConstraintLayout.LayoutParams.UNSET
                        bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                    }
                }
            }
        }
        val obstruction = this.bottom + if (pageFooter?.isVisible == true) pageFooter.height else 0
        visit(host, obstruction)
    }

    private fun visit(view: View, obstruction: Int) {
        // AppBarLayout owns the top inset. Coordinator's default bottom inset otherwise
        // shortens its scrolling child before the transparent navigation bar begins.
        if (view is CoordinatorLayout && view.fitsSystemWindows) view.fitsSystemWindows = false
        val verticalScroll = view is ScrollView || view is NestedScrollView ||
            (view is RecyclerView && view.layoutManager?.canScrollVertically() != false)
        if (verticalScroll) {
            if (originalBottom.putIfAbsent(view, view.paddingBottom) == null && view is InsetsRecyclerView) {
                // Replace this list's stock navigation padding; the activity's obstruction
                // already includes the system bar and must survive later inset dispatches.
                ViewCompat.setOnApplyWindowInsetsListener(view) { _, insets ->
                    update(bottom)
                    insets
                }
            }
            val padding = maxOf(originalBottom[view] ?: 0, obstruction + gap)
            if (view.paddingBottom != padding) view.updatePadding(bottom = padding)
            (view as ViewGroup).clipToPadding = false
            // Nested shelves and a home page's inner recycler belong to this scroll range.
            return
        }
        if (view is HorizontalScrollView || view is RecyclerView) return
        if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index), obstruction)
    }
}
