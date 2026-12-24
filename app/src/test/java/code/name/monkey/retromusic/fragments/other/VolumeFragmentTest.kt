package code.name.monkey.retromusic.fragments.other

import android.graphics.Color
import org.junit.Test

class VolumeFragmentTest {
    @Test
    fun lockScreenCanSetSliderTintBeforeTheVolumeViewIsCreated() {
        VolumeFragment().setTintable(Color.WHITE)
    }

    @Test
    fun playersCanSetControlsTintBeforeTheVolumeViewIsCreated() {
        VolumeFragment().setTintableColor(Color.BLACK)
    }

    @Test
    fun cardBlurCanSetWhiteTintBeforeTheVolumeViewIsCreated() {
        VolumeFragment().tintWhiteColor()
    }
}
