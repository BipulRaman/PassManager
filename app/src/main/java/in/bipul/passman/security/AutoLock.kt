package `in`.bipul.passman.security

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import `in`.bipul.passman.data.Settings
import `in`.bipul.passman.vault.Vault

/**
 * Locks the vault once PassManager has been out of sight for the time set in Settings: its screens
 * all stopped (home button, another app, screen off). Opening another app's screen on purpose (a file
 * picker) gives it a few minutes more, so choosing a file doesn't lock the vault halfway through.
 *
 * Android delays timers while the phone sleeps, so the time is also checked whenever PassManager
 * comes back and before autofill fills anything ([lockIfDue]).
 */
class AutoLock(
    private val vault: Vault,
    private val settings: Settings,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
) : Application.ActivityLifecycleCallbacks {

    private val handler = Handler(Looper.getMainLooper())
    private val lockTask = Runnable { lockIfDue() }
    private var started = 0

    /** When PassManager went out of sight (elapsed realtime); 0 while it's on screen. */
    @Volatile
    private var hiddenSince = 0L

    @Volatile
    private var leaving = false

    /** About to open another app's screen (a file picker, the system's autofill settings). */
    fun allowLeaving() {
        leaving = true
    }

    /** Locks the vault if PassManager has been out of sight longer than the auto-lock time. */
    fun lockIfDue() {
        val since = hiddenSince
        if (since == 0L) return
        val timeout = timeout()
        if (timeout >= 0 && clock() - since >= timeout) vault.lock()
    }

    override fun onActivityStarted(activity: Activity) {
        started++
        if (started == 1) {
            handler.removeCallbacks(lockTask)
            lockIfDue()
            hiddenSince = 0L
            leaving = false
        }
    }

    override fun onActivityStopped(activity: Activity) {
        started = (started - 1).coerceAtLeast(0)
        if (started > 0 || activity.isChangingConfigurations) return
        hiddenSince = clock()
        val timeout = timeout()
        when {
            timeout < 0 -> Unit
            timeout == 0L -> vault.lock()
            else -> handler.postDelayed(lockTask, timeout)
        }
    }

    private fun timeout(): Long {
        val chosen = settings.current.autoLock.millis
        return if (leaving && chosen >= 0) maxOf(chosen, LEAVING_GRACE) else chosen
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    private companion object {
        const val LEAVING_GRACE = 5 * 60_000L
    }
}
