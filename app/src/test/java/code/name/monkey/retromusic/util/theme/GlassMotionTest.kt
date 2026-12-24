package code.name.monkey.retromusic.util.theme

import android.animation.ValueAnimator
import android.content.SharedPreferences
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.GENERAL_THEME
import code.name.monkey.retromusic.util.PreferenceUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = App::class)
class GlassMotionTest {
    @Test fun reducedMotionKeepsNativeGesturesAndRestoresClippingDuringADrag() {
        val app = RuntimeEnvironment.getApplication()
        // Robolectric may recreate the Application between classes in a shared SDK
        // sandbox while this process singleton still holds its original preference instance.
        val preferences = ReflectionHelpers.getStaticField<SharedPreferences>(
            PreferenceUtil::class.java, "sharedPreferences")
        val originalTheme = preferences.getString(GENERAL_THEME, null)
        val originalScale = ValueAnimator.getDurationScale()
        val setScale = ValueAnimator::class.java.getDeclaredMethod("setDurationScale", Float::class.javaPrimitiveType)
        try {
            preferences.edit().putString(GENERAL_THEME, "liquid_glass").commit()
            val window = FrameLayout(app)
            val parent = FrameLayout(app)
            val view = View(app)
            window.addView(parent)
            parent.addView(view)
            val motion = requireNotNull(GlassMotion.attach(view, claimsDrag = true))
            val actions = mutableListOf<Int>()
            fun touch(action: Int, x: Float): Boolean {
                val event = MotionEvent.obtain(0L, 1L, action, x, 20f, 0)
                return try {
                    motion.dispatchTouchEvent(event) {
                        actions += it.actionMasked
                        false
                    }
                } finally {
                    event.recycle()
                }
            }

            setScale.invoke(null, 1f)
            assertTrue(touch(MotionEvent.ACTION_DOWN, 20f))
            touch(MotionEvent.ACTION_MOVE, 60f)
            assertFalse(parent.clipChildren)
            setScale.invoke(null, 0f)
            touch(MotionEvent.ACTION_UP, 60f)
            assertTrue(parent.clipChildren)
            assertTrue(parent.clipToPadding)
            assertTrue(view.animationMatrix?.isIdentity != false)

            actions.clear()
            assertFalse(touch(MotionEvent.ACTION_DOWN, 20f))
            assertFalse(touch(MotionEvent.ACTION_MOVE, 60f))
            assertFalse(touch(MotionEvent.ACTION_UP, 60f))
            assertEquals(listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP), actions)
            assertTrue(parent.clipChildren)
            assertTrue(view.animationMatrix?.isIdentity != false)
        } finally {
            setScale.invoke(null, originalScale)
            preferences.edit().putString(GENERAL_THEME, originalTheme).commit()
            stopKoin()
        }
    }
}
