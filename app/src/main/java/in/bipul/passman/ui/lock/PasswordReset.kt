package `in`.bipul.passman.ui.lock

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.R
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.passApp
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.StrengthMeterBar
import kotlinx.coroutines.launch

/**
 * Forgot the master password: a new one, set once the phone's screen lock and then a fingerprint prove
 * it's the owner (fingerprint unlock's copy of the vault key opens the vault, which keeps that key).
 * Only for a vault with fingerprint unlock on. [onReset] once it's set (the vault is then unlocked);
 * [onUnavailable] when fingerprint unlock turns out to be gone, so the option can be hidden.
 */
@Composable
fun ResetPasswordForm(onReset: () -> Unit, onUnavailable: () -> Unit) {
    val context = LocalContext.current
    val app = context.passApp
    val activity = LocalActivity.current as? FragmentActivity
    val meter = remember { StrengthMeter.get(context) }
    val screenLock = rememberScreenLockCheck()
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var askWeak by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val strength = remember(new) { meter.estimate(new) }
    val valid = new.length >= MIN_MASTER_PASSWORD && new == confirm && !strength.common
    val title = stringResource(R.string.reset_title)
    val lockSubtitle = stringResource(R.string.reset_screen_lock_subtitle)
    val fingerprintSubtitle = stringResource(R.string.reset_fingerprint_subtitle)
    val cancel = stringResource(R.string.cancel)
    val noScreenLock = stringResource(R.string.reset_no_screen_lock)
    val unavailable = stringResource(R.string.reset_unavailable)
    val damaged = stringResource(R.string.vault_damaged)

    val reset: () -> Unit = reset@{
        if (activity == null || busy) return@reset
        busy = true
        error = null
        scope.launch {
            try {
                val start = app.biometric.unlockCipher(app.vault.vaultId)
                if (start !is BiometricUnlock.Start.Ready) {
                    onUnavailable()
                    error = unavailable
                    return@launch
                }
                when (screenLock.confirm(title, lockSubtitle)) {
                    null -> {
                        error = noScreenLock
                        return@launch
                    }
                    false -> return@launch
                    true -> Unit
                }
                val cipher = when (val outcome = authenticate(activity, start.cipher, title, fingerprintSubtitle, cancel)) {
                    is BiometricOutcome.Success -> outcome.cipher
                    is BiometricOutcome.Failed -> {
                        error = outcome.message.ifEmpty { null }
                        return@launch
                    }
                    BiometricOutcome.Cancelled -> return@launch
                }
                val key = app.biometric.open(cipher)
                if (key == null) {
                    error = damaged
                    return@launch
                }
                val done = try {
                    app.vault.resetPassword(key, new)
                } finally {
                    key.fill(0)
                }
                if (!done) {
                    // The fingerprint copy is of a key this vault no longer has.
                    app.biometric.disable()
                    onUnavailable()
                    error = unavailable
                    return@launch
                }
                app.reminder.passwordUsed()
                new = ""
                confirm = ""
                onReset()
            } finally {
                busy = false
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PasswordField(
            value = new,
            onValueChange = {
                new = it
                error = null
            },
            label = stringResource(R.string.new_password),
            isError = new.isNotEmpty() && (new.length < MIN_MASTER_PASSWORD || strength.common),
            supportingText = if (new.isNotEmpty() && new.length < MIN_MASTER_PASSWORD) stringResource(R.string.create_too_short, MIN_MASTER_PASSWORD) else null,
        )
        if (new.isNotEmpty()) StrengthMeterBar(strength, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
        PasswordField(
            value = confirm,
            onValueChange = {
                confirm = it
                error = null
            },
            label = stringResource(R.string.confirm_password),
            isError = confirm.isNotEmpty() && confirm != new,
            supportingText = if (confirm.isNotEmpty() && confirm != new) stringResource(R.string.passwords_differ) else null,
        )
        Text(stringResource(R.string.reset_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(4.dp))
        Button(onClick = { if (strength.weak) askWeak = true else reset() }, enabled = valid && !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (busy) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
            } else {
                PassIcon(R.drawable.ic_fingerprint, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.reset_title))
            }
        }
    }
    if (askWeak) {
        ConfirmDialog(
            title = stringResource(R.string.weak_master_title),
            text = stringResource(R.string.weak_master_text),
            confirm = stringResource(R.string.use_anyway),
            onConfirm = {
                askWeak = false
                reset()
            },
            onDismiss = { askWeak = false },
        )
    }
}
