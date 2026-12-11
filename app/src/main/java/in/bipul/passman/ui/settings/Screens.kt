package `in`.bipul.passman.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.BuildConfig
import `in`.bipul.passman.R
import `in`.bipul.passman.backup.BackupProblem
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.StrengthMeterBar
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.lock.MIN_MASTER_PASSWORD
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.ui.vault.ItemRow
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
    val scope = rememberCoroutineScope()
    val cannotWrite = stringResource(R.string.backup_cannot_write)
    val savedNow = stringResource(R.string.backup_saved)
    val failed = stringResource(R.string.backup_failed)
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
                                        BackupProblem.OTHER_VAULT -> R.string.backup_problem_other_vault
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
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
            Text(stringResource(R.string.backup_tip), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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

@Composable
fun TrashScreen(state: VaultState.Open) {
    val app = LocalAppState.current
    var askEmpty by remember { mutableStateOf(false) }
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) { ItemRow(item, trailingCopy = false) }
                    IconButton(onClick = { app.launch { app.vault.restore(setOf(item.id)) } }) {
                        PassIcon(R.drawable.ic_restore, stringResource(R.string.restore), tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }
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
    val valid = current.isNotEmpty() && new.length >= MIN_MASTER_PASSWORD && new == confirm && !strength.common
    val change = {
        busy = true
        scope.launch {
            if (app.vault.changePassword(current, new)) {
                app.app.reminder.passwordUsed()
                app.say(changed)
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
