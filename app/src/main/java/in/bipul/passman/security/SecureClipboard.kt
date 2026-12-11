package `in`.bipul.passman.security

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import `in`.bipul.passman.data.Settings

/**
 * Copying to the clipboard. Secrets are marked sensitive (Android 13+ hides them in its clipboard
 * preview, and keyboards don't keep them) and cleared again after the time set in Settings, unless
 * something else was copied since.
 */
class SecureClipboard(private val context: Context, private val settings: Settings) {
    private val handler = Handler(Looper.getMainLooper())
    private var clear: Runnable? = null

    /** When Android stamped the last secret copied (0: none waiting to be cleared). */
    private var copiedAt = 0L

    /**
     * Copies [text]. Returns true if the app should say so itself: Android 13+ shows its own
     * confirmation for every copy.
     */
    fun copy(label: String, text: String, secret: Boolean): Boolean {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
        val clip = ClipData.newPlainText(label, text)
        if (secret) clip.description.extras = PersistableBundle().apply { putBoolean(EXTRA_IS_SENSITIVE, true) }
        clipboard.setPrimaryClip(clip)
        clear?.let(handler::removeCallbacks)
        clear = null
        val seconds = settings.current.clipboardClear.seconds
        if (secret && seconds > 0) {
            copiedAt = try {
                clipboard.primaryClipDescription?.timestamp ?: 0L
            } catch (e: SecurityException) {
                0L
            }
            val task = Runnable { clearIfUnchanged() }
            clear = task
            handler.postDelayed(task, seconds * 1000L)
        }
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
    }

    private fun clearIfUnchanged() {
        clear = null
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        // In the background Android 10+ hides the clipboard from apps, so whose it is can't always be told;
        // then it's cleared anyway, as the secret most likely is still there.
        val now = try {
            clipboard.primaryClipDescription
        } catch (e: SecurityException) {
            null
        }
        if (now != null && copiedAt != 0L && now.timestamp != copiedAt) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            clipboard.clearPrimaryClip()
        } else {
            clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
        }
        copiedAt = 0L
    }

    private companion object {
        /** ClipDescription.EXTRA_IS_SENSITIVE (Android 13); older versions ignore it, some keyboards honour it. */
        const val EXTRA_IS_SENSITIVE = "android.content.extra.IS_SENSITIVE"
    }
}
