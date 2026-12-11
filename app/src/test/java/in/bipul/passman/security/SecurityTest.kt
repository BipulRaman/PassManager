package `in`.bipul.passman.security

import android.app.Activity
import android.content.Context
import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.data.AutoLock as AutoLockOption
import `in`.bipul.passman.data.Settings
import `in`.bipul.passman.vault.Vault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SecurityTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun `PasswordReminder asks again after 14 days`() {
        val context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("reminder-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        var now = 1_700_000_000_000L
        val reminder = PasswordReminder(prefs) { now }

        assertTrue(reminder.due)
        reminder.passwordUsed()
        assertFalse(reminder.due)

        now += 13L * 24 * 60 * 60 * 1000L
        assertFalse(reminder.due)

        now += 2L * 24 * 60 * 60 * 1000L
        assertTrue(reminder.due)
    }

    @Test
    fun `AutoLock locks after timeout and honors allowLeaving grace period`() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        val settings = Settings(context.getSharedPreferences("autolock-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() })
        val vault = Vault(temp.newFolder(), KdfParams(128, 1, 1), io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined)
        vault.create("master-pass")

        var elapsed = 10_000L
        val autoLock = AutoLock(vault, settings) { elapsed }
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        // Default autoLock is 5 minutes; switch to IMMEDIATELY
        settings.update { it.copy(autoLock = AutoLockOption.IMMEDIATELY) }
        autoLock.onActivityStarted(activity)

        // Leaving for file picker gives 5-minute grace even when IMMEDIATELY is chosen
        autoLock.allowLeaving()
        autoLock.onActivityStopped(activity)
        assertTrue(vault.isUnlocked)
        elapsed += 60_000L
        autoLock.lockIfDue()
        assertTrue(vault.isUnlocked)

        // Returning resets leaving flag; stopping again without allowLeaving locks immediately
        autoLock.onActivityStarted(activity)
        assertTrue(vault.isUnlocked)
        autoLock.onActivityStopped(activity)
        assertFalse(vault.isUnlocked)
    }
}
