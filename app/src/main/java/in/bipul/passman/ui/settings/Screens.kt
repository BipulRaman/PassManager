package `in`.bipul.passman.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.BuildConfig
import `in`.bipul.passman.R
import `in`.bipul.passman.backup.BackupProblem
import `in`.bipul.passman.formats.ImportSource
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.StrengthMeterBar
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.components.kindName
import `in`.bipul.passman.ui.lock.MIN_MASTER_PASSWORD
import `in`.bipul.passman.ui.lock.ResetPasswordForm
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.ui.transfer.TransferDialogs
import `in`.bipul.passman.ui.transfer.rememberTransfer
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.UnlockResult
import `in`.bipul.passman.vault.Vault
import `in`.bipul.passman.vault.VaultFile
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

@Composable
fun BackupScreen() {
    val app = LocalAppState.current
    val backup by app.app.backup.states.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var askOff by remember { mutableStateOf(false) }
    var askUndo by remember { mutableStateOf(false) }
    var undoPassword by remember { mutableStateOf("") }
    var undoWrong by remember { mutableStateOf(false) }
    val transfer = rememberTransfer { (app.vault.current as? VaultState.Open)?.contents?.items.orEmpty() }
    val scope = rememberCoroutineScope()
    val cannotWrite = stringResource(R.string.backup_cannot_write)
    val savedNow = stringResource(R.string.backup_saved)
    val failed = stringResource(R.string.backup_failed)
    val undone = stringResource(R.string.sync_undone)
    val undoExpired = stringResource(R.string.sync_undo_expired)
    val cannotOpenCopy = stringResource(R.string.sync_replaced_unreadable)
    val turnOn: (android.net.Uri?) -> Unit = { uri ->
        if (uri != null && !app.app.backup.turnOn(uri)) app.say(cannotWrite)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VaultFile.MIME_TYPE), turnOn)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), turnOn)
    val choose = {
        app.app.autoLock.allowLeaving()
        create.launch(VaultFile.FILE_NAME)
    }
    val existing = {
        app.app.autoLock.allowLeaving()
        open.launch(arrayOf("*/*"))
    }
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.backup_title), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tile(if (backup.on && backup.problem == null) Depth.Success else MaterialTheme.colorScheme.primary, 56.dp) {
                    PassIcon(if (backup.on && backup.problem == null) R.drawable.ic_cloud_done else R.drawable.ic_backup, null, Modifier.size(30.dp), tint = Color.White)
                }
                Spacer(Modifier.width(16.dp))
                Text(stringResource(R.string.backup_text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            }
            Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!backup.on) {
                        Text(stringResource(R.string.backup_off), style = MaterialTheme.typography.titleMedium)
                        Text(stringResource(R.string.backup_off_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = choose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_choose)) }
                        OutlinedButton(onClick = existing, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_existing)) }
                    } else {
                        Text(backup.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (backup.app.isNotEmpty()) stringResource(R.string.backup_in_app, backup.app) else stringResource(R.string.backup_on_phone),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                        val problem = backup.problem
                        if (problem != null) {
                            Text(
                                stringResource(
                                    when (problem) {
                                        BackupProblem.UNREACHABLE -> R.string.backup_problem_unreachable
                                        BackupProblem.NOT_A_BACKUP -> R.string.backup_problem_not_backup
                                        BackupProblem.OTHER_VAULT -> R.string.alert_other_text
                                        BackupProblem.CHANGED -> R.string.backup_problem_changed
                                        BackupProblem.DAMAGED -> R.string.alert_damaged_text
                                        BackupProblem.NEWER_APP -> R.string.alert_newer_text
                                        BackupProblem.NEW_PASSWORD -> R.string.alert_new_password_text
                                        BackupProblem.OLD_PASSWORD -> R.string.alert_old_password_text
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (problem != BackupProblem.UNREACHABLE) {
                                FilledTonalButton(onClick = { app.nav.push(Screen.SyncReview) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.sync_review))
                                }
                            }
                        } else if (backup.lastSaved > 0) {
                            Text(stringResource(R.string.backup_last, format.format(Date(backup.lastSaved))), style = MaterialTheme.typography.bodyMedium, color = Depth.Success)
                        } else {
                            Text(stringResource(R.string.backup_waiting), style = MaterialTheme.typography.bodyMedium)
                        }
                        Spacer(Modifier.height(4.dp))
                        Button(
                            onClick = {
                                busy = true
                                scope.launch {
                                    app.say(if (app.app.backup.backUp()) savedNow else failed)
                                    busy = false
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text(stringResource(R.string.backup_now))
                        }
                        OutlinedButton(onClick = choose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_change)) }
                        TextButton(onClick = { askOff = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_turn_off)) }
                    }
                }
            }
            if (backup.undoAt > 0) {
                SafetyCard(
                    icon = R.drawable.ic_undo,
                    title = stringResource(R.string.sync_undo_title),
                    text = stringResource(R.string.sync_undo_text, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(backup.undoAt))),
                    action = stringResource(R.string.sync_undo),
                ) {
                    undoPassword = ""
                    undoWrong = false
                    askUndo = true
                }
            }
            if (backup.replacedAt > 0) {
                SafetyCard(
                    icon = R.drawable.ic_backup,
                    title = stringResource(R.string.sync_replaced_title),
                    text = stringResource(R.string.sync_replaced_text, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(backup.replacedAt))),
                    action = stringResource(R.string.sync_replaced_import),
                    secondary = stringResource(R.string.sync_replaced_delete),
                    onSecondary = { app.app.backup.discardReplaced() },
                ) {
                    val items = app.app.backup.replacedEntries()
                    if (items == null) app.say(cannotOpenCopy) else transfer.show(ImportSource.PASSMANAGER, items, null)
                }
            }
            Text(stringResource(R.string.backup_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.backup_sync_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    TransferDialogs(transfer)
    if (askUndo) {
        val needsPassword = remember { app.app.backup.undoNeedsPassword() }
        AlertDialog(
            onDismissRequest = { askUndo = false },
            icon = { PassIcon(R.drawable.ic_undo, null) },
            title = { Text(stringResource(R.string.sync_undo_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(if (needsPassword) R.string.sync_undo_join_text else R.string.sync_undo_confirm_text))
                    if (needsPassword) {
                        PasswordField(
                            value = undoPassword,
                            onValueChange = {
                                undoPassword = it
                                undoWrong = false
                            },
                            label = stringResource(R.string.sync_undo_password),
                            isError = undoWrong,
                        )
                        if (undoWrong) Text(stringResource(R.string.sync_key_wrong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !needsPassword || undoPassword.isNotEmpty(),
                    onClick = {
                        scope.launch {
                            when (app.app.backup.undoLastSync(undoPassword.takeIf { needsPassword })) {
                                UnlockResult.OK -> {
                                    if (needsPassword) app.app.biometric.disable()
                                    askUndo = false
                                    app.say(undone)
                                }
                                UnlockResult.WRONG_PASSWORD -> undoWrong = true
                                else -> {
                                    askUndo = false
                                    app.say(undoExpired)
                                }
                            }
                        }
                    },
                ) { Text(stringResource(R.string.sync_undo)) }
            },
            dismissButton = { TextButton(onClick = { askUndo = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (askOff) {
        ConfirmDialog(
            title = stringResource(R.string.backup_turn_off),
            text = stringResource(R.string.backup_turn_off_text),
            confirm = stringResource(R.string.turn_off),
            onConfirm = {
                askOff = false
                app.app.backup.turnOff()
            },
            onDismiss = { askOff = false },
        )
    }
}

/** A recovery option on the Backup screen (undo a sync, or get entries back from a replaced file). */
@Composable
private fun SafetyCard(
    icon: Int,
    title: String,
    text: String,
    action: String,
    secondary: String? = null,
    onSecondary: () -> Unit = {},
    onAction: () -> Unit,
) {
    Card(shape = RoundedCornerShape(24.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PassIcon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onAction) { Text(action) }
                if (secondary != null) TextButton(onClick = onSecondary) { Text(secondary) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(state: VaultState.Open) {
    val app = LocalAppState.current
    var askEmpty by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }
    var askDelete by remember { mutableStateOf<Item?>(null) }
    val restoredMsg = stringResource(R.string.restored)
    val now = remember(state.revision) { System.currentTimeMillis() }
    fun restore(item: Item) {
        app.launch { app.vault.restore(setOf(item.id)) }
        app.say(restoredMsg.format(item.name))
    }
    Scaffold(
        topBar = {
            BackTopBar(stringResource(R.string.trash), onBack = { app.nav.pop() }) {
                if (state.trash.isNotEmpty()) TextButton(onClick = { askEmpty = true }) { Text(stringResource(R.string.empty_trash)) }
            }
        },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        if (state.trash.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding), verticalArrangement = Arrangement.Center) {
                EmptyState(R.drawable.ic_delete, stringResource(R.string.trash_empty_title), stringResource(R.string.trash_empty_text, Vault.TRASH_DAYS))
            }
            return@Scaffold
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 24.dp)) {
            item {
                Text(
                    stringResource(R.string.trash_text, Vault.TRASH_DAYS),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
            }
            items(state.trash, key = { it.id }) { item ->
                Row(
                    Modifier.fillMaxWidth().clickable { chosen = item.id }.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ItemTile(item)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            deletedLine(item, now),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    FilledTonalButton(onClick = { restore(item) }, contentPadding = PaddingValues(horizontal = 12.dp)) {
                        PassIcon(R.drawable.ic_undo, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.restore))
                    }
                }
            }
        }
    }
    state.trash.firstOrNull { it.id == chosen }?.let { item ->
        ModalBottomSheet(onDismissRequest = { chosen = null }) {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ItemTile(item, 52.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(item.name, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(kindName(item.type, item.kind), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(deletedLine(item, now), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        chosen = null
                        restore(item)
                    }, modifier = Modifier.weight(1f)) {
                        PassIcon(R.drawable.ic_undo, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.restore))
                    }
                    OutlinedButton(
                        onClick = {
                            chosen = null
                            askDelete = item
                        },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                    ) {
                        PassIcon(R.drawable.ic_delete_forever, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.delete_forever))
                    }
                }
                TextButton(
                    onClick = {
                        chosen = null
                        app.nav.push(Screen.Details(item.id))
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp),
                ) { Text(stringResource(R.string.trash_view_details)) }
            }
        }
    }
    askDelete?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.delete_forever_title),
            text = stringResource(R.string.delete_forever_text, item.name),
            confirm = stringResource(R.string.delete_forever),
            danger = true,
            onConfirm = {
                askDelete = null
                app.launch { app.vault.deleteForever(setOf(item.id)) }
            },
            onDismiss = { askDelete = null },
        )
    }
    if (askEmpty) {
        ConfirmDialog(
            title = stringResource(R.string.empty_trash),
            text = stringResource(R.string.empty_trash_text),
            confirm = stringResource(R.string.delete),
            danger = true,
            onConfirm = {
                askEmpty = false
                app.launch { app.vault.emptyTrash() }
            },
            onDismiss = { askEmpty = false },
        )
    }
}

/** "Password · deleted 2 days ago · gone in 28 days". */
@Composable
private fun deletedLine(item: Item, now: Long): String {
    val day = DateUtils.DAY_IN_MILLIS
    val daysLeft = (Vault.TRASH_DAYS - ((now - item.deleted).coerceAtLeast(0) / day).toInt()).coerceAtLeast(1)
    val ago = DateUtils.getRelativeTimeSpanString(item.deleted, now, DateUtils.MINUTE_IN_MILLIS).toString()
    return listOf(
        kindName(item.type, item.kind),
        stringResource(R.string.trash_deleted_when, ago),
        pluralStringResource(R.plurals.trash_days_left, daysLeft, daysLeft),
    ).joinToString(" · ")
}

@Composable
fun ChangePasswordScreen() {
    val app = LocalAppState.current
    val context = LocalContext.current
    val meter = remember { StrengthMeter.get(context) }
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var askWeak by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val strength = remember(new) { meter.estimate(new) }
    val changed = stringResource(R.string.password_changed)
    val changedRedoFingerprint = stringResource(R.string.password_changed_fingerprint)
    val valid = current.isNotEmpty() && new.length >= MIN_MASTER_PASSWORD && new == confirm && !strength.common
    val canReset = remember { app.app.biometric.enabled }
    val change = {
        busy = true
        scope.launch {
            val hadFingerprint = app.app.biometric.enabled
            if (app.vault.changePassword(current, new)) {
                // The vault has a new key: the fingerprint copy of the old one opens nothing any more.
                if (hadFingerprint) app.app.biometric.disable()
                app.app.reminder.passwordUsed()
                app.say(if (hadFingerprint) changedRedoFingerprint else changed)
                app.nav.pop()
            } else {
                wrong = true
            }
            busy = false
        }
        Unit
    }
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.change_password), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.change_password_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PasswordField(
                value = current,
                onValueChange = {
                    current = it
                    wrong = false
                },
                label = stringResource(R.string.current_password),
                isError = wrong,
                supportingText = if (wrong) stringResource(R.string.wrong_password) else null,
            )
            if (canReset) {
                TextButton(onClick = { app.nav.push(Screen.ResetPassword) }, enabled = !busy) { Text(stringResource(R.string.forgot_current_password)) }
            }
            PasswordField(
                value = new,
                onValueChange = { new = it },
                label = stringResource(R.string.new_password),
                isError = new.isNotEmpty() && (new.length < MIN_MASTER_PASSWORD || strength.common),
                supportingText = if (new.isNotEmpty() && new.length < MIN_MASTER_PASSWORD) stringResource(R.string.create_too_short, MIN_MASTER_PASSWORD) else null,
            )
            if (new.isNotEmpty()) StrengthMeterBar(strength, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
            PasswordField(
                value = confirm,
                onValueChange = { confirm = it },
                label = stringResource(R.string.confirm_password),
                isError = confirm.isNotEmpty() && confirm != new,
                supportingText = if (confirm.isNotEmpty() && confirm != new) stringResource(R.string.passwords_differ) else null,
            )
            Text(stringResource(R.string.change_password_backup_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(onClick = { if (strength.weak) askWeak = true else change() }, enabled = valid && !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text(stringResource(R.string.change_password))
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
                change()
            },
            onDismiss = { askWeak = false },
        )
    }
}

/** Change master password → "Forgot it?": a new one, proven with the screen lock and a fingerprint. */
@Composable
fun ResetPasswordScreen() {
    val app = LocalAppState.current
    val done = stringResource(R.string.password_reset_done)
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.reset_title), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.reset_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            ResetPasswordForm(
                onReset = {
                    app.say(done)
                    // Back past Change master password too: there's nothing left to change there.
                    app.nav.pop()
                    app.nav.pop()
                },
                onUnavailable = {},
            )
        }
    }
}

@Composable
fun AboutScreen() {
    val app = LocalAppState.current
    Scaffold(topBar = { BackTopBar(stringResource(R.string.about_title), onBack = { app.nav.pop() }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Tile(MaterialTheme.colorScheme.primary, 80.dp) { PassIcon(R.drawable.ic_shield_lock, null, Modifier.size(42.dp), tint = Color.White) }
            Spacer(Modifier.height(12.dp))
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.about_text), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            SectionTitle(stringResource(R.string.about_security), Modifier.fillMaxWidth())
            Text(stringResource(R.string.about_security_text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
            SectionTitle(stringResource(R.string.about_licences), Modifier.fillMaxWidth())
            Text(stringResource(R.string.about_licences_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(32.dp))
        }
    }
}
