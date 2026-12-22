package `in`.bipul.passman.ui.lock

import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.R
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.passApp
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.components.BusyDialog
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.StrengthMeterBar
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.vault.UnlockResult
import `in`.bipul.passman.vault.VaultFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** The minimum length of a master password. */
const val MIN_MASTER_PASSWORD = 8

/** A centred, scrolling column for the full-screen lock pages. */
@Composable
private fun LockPage(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(Modifier.widthIn(max = 480.dp), horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

@Composable
private fun Hero(icon: Int = R.drawable.ic_shield_lock) {
    Tile(MaterialTheme.colorScheme.primary, 96.dp) { PassIcon(icon, null, Modifier.size(50.dp), tint = Color.White) }
    Spacer(Modifier.height(24.dp))
}

private enum class SetupStep { WELCOME, CREATE }

/** No vault yet: create one, or restore a backup. */
@Composable
fun SetupScreen() {
    var step by remember { mutableStateOf(SetupStep.WELCOME) }
    val restore = rememberRestore()
    AnimatedContent(targetState = step, label = "setup") { s ->
        when (s) {
            SetupStep.WELCOME -> Welcome(onCreate = { step = SetupStep.CREATE }, onRestore = restore.pick)
            SetupStep.CREATE -> CreateVault(onBack = { step = SetupStep.WELCOME })
        }
    }
    restore.dialogs()
}

@Composable
private fun Welcome(onCreate: () -> Unit, onRestore: () -> Unit) {
    LockPage {
        Hero()
        Text(stringResource(R.string.welcome_title), style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(10.dp))
        Text(
            stringResource(R.string.welcome_text),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Feature(R.drawable.ic_encrypted, stringResource(R.string.welcome_point_encrypted))
        Feature(R.drawable.ic_keyboard, stringResource(R.string.welcome_point_autofill))
        Feature(R.drawable.ic_smartphone, stringResource(R.string.welcome_point_offline))
        Spacer(Modifier.height(28.dp))
        Button(onClick = onCreate, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.create_vault)) }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onRestore, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.restore_backup)) }
    }
}

