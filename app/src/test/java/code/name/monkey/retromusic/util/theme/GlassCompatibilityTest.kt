package code.name.monkey.retromusic.util.theme

import android.app.Application
import android.graphics.RuntimeShader
import android.widget.FrameLayout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GlassCompatibilityTest {
    @Test
    @Config(sdk = [24])
    fun oldAndroidCanCreateBackdropWithoutLoadingRenderNodeOrShaders() {
        val scene = GlassBackdrop(FrameLayout(RuntimeEnvironment.getApplication()))
        assertFalse(scene.supported)
        scene.onPreDraw()
    }

    @Test
    @Config(sdk = [31])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun android12BuildsNativeBlurWithoutLoadingRuntimeShader() {
        val lensClass = Class.forName("${LiquidGlassDrawable::class.java.name}\$Lens31")
        val lens = lensClass.getDeclaredConstructor(LiquidGlassOptics::class.java, Boolean::class.javaPrimitiveType)
            .apply { isAccessible = true }.newInstance(LiquidGlassOptics.fromTransparency(65), true)
        val floatType = Float::class.javaPrimitiveType!!
        val effect = lensClass.getDeclaredMethod("effect", Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType, floatType, floatType, floatType, floatType,
            floatType, floatType).apply { isAccessible = true }
        assertNotNull(effect.invoke(lens, 300, 80, 12f, 276f, 56f, 24f, 1f, 3.5f))
    }

    @Test
    @Config(sdk = [35])
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun android13ShaderSourceCompilesWithNativeRuntime() {
        // Robolectric's SDK 26–34 native graphics use Android S's Skia, which predates
        // RuntimeShader child.eval(). SDK 35 supplies a capable native compiler:
        // https://github.com/robolectric/robolectric/issues/9691
        for (name in listOf("Bend33", "Face33")) {
            val shaderClass = Class.forName("${LiquidGlassDrawable::class.java.name}\$$name")
            val source = shaderClass.getDeclaredField("SOURCE").apply { isAccessible = true }.get(null) as String
            // Compile the production AGSL with Android's native compiler, including its
            // colour/uniform syntax; string inspection would not catch shader regressions.
            assertNotNull(RuntimeShader(source))
        }
    }
}
