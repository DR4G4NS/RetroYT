package code.name.monkey.retromusic.transform

import android.app.Application
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AlbumCoverTransformsTest {
    @Test fun coverRetainsItsAspectRatioAndRecentersWhenItBecomesThePlayingPage() {
        val effects = listOf(NormalPageTransformer(), CascadingPageTransformer(), VerticalStackTransformer())
        for (effect in effects) {
            val cover = View(RuntimeEnvironment.getApplication()).apply { layout(0, 0, 360, 360) }
            effect.transformPage(cover, 0f)
            val centeredScale = cover.scaleX
            for (position in listOf(1.25f, 0.8f, -0.4f, -1.25f, 0f)) {
                effect.transformPage(cover, position)
                assertEquals(effect.javaClass.simpleName, cover.scaleX, cover.scaleY, 0f)
            }
            assertEquals(centeredScale, cover.scaleX, 0f)
            assertEquals(0f, cover.translationX, 0f)
            assertEquals(0f, cover.translationY, 0f)
            assertEquals(0f, cover.rotation, 0f)
        }
    }
}