@Composable
private fun Feature(icon: Int, text: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        PassIcon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(14.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun CreateVault(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.passApp
    val meter = remember { StrengthMeter.get(context) }
    var password by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var askWeak by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val strength = remember(password) { meter.estimate(password) }
    val longEnough = password.length >= MIN_MASTER_PASSWORD
    val matches = password == confirm
    val create = {
        busy = true
        scope.launch {
            app.biometric.disable()
            app.vault.create(password)
            app.reminder.passwordUsed()
        }
        Unit
    }
    androidx.activity.compose.BackHandler(enabled = !busy, onBack = onBack)
    LockPage {
        Hero(R.drawable.ic_password)
        Text(stringResource(R.string.create_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.create_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        PasswordField(
            value = password,
            onValueChange = { password = it },
            label = stringResource(R.string.master_password),
            supportingText = if (password.isNotEmpty() && !longEnough) stringResource(R.string.create_too_short, MIN_MASTER_PASSWORD) else null,
            isError = password.isNotEmpty() && (!longEnough || strength.common),
        )
        if (password.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            StrengthMeterBar(strength, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
        }
        Spacer(Modifier.height(12.dp))
        PasswordField(
            value = confirm,
            onValueChange = { confirm = it },
            label = stringResource(R.string.confirm_password),
            isError = confirm.isNotEmpty() && !matches,
            supportingText = if (confirm.isNotEmpty() && !matches) stringResource(R.string.passwords_differ) else null,
        )
        Spacer(Modifier.height(16.dp))
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
            shape = RoundedCornerShape(16.dp),
        ) {
            Row(Modifier.padding(16.dp)) {
                PassIcon(R.drawable.ic_info, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.create_warning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
        }
        Spacer(Modifier.height(24.dp))
        Button(
            onClick = { if (strength.weak) askWeak = true else create() },
            enabled = longEnough && matches && !strength.common && !busy,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) { Text(stringResource(R.string.create_vault)) }
        TextButton(onClick = onBack, enabled = !busy) { Text(stringResource(R.string.back)) }
    }
    if (askWeak) {
        ConfirmDialog(
            title = stringResource(R.string.weak_master_title),
            text = stringResource(R.string.weak_master_text),
            confirm = stringResource(R.string.use_anyway),
            onConfirm = {
                askWeak = false
                create()
            },
            onDismiss = { askWeak = false },
        )
    }
    if (busy) BusyDialog(stringResource(R.string.creating_vault))
}

/**
 * The vault is locked: the master password, or a fingerprint, opens it. Also used by autofill's
 * screen, with its own [title]. With [allowReset] (the app itself), a forgotten master password can be
 * reset there while fingerprint unlock is on.
 */
@Composable
fun UnlockScreen(title: String? = null, allowReset: Boolean = false, onUnlocked: (withPassword: Boolean) -> Unit) {
    val context = LocalContext.current
    val app = context.passApp
    val activity = LocalActivity.current as? FragmentActivity
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val reminderDue = remember { app.reminder.due }
    var biometric by remember { mutableStateOf(app.biometric.enabled && !reminderDue) }
    var canReset by remember { mutableStateOf(allowReset && app.biometric.enabled) }
    var resetting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val wrong = stringResource(R.string.wrong_password)
    val damaged = stringResource(R.string.vault_damaged)
    val invalidated = stringResource(R.string.biometric_invalidated)
    val promptTitle = stringResource(R.string.biometric_prompt_title)
    val promptSubtitle = stringResource(R.string.biometric_prompt_subtitle)
    val usePassword = stringResource(R.string.use_master_password)

    val unlock = {
        if (password.isNotEmpty() && !busy) {
            busy = true
            scope.launch {
                when (app.vault.unlock(password)) {
                    UnlockResult.OK -> {
                        password = ""
                        onUnlocked(true)
                    }
                    UnlockResult.WRONG_PASSWORD -> error = wrong
                    else -> error = damaged
                }
                busy = false
            }
        }
    }
    val fingerprint: () -> Unit = fingerprint@{
        if (activity == null || busy) return@fingerprint
        when (val start = app.biometric.unlockCipher(app.vault.vaultId)) {
            is BiometricUnlock.Start.Ready -> scope.launch {
                when (val outcome = authenticate(activity, start.cipher, promptTitle, promptSubtitle, usePassword)) {
                    is BiometricOutcome.Success -> {
                        val key = app.biometric.open(outcome.cipher)
                        if (key == null) {
                            error = damaged
                            return@launch
                        }
                        busy = true
                        val result = try {
                            app.vault.unlockWithKey(key)
                        } finally {
                            key.fill(0)
                        }
                        busy = false
                        if (result == UnlockResult.OK) {
                            onUnlocked(false)
                        } else {
                            app.biometric.disable()
                            biometric = false
                            canReset = false
                            notice = invalidated
                        }
                    }
                    is BiometricOutcome.Failed -> if (outcome.message.isNotEmpty()) notice = outcome.message
                    BiometricOutcome.Cancelled -> Unit
                }
            }
            BiometricUnlock.Start.Invalidated -> {
                biometric = false
                canReset = false
                notice = invalidated
            }
            BiometricUnlock.Start.Off -> {
                biometric = false
                canReset = false
            }
        }
    }
    LaunchedEffect(Unit) {
        if (biometric) {
            delay(250)
            fingerprint()
        }
    }
    if (resetting) {
        androidx.activity.compose.BackHandler { resetting = false }
        LockPage {
            Hero(R.drawable.ic_lock_reset)
            Text(stringResource(R.string.reset_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.reset_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            ResetPasswordForm(
                onReset = { onUnlocked(true) },
                onUnavailable = {
                    biometric = false
                    canReset = false
                },
            )
            TextButton(onClick = { resetting = false }) { Text(stringResource(R.string.back)) }
        }
        return
    }
    LockPage {
        Hero(R.drawable.ic_lock)
        Text(title ?: stringResource(R.string.locked_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (reminderDue && app.biometric.enabled) R.string.locked_reminder else R.string.locked_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        PasswordField(
            value = password,
            onValueChange = {
                password = it
                error = null
            },
            label = stringResource(R.string.master_password),
            isError = error != null,
            supportingText = error,
            onDone = { unlock() },
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = { unlock() }, enabled = password.isNotEmpty() && !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text(stringResource(R.string.unlock))
        }
        if (biometric) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(onClick = fingerprint, enabled = !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                PassIcon(R.drawable.ic_fingerprint, null, Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.unlock_biometric))
            }
        }
        if (canReset) {
            Spacer(Modifier.height(6.dp))
            TextButton(
                onClick = {
                    error = null
                    notice = null
                    resetting = true
                },
                enabled = !busy,
            ) { Text(stringResource(R.string.forgot_password)) }
        }
        notice?.let {
            Spacer(Modifier.height(16.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        }
    }
}

/** The vault file is damaged, or from a newer version: restore a backup, or start over. */
@Composable
fun UnreadableScreen(newer: Boolean) {
    val app = LocalContext.current.passApp
    val restore = rememberRestore()
    var askErase by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LockPage {
        Hero(R.drawable.ic_error)
        Text(stringResource(if (newer) R.string.unreadable_newer_title else R.string.unreadable_title), style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(if (newer) R.string.unreadable_newer_text else R.string.unreadable_text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(28.dp))
        Button(onClick = restore.pick, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.restore_backup)) }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { askErase = true }, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.start_over)) }
    }
    restore.dialogs()
    if (askErase) {
        ConfirmDialog(
            title = stringResource(R.string.start_over_title),
            text = stringResource(R.string.start_over_text),
            confirm = stringResource(R.string.delete),
            danger = true,
            onConfirm = {
                askErase = false
                scope.launch {
                    app.biometric.disable()
                    app.vault.erase()
                }
            },
            onDismiss = { askErase = false },
        )
    }
}

/** Restoring a backup file: pick it, then type the master password it opens with. */
class RestoreFlow(val pick: () -> Unit, val dialogs: @Composable () -> Unit)

@Composable
private fun rememberRestore(): RestoreFlow {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<Pair<Uri, ByteArray>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val notBackup = stringResource(R.string.restore_not_backup)
    val unreadable = stringResource(R.string.file_unreadable)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                } catch (e: IOException) {
                    null
                } catch (e: SecurityException) {
                    null
                }
            }
            when {
                bytes == null -> problem = unreadable
                !VaultFile.isVault(bytes) -> problem = notBackup
                else -> file = uri to bytes
            }
        }
    }
    return remember {
        RestoreFlow(
            pick = { picker.launch(arrayOf("*/*")) },
            dialogs = {
                problem?.let {
                    AlertDialog(
                        onDismissRequest = { problem = null },
                        title = { Text(stringResource(R.string.restore_backup)) },
                        text = { Text(it) },
                        confirmButton = { TextButton(onClick = { problem = null }) { Text(stringResource(R.string.ok)) } },
                    )
                }
                file?.let { (uri, bytes) -> RestorePasswordDialog(uri, bytes, onDone = { file = null }) }
            },
        )
    }
}

@Composable
private fun RestorePasswordDialog(uri: Uri, bytes: ByteArray, onDone: () -> Unit) {
    val app = LocalContext.current.passApp
    var password by remember { mutableStateOf("") }
    var keepBackingUp by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val wrong = stringResource(R.string.wrong_password)
    val damaged = stringResource(R.string.vault_damaged)
    val newer = stringResource(R.string.unreadable_newer_text)
    val restore = {
        if (password.isNotEmpty() && !busy) {
            busy = true
            scope.launch {
                when (app.vault.restoreBackup(bytes, password)) {
                    UnlockResult.OK -> {
                        app.biometric.disable()
                        app.reminder.passwordUsed()
                        if (keepBackingUp) app.backup.turnOn(uri)
                        onDone()
                    }
                    UnlockResult.WRONG_PASSWORD -> error = wrong
                    UnlockResult.NEWER_VERSION -> error = newer
                    else -> error = damaged
                }
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text(stringResource(R.string.restore_backup)) },
        text = {
            Column {
                Text(stringResource(R.string.restore_password_text))
                Spacer(Modifier.height(16.dp))
                PasswordField(
                    value = password,
                    onValueChange = {
                        password = it
                        error = null
                    },
                    label = stringResource(R.string.master_password),
                    isError = error != null,
                    supportingText = error,
                    onDone = { restore() },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = keepBackingUp, onCheckedChange = { keepBackingUp = it })
                    Text(stringResource(R.string.restore_keep_backing_up), style = MaterialTheme.typography.bodyMedium)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { restore() }, enabled = password.isNotEmpty() && !busy) {
                if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(stringResource(R.string.restore))
            }
        },
        dismissButton = { TextButton(onClick = onDone, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}
