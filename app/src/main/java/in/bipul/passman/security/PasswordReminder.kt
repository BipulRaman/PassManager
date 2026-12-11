package `in`.bipul.passman.security

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Asks for the master password instead of a fingerprint now and then (every [DAYS] days), so it
 * isn't forgotten: nobody can recover a vault without it. Kept in no-backup storage.
 */
class PasswordReminder(private val prefs: SharedPreferences, private val clock: () -> Long = System::currentTimeMillis) {

    /** The master password was just typed (or set). */
    fun passwordUsed() {
        prefs.edit { putLong(LAST, clock()) }
    }

    val due: Boolean get() = clock() - prefs.getLong(LAST, 0L) > DAYS * 24 * 60 * 60 * 1000L

    companion object {
        const val DAYS = 14
        private const val LAST = "last_password_unlock"
    }
}
