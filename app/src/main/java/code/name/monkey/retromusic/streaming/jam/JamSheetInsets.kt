package code.name.monkey.retromusic.streaming.jam

import android.graphics.Point
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/** Reserve only the keyboard area that actually overlaps the sheet after adjustResize. */
internal class JamSheetInsets(private val root: View) {
    private val location = IntArray(2)
    private val displaySize = Point()
    private val windows = root.context.getSystemService(WindowManager::class.java)
    private var insets: WindowInsetsCompat? = null
    private val updateAfterLayout = Runnable { update() }
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> scheduleUpdate() }

    private fun scheduleUpdate() {
        root.removeCallbacks(updateAfterLayout)
        root.post(updateAfterLayout)
    }

    fun attach() {
        root.addOnLayoutChangeListener(layoutListener)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, value ->
            insets = value
            scheduleUpdate()
            value
        }
        ViewCompat.requestApplyInsets(root)
    }

    private fun update() {
        val value = insets ?: return
        val safe = value.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        root.getLocationOnScreen(location)
        val keyboard = value.getInsets(WindowInsetsCompat.Type.ime()).bottom
        // VisibleDisplayFrame is already adjusted by some OEM dialog implementations.
        // Window bounds and IME insets share a stable coordinate system, including rotation.
        val windowBottom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windows.currentWindowMetrics.bounds.bottom
        } else {
            @Suppress("DEPRECATION")
            windows.defaultDisplay.getRealSize(displaySize)
            displaySize.y
        }
        root.updatePadding(left = safe.left, right = safe.right, bottom = bottomPadding(
            location[1] + root.height, windowBottom - keyboard, keyboard, safe.bottom))
        // Material's full-height sheet already owns the top inset.
    }

    fun detach() {
        root.removeOnLayoutChangeListener(layoutListener)
        root.removeCallbacks(updateAfterLayout)
        ViewCompat.setOnApplyWindowInsetsListener(root, null)
        insets = null
    }

    companion object {
        internal fun bottomPadding(rootBottom: Int, visibleBottom: Int, ime: Int, navigation: Int): Int =
            if (ime > 0) (rootBottom - visibleBottom).coerceIn(0, ime) else navigation
    }
}
