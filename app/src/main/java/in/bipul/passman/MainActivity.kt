package `in`.bipul.passman

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.ui.PassManagerUi

/**
 * The only activity of the app itself (autofill has [in.bipul.passman.autofill.AutofillActivity]).
 * A FragmentActivity, as Android's biometric prompt needs one.
 */
class MainActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        secureWindow(this, !passApp.settings.current.allowScreenshots)
        // Other autofill services never see what's typed or shown here.
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        setContent { PassManagerUi(passApp, ::applySystemBars) { secureWindow(this, it) } }
    }

    /** Status and navigation bar icons follow the app's theme, which can differ from the system's. */
    private fun applySystemBars(dark: Boolean) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
            navigationBarStyle = SystemBarStyle.auto(LIGHT_SCRIM, DARK_SCRIM) { dark },
        )
    }

    companion object {
        // The scrims androidx.activity uses behind 3-button navigation.
        val LIGHT_SCRIM = Color.argb(0xE6, 0xFF, 0xFF, 0xFF)
        val DARK_SCRIM = Color.argb(0x80, 0x1B, 0x1B, 0x1B)

        /** FLAG_SECURE: no screenshots or screen recording, and a blank preview in Recents. */
        fun secureWindow(activity: FragmentActivity, secure: Boolean) {
            if (secure) {
                activity.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }
}
