package `in`.bipul.passman

import android.app.Application
import android.content.Context
import android.os.Build
import `in`.bipul.passman.backup.AutoBackup
import `in`.bipul.passman.data.Settings
import `in`.bipul.passman.exchange.CredentialExchange
import `in`.bipul.passman.passkey.PasskeyDiagnostics
import `in`.bipul.passman.security.AutoLock
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.security.PasswordReminder
import `in`.bipul.passman.security.SecureClipboard
import `in`.bipul.passman.vault.Vault
import `in`.bipul.passman.vault.VaultLockedException
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** Holds the vault and the services around it, shared by the app's screens and its autofill service. */
class PassManagerApp : Application() {

    /** Work that outlives a screen (a backup due a few seconds after a change). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val settings: Settings by lazy { Settings(getSharedPreferences("settings", MODE_PRIVATE)) }

    val vault: Vault by lazy { Vault(File(filesDir, "vault"), device = deviceName()) }

    val biometric: BiometricUnlock by lazy { BiometricUnlock(this, noBackupFilesDir) }

    /** Kept out of Android's backups (see the backup rules), like the backup file's settings. */
    val reminder: PasswordReminder by lazy { PasswordReminder(getSharedPreferences("security", MODE_PRIVATE)) }

    val clipboard: SecureClipboard by lazy { SecureClipboard(this, settings) }

    val autoLock: AutoLock by lazy { AutoLock(vault, settings) }

    val backup: AutoBackup by lazy { AutoBackup(this, vault, getSharedPreferences("backup", MODE_PRIVATE), scope) }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(autoLock)
        scope.launch { vault.load() }
        backup.start()
        // The passkey sign-in check keeps nothing from the vault (account names, sites) once it locks.
        scope.launch {
            var wasOpen = false
            vault.states.collect { s ->
                if (wasOpen && s !is VaultState.Open) PasskeyDiagnostics.forgetVaultDetails()
                wasOpen = s is VaultState.Open
            }
        }
        // An offer to let other apps copy the vault ends after a while (see Passkeys → Copy to another app).
        scope.launch { CredentialExchange.withdrawIfExpired(this@PassManagerApp) }
    }

    /**
     * The vault was just unlocked: the password reminder restarts (if the password was typed), logins
     * combining a password, 2FA code or passkeys (from older versions) are split, and old Trash goes.
     */
    fun unlocked(withPassword: Boolean) {
        if (withPassword) reminder.passwordUsed()
        scope.launch {
            try {
                vault.separateCredentials()
                vault.purgeTrash()
            } catch (e: VaultLockedException) {
                // Locked again already.
            }
        }
        // Changes made on another phone can only be compared while unlocked.
        backup.check(force = true)
    }
}

/** This phone's name as people know it ("Samsung SM-S918B", "Google Pixel 8"), saved with the vault's changes. */
private fun deviceName(): String {
    val maker = Build.MANUFACTURER.orEmpty().trim().replaceFirstChar { it.titlecase() }
    val model = Build.MODEL.orEmpty().trim()
    return when {
        model.startsWith(maker, ignoreCase = true) -> model
        else -> "$maker $model".trim()
    }
}

val Context.passApp: PassManagerApp get() = applicationContext as PassManagerApp
