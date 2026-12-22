package `in`.bipul.passman.ui.lock

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.passApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import javax.crypto.Cipher
import kotlin.coroutines.resume

sealed interface BiometricOutcome {
    data class Success(val cipher: Cipher) : BiometricOutcome
    data object Cancelled : BiometricOutcome
    data class Failed(val message: String) : BiometricOutcome
}

/**
 * Asks for the phone's screen lock itself (PIN, pattern or password), not a fingerprint or face:
 * [confirm] is true once it's entered, false if cancelled, null when the phone has no screen lock.
 */
class ScreenLockCheck internal constructor(private val activity: FragmentActivity?, private val launch: (Intent) -> Unit) {
    internal var waiting: CompletableDeferred<Boolean>? = null

    suspend fun confirm(title: String, subtitle: String): Boolean? {
        val activity = activity ?: return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return prompt(activity, title, subtitle, BiometricManager.Authenticators.DEVICE_CREDENTIAL)
        // Before Android 11 the biometric prompt can't ask for the screen lock alone, so the system's own
        // confirm screen does (on Android 10 it may offer the fingerprint as well).
        val keyguard = activity.getSystemService(KeyguardManager::class.java)
        if (keyguard == null || !keyguard.isDeviceSecure) return null
        @Suppress("DEPRECATION")
        val intent = keyguard.createConfirmDeviceCredentialIntent(title, subtitle) ?: return null
        val result = CompletableDeferred<Boolean>()
        waiting?.cancel()
        waiting = result
        // Another app's screen: the vault isn't locked while it's up.
        activity.passApp.autoLock.allowLeaving()
        launch(intent)
        return try {
            result.await()
        } finally {
            if (waiting === result) waiting = null
        }
    }
}

@Composable
fun rememberScreenLockCheck(): ScreenLockCheck {
    val activity = LocalActivity.current as? FragmentActivity
    val current = remember { arrayOfNulls<ScreenLockCheck>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        current[0]?.waiting?.complete(result.resultCode == Activity.RESULT_OK)
    }
    return remember(activity, launcher) { ScreenLockCheck(activity) { launcher.launch(it) }.also { current[0] = it } }
}

/**
 * Asks the user to prove it's them, with strong biometrics or the phone's screen lock (PIN, pattern,
 * password). True once they do, false if they cancel or fail, null when the phone has neither set up.
 */
suspend fun confirmUser(activity: FragmentActivity, title: String, subtitle: String): Boolean? =
    prompt(activity, title, subtitle, BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)

private suspend fun prompt(activity: FragmentActivity, title: String, subtitle: String, allowed: Int): Boolean? {
    if (BiometricManager.from(activity).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) return null
    return suspendCancellableCoroutine { cont ->
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (cont.isActive) cont.resume(true)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (cont.isActive) cont.resume(false)
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(allowed)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info)
        cont.invokeOnCancellation { prompt.cancelAuthentication() }
    }
}

/** Shows Android's biometric prompt (strong biometrics only), unlocking [cipher] when it succeeds. */
suspend fun authenticate(activity: FragmentActivity, cipher: Cipher, title: String, subtitle: String, negative: String): BiometricOutcome =
    suspendCancellableCoroutine { cont ->
        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val unlocked = result.cryptoObject?.cipher
                    if (cont.isActive) cont.resume(if (unlocked != null) BiometricOutcome.Success(unlocked) else BiometricOutcome.Failed(""))
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!cont.isActive) return
                    val cancelled = errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON || errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_CANCELED
                    cont.resume(if (cancelled) BiometricOutcome.Cancelled else BiometricOutcome.Failed(errString.toString()))
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setNegativeButtonText(negative)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setConfirmationRequired(false)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        cont.invokeOnCancellation { prompt.cancelAuthentication() }
    }
