package code.name.monkey.retromusic.fragments.streaming

import android.view.View
import androidx.core.view.updatePadding
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** Full-height scroll canvases continue behind the independent floating header capsules. */
internal class StreamingHeaderInsets(
    private val headers: List<View>,
    private val canvas: View,
    private val scrolls: List<View>
) {
    private val originals = scrolls.associateWith { it.paddingTop }
    private val gap = (12 * canvas.resources.displayMetrics.density).toInt()
    private val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> update() }

    fun attach() {
        headers.forEach { it.addOnLayoutChangeListener(listener) }
        canvas.addOnLayoutChangeListener(listener)
        update()
    }

    internal fun update() {
        val obstruction = ((headers.filter { it.visibility != View.GONE && it.parent === canvas.parent }
            .maxOfOrNull { it.bottom } ?: 0)
            - canvas.top).coerceAtLeast(0) + gap
        scrolls.forEach { view ->
            val top = maxOf(originals.getValue(view), obstruction)
            if (view.paddingTop == top) return@forEach
            // RecyclerView normally preserves the child's screen position when padding changes.
            // At the beginning of a page this would leave row zero under the newly expanded title.
            val list = (view as? RecyclerView)?.layoutManager as? LinearLayoutManager
            val atStart = list?.findViewByPosition(0)?.let { list.getDecoratedTop(it) >= view.paddingTop } == true
            view.updatePadding(top = top)
            if (atStart) list?.scrollToPositionWithOffset(0, 0)
        }
    }

    fun detach() {
        headers.forEach { it.removeOnLayoutChangeListener(listener) }
        canvas.removeOnLayoutChangeListener(listener)
    }
}
