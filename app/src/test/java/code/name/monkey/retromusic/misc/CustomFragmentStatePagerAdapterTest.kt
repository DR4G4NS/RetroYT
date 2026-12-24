package code.name.monkey.retromusic.misc

import android.app.Application
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
import androidx.viewpager.widget.ViewPager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CustomFragmentStatePagerAdapterTest {
    @Test fun movingThePlayingPageKeepsItsViewWhenTheOldNeighborIsDestroyed() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        val pager = ViewPager(activity).apply { id = View.generateViewId() }
        activity.setContentView(pager)
        val adapter = ReorderingAdapter(activity.supportFragmentManager)
        pager.adapter = adapter
        layout(pager)
        pager.setCurrentItem(1, false)
        layout(pager)
        val current = adapter.getFragment(1)
        val coverView = current.requireView()
        val oldNeighbor = adapter.getFragment(2)

        adapter.moveCover()
        layout(pager)

        assertEquals(2, pager.currentItem)
        assertSame(current, adapter.getFragment(2))
        assertSame(coverView, current.requireView())
        assertNotSame(oldNeighbor, adapter.getFragment(2))
        assertNotSame(current, adapter.getFragment(1))
    }

    private fun layout(pager: ViewPager) {
        val size = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        pager.measure(size, size)
        pager.layout(0, 0, 400, 400)
    }

    private class ReorderingAdapter(manager: FragmentManager) : CustomFragmentStatePagerAdapter(manager) {
        override fun getCount() = 4
        override fun getItem(position: Int): Fragment = CoverFragment()

        fun moveCover() = updateItemPositions { old, _ -> if (old == 1) 2 else POSITION_NONE }
    }

    class CoverFragment : Fragment() {
        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?) =
            View(inflater.context)
    }
}
