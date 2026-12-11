package `in`.bipul.passman.ui.settings

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.credentials.CredentialManager
import android.os.Build
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.core.net.toUri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import `in`.bipul.passman.R
import `in`.bipul.passman.passkey.PassCredentialService
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.lock.BiometricOutcome
import `in`.bipul.passman.ui.lock.authenticate
import kotlinx.coroutines.launch
import java.security.GeneralSecurityException

/** Whether PassManager is enabled as an Android 14+ Credential Manager passkey provider. */
@Stable
class PasskeyStatus(val supported: Boolean, val enabled: Boolean, val openSettings: () -> Unit)

@Composable
fun rememberPasskeyStatus(): PasskeyStatus {
    val app = LocalAppState.current
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        checks++
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { checks++ }
    val supported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    val unavailable = stringResource(R.string.passkeys_settings_unavailable)
    val enabled = remember(checks, supported) {
        if (!supported) {
            false
        } else {
            try {
                val cm = context.getSystemService(CredentialManager::class.java)
                cm?.isEnabledCredentialProviderService(ComponentName(context, PassCredentialService::class.java)) == true
            } catch (_: Exception) {
                false
            }
        }
    }
    return PasskeyStatus(
        supported = supported,
        enabled = enabled,
        openSettings = {
            if (!supported) {
                app.say(unavailable)
            } else {
                app.app.autoLock.allowLeaving()
                val intents = buildList {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                        add(Intent(Settings.ACTION_CREDENTIAL_PROVIDER).setData("package:${context.packageName}".toUri()))
                    } else {
                        add(Intent("android.settings.CREDENTIAL_PROVIDER").setData("package:${context.packageName}".toUri()))
                    }
                    add(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData("package:${context.packageName}".toUri()))
                }
                var launched = false
                for (intent in intents) {
                    try {
                        launcher.launch(intent)
                        launched = true
                        break
                    } catch (_: ActivityNotFoundException) {
                        // Try next fallback intent.
                    }
                }
                if (!launched) app.say(unavailable)
            }
        },
    )
}

/** Whether PassManager is Android's autofill service, and the way to make it so. */
@Stable
class AutofillStatus(val supported: Boolean, val enabled: Boolean, val turnOn: () -> Unit)

@Composable
fun rememberAutofillStatus(): AutofillStatus {
    val app = LocalAppState.current
    val context = LocalContext.current
    var checks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        checks++
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { checks++ }
    val manager = remember { context.getSystemService(AutofillManager::class.java) }
    val unsupported = stringResource(R.string.autofill_unsupported)
    val enabled = remember(checks) { manager?.hasEnabledAutofillServices() == true }
    return AutofillStatus(
        supported = manager?.isAutofillSupported == true,
        enabled = enabled,
        turnOn = {
            app.app.autoLock.allowLeaving()
            try {
                launcher.launch(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData("package:${context.packageName}".toUri()))
            } catch (e: ActivityNotFoundException) {
                app.say(unsupported)
            }
        },
    )
}

/** Fingerprint and face unlock: whether it's on, and turning it on (with a biometric check) or off. */
@Stable
class BiometricSetup(val availability: BiometricUnlock.Availability, val enabled: Boolean, val turnOn: () -> Unit, val turnOff: () -> Unit)

@Composable
fun rememberBiometricSetup(): BiometricSetup {
    val app = LocalAppState.current
    val activity = LocalActivity.current as? FragmentActivity
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(app.app.biometric.enabled) }
    var checks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        checks++
        enabled = app.app.biometric.enabled
        onPauseOrDispose { }
    }
    val availability = remember(checks) { app.app.biometric.availability() }
    val title = stringResource(R.string.biometric_enable_title)
    val subtitle = stringResource(R.string.biometric_enable_subtitle)
    val cancel = stringResource(R.string.cancel)
    val done = stringResource(R.string.biometric_enabled)
    val failed = stringResource(R.string.biometric_enable_failed)
    return BiometricSetup(
        availability = availability,
        enabled = enabled,
        turnOn = turnOn@{
            if (activity == null) return@turnOn
            val cipher = try {
                app.app.biometric.enrollCipher()
            } catch (e: GeneralSecurityException) {
                app.say(failed)
                return@turnOn
            } catch (e: IllegalStateException) {
                app.say(failed)
                return@turnOn
            }
            scope.launch {
                when (val outcome = authenticate(activity, cipher, title, subtitle, cancel)) {
                    is BiometricOutcome.Success -> {
                        val key = app.vault.vaultKey()
                        val id = app.vault.vaultId
                        if (key == null || id == null) return@launch
                        try {
                            app.app.biometric.save(outcome.cipher, key, id)
                            enabled = true
                            app.say(done)
                        } catch (e: Exception) {
                            app.app.biometric.disable()
                            app.say(failed)
                        } finally {
                            key.fill(0)
                        }
                    }
                    is BiometricOutcome.Failed -> app.say(outcome.message.ifEmpty { failed })
                    BiometricOutcome.Cancelled -> app.app.biometric.disable()
                }
            }
        },
        turnOff = {
            app.app.biometric.disable()
            enabled = false
        },
    )
}
