package code.name.monkey.retromusic.streaming.jam

import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.databinding.SheetJamBinding
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test
import org.koin.core.context.stopKoin
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class, qualifiers = "mdpi")
class JamSearchLayoutTest {
    @After fun releaseApplicationGraph() { stopKoin() }

    @Test fun searchAndResultsRemainReachableInTheResizedKeyboardViewport() {
        val app = RuntimeEnvironment.getApplication()
        val configuration = Configuration(app.resources.configuration).apply { fontScale = 1.3f }
        val context = ContextThemeWrapper(app.createConfigurationContext(configuration), R.style.Theme_RetroMusic)
        val binding = SheetJamBinding.inflate(LayoutInflater.from(context))
        binding.sessionScroll.visibility = View.GONE
        binding.searchPanel.visibility = View.VISIBLE
        binding.searchResults.visibility = View.VISIBLE
        binding.searchStatus.visibility = View.VISIBLE
        binding.searchStatus.text = context.getString(R.string.jam_search_results, 39)
        binding.searchMore.visibility = View.VISIBLE
        for ((width, height) in listOf(360 to 420, 640 to 300, 800 to 500)) {
            binding.root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            binding.root.layout(0, 0, width, height)
            assertTrue("The complete field must fit above results", binding.searchInput.height >= 56)
            assertTrue("Results at $width x $height: field=${binding.searchInput.height}, status=${binding.searchStatus.height}, toolbar=${binding.toolbar.height}, results=${binding.searchResults.height}", binding.searchResults.height >= 48)
            assertTrue("Pagination stays inside the resized panel", binding.searchMore.bottom <= binding.searchPanel.height)
        }
    }
}
