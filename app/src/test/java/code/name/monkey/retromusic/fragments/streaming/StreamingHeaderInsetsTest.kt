package code.name.monkey.retromusic.fragments.streaming

import android.app.Application
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "mdpi")
class StreamingHeaderInsetsTest {
    @Test fun growingTitleRepositionsTheFirstRowButDoesNotResetAScrolledList() {
        val context = RuntimeEnvironment.getApplication()
        val header = View(context).apply { layout(0, 0, 360, 120) }
        val canvas = View(context).apply { layout(0, 0, 360, 800) }
        val manager = LinearLayoutManager(context)
        val list = RecyclerView(context).apply {
            layoutManager = manager
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 80
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                    object : RecyclerView.ViewHolder(View(context).apply {
                        layoutParams = RecyclerView.LayoutParams(-1, 72)
                    }) {}
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            }
        }
        fun layoutList() {
            list.measure(View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY))
            list.layout(0, 0, 360, 800)
        }
        val insets = StreamingHeaderInsets(listOf(header), canvas, listOf(list))
        insets.attach()
        layoutList()
        header.layout(0, 0, 360, 252)
        layoutList()
        assertEquals(264, manager.findViewByPosition(0)!!.top)
        manager.scrollToPositionWithOffset(18, 0)
        layoutList()
        header.layout(0, 0, 360, 160)
        layoutList()
        assertTrue(manager.findFirstVisibleItemPosition() > 0)
        insets.detach()
    }

    @Test fun headerChangesReserveSpaceWithoutAccumulationOrChangingTheViewport() {
        val context = RuntimeEnvironment.getApplication()
        val header = View(context).apply { layout(0, 0, 360, 200) }
        val album = View(context).apply { layout(0, 200, 360, 264); visibility = View.GONE }
        val canvas = View(context).apply { layout(0, 0, 360, 800) }
        val scroll = View(context).apply { layout(0, 0, 360, 800); setPadding(4, 8, 6, 120) }
        val insets = StreamingHeaderInsets(listOf(header, album), canvas, listOf(scroll))
        insets.attach()
        repeat(12) { insets.update() }
        assertEquals(212, scroll.paddingTop)
        assertEquals(800, scroll.height)
        assertEquals(120, scroll.paddingBottom)
        album.visibility = View.VISIBLE
        insets.update()
        assertEquals(276, scroll.paddingTop)
        album.visibility = View.GONE
        header.layout(0, 0, 360, 120)
        assertEquals(132, scroll.paddingTop)
        insets.detach()
        header.layout(0, 0, 360, 300)
        assertEquals(132, scroll.paddingTop)
    }
}
