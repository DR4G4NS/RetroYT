package code.name.monkey.retromusic.metadata

import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import code.name.monkey.retromusic.App
import code.name.monkey.retromusic.R
import code.name.monkey.retromusic.fragments.settings.ImageSettingFragment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = App::class)
class ImageSettingFragmentTest {
    @Test fun keyPreferenceIsOptionalAndDialogDoesNotPersistOrExposeInvalidInput() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.Theme_RetroMusic_FollowSystem)
        controller.setup()
        val fragment = ImageSettingFragment()
        activity.supportFragmentManager.beginTransaction().add(android.R.id.content, fragment).commitNow()
        val preference = fragment.findPreference<androidx.preference.Preference>("lastfm_personal_key")!!
        assertFalse(preference.isPersistent)
        // The preference action does not depend on a preconfigured key or external account.
        preference.onPreferenceClickListener!!.onPreferenceClick(preference)
        val dialog = ShadowAlertDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertTrue(dialog.window!!.attributes.flags and android.view.WindowManager.LayoutParams.FLAG_SECURE != 0)
        val input = findInput(dialog.window!!.decorView)!!
        assertFalse(input.isSaveEnabled)
        input.setText("invalid key")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertTrue(dialog.isShowing)
        assertNotNull(input.error)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertEquals("", input.text.toString())
        assertFalse(activity.getSharedPreferences("${activity.packageName}_preferences", 0).contains("lastfm_personal_key"))
        controller.pause().stop().destroy()
    }

    private fun findInput(view: android.view.View): EditText? {
        if (view is EditText) return view
        if (view is android.view.ViewGroup) for (i in 0 until view.childCount) {
            findInput(view.getChildAt(i))?.let { return it }
        }
        return null
    }
}
