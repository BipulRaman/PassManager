package `in`.bipul.passman.ui.settings

import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.backup.BackupProblem
import `in`.bipul.passman.backup.SyncResult
import `in`.bipul.passman.backup.SyncReview
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.kindName
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.UnlockResult
import `in`.bipul.passman.vault.VaultSync
import kotlinx.coroutines.launch

/**
 * What needs the user about the backup file: changes from another phone to review before syncing, a
 * file that no longer opens, another vault's file (to join), or one from a newer app version.
 */
@Composable
fun SyncReviewScreen() {
    val app = LocalAppState.current
    val backup by app.app.backup.states.collectAsState()
    val review by app.app.backup.reviews.collectAsState()
    LaunchedEffect(Unit) { if (review == null) app.app.backup.check(force = true) }
    Scaffold(
        topBar = { BackTopBar(stringResource(R.string.sync_title), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        val current = review
        when {
            current != null -> ChangesReview(current, padding)
            backup.problem == BackupProblem.DAMAGED -> DamagedFile(padding)
            backup.problem == BackupProblem.NEW_PASSWORD -> NewPasswordFile(padding, previous = false)
            backup.problem == BackupProblem.OLD_PASSWORD -> NewPasswordFile(padding, previous = true)
            backup.problem == BackupProblem.OTHER_VAULT -> JoinVault(padding)
            backup.problem == BackupProblem.NEWER_APP -> Explained(padding, R.drawable.ic_warning, R.string.sync_newer_title, R.string.sync_newer_text)
            backup.problem == BackupProblem.NOT_A_BACKUP -> Explained(padding, R.drawable.ic_warning, R.string.sync_not_backup_title, R.string.backup_problem_not_backup, chooseFile = true)
            backup.problem == BackupProblem.CHANGED -> Checking(padding)
            else -> Explained(padding, R.drawable.ic_cloud_done, R.string.sync_up_to_date_title, R.string.sync_up_to_date_text)
        }
    }
}

@Composable
private fun ChangesReview(review: SyncReview, padding: PaddingValues) {
    val app = LocalAppState.current
    val scope = rememberCoroutineScope()
    val a = review.analysis
    val choices = remember(review) { mutableStateMapOf<String, VaultSync.Side>() }
    var adoptKey by remember(review) { mutableStateOf(true) }
    var password by remember(review) { mutableStateOf("") }
    var wrongPassword by remember(review) { mutableStateOf(false) }
    var understood by remember(review) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var askKeep by remember { mutableStateOf(false) }
    val synced = stringResource(if (review.followsPassword) R.string.sync_done_password else R.string.sync_done)
    val syncedRedoFingerprint = stringResource(R.string.sync_done_fingerprint)
    val changedAgain = stringResource(R.string.sync_changed_again)
    val failed = stringResource(R.string.backup_failed)
    val replaced = stringResource(R.string.sync_replaced)
    val needsPassword = review.keyChanged && adoptKey && !review.passwordGiven
    val canSync = !busy && (!a.massRemoval || understood) && (!needsPassword || password.isNotEmpty())
    val incomingTitle = stringResource(R.string.sync_incoming_title, review.writer.ifBlank { stringResource(R.string.sync_other_phone) })
    val incomingText = stringResource(R.string.sync_incoming_text)
    val outgoingTitle = stringResource(R.string.sync_outgoing_title)
    val outgoingText = stringResource(R.string.sync_outgoing_text)

    Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "intro") { Intro(review) }
            if (review.followsPassword) {
                item(key = "reset") {
                    Notice(
                        R.drawable.ic_lock_reset,
                        R.string.sync_follow_password_title,
                        stringResource(R.string.sync_follow_password_text, review.writer.ifBlank { stringResource(R.string.sync_other_phone) }),
                    )
                }
            }
            if (a.rollback) item(key = "rollback") { Notice(R.drawable.ic_warning, R.string.sync_rollback_title, stringResource(R.string.sync_rollback_text), danger = true) }
            if (a.massRemoval) {
                item(key = "mass") {
                    Notice(R.drawable.ic_warning, R.string.sync_mass_title, pluralStringResource(R.plurals.sync_mass_text, a.removals, a.removals, a.activeHere), danger = true) {
                        Row(
                            Modifier.fillMaxWidth().selectable(selected = understood, role = Role.Checkbox, onClick = { understood = !understood }),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = understood, onCheckedChange = null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.sync_mass_confirm), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
            if (!a.hasBase) item(key = "first") { Notice(R.drawable.ic_info, R.string.sync_first_title, stringResource(R.string.sync_first_text)) }
            if (review.keyChanged) {
                item(key = "key") {
                    KeyChoice(
                        writer = review.writer,
                        askPassword = !review.passwordGiven,
                        adopt = adoptKey,
                        onAdopt = {
                            adoptKey = it
                            wrongPassword = false
                        },
                        password = password,
                        onPassword = {
                            password = it
                            wrongPassword = false
                        },
                        wrong = wrongPassword,
                    )
                }
            }
            val fromOther = a.incoming.size + (if (a.orderChanged) 1 else 0) + (if (a.neverSaveChanged) 1 else 0)
            if (fromOther > 0) {
                section(key = "in", title = incomingTitle, subtitle = incomingText, changes = a.incoming) {
                    if (a.orderChanged) item(key = "in-order") { NoteRow(R.drawable.ic_swap_vert, stringResource(R.string.sync_order_changed)) }
                    if (a.neverSaveChanged) item(key = "in-never") { NoteRow(R.drawable.ic_block, stringResource(R.string.sync_never_save_changed)) }
                }
            }
            if (a.conflicts.isNotEmpty()) {
                item(key = "both-title") {
                    SectionHeading(stringResource(R.string.sync_both_title), stringResource(R.string.sync_both_text))
                }
                items(a.conflicts, key = { "both-" + it.id }) { c ->
                    ConflictCard(c, choices[c.id] ?: c.suggested, review.writer) { choices[c.id] = it }
                }
            }
            if (a.outgoing.isNotEmpty()) {
                section(key = "out", title = outgoingTitle, subtitle = outgoingText, changes = a.outgoing)
            }
        }
        Surface(tonalElevation = 3.dp) {
            Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        busy = true
                        scope.launch {
                            when (app.app.backup.applySync(choices.toMap(), adoptKey, password.takeIf { needsPassword })) {
                                SyncResult.DONE -> {
                                    if (review.passwordGiven && adoptKey && app.app.biometric.enabled) {
                                        // The vault has the other phone's new key: the fingerprint copy of the old one opens nothing.
                                        app.app.biometric.disable()
                                        app.say(syncedRedoFingerprint)
                                    } else {
                                        app.say(synced)
                                    }
                                    app.nav.pop()
                                }
                                SyncResult.WRONG_PASSWORD -> wrongPassword = true
                                SyncResult.FILE_CHANGED -> app.say(changedAgain)
                                SyncResult.FAILED -> app.say(failed)
                            }
                            busy = false
                        }
                    },
                    enabled = canSync,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        PassIcon(R.drawable.ic_sync, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.sync_apply))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { askKeep = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.sync_keep_this_phone), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { app.nav.pop() }, enabled = !busy) { Text(stringResource(R.string.sync_not_now)) }
                }
            }
        }
    }
    if (askKeep) {
        ConfirmDialog(
            title = stringResource(R.string.sync_keep_this_phone),
            text = stringResource(R.string.sync_keep_text),
            confirm = stringResource(R.string.sync_keep_confirm),
            danger = true,
            onConfirm = {
                askKeep = false
                busy = true
                scope.launch {
                    app.say(if (app.app.backup.keepThisPhone()) replaced else failed)
                    busy = false
                    app.nav.pop()
                }
            },
            onDismiss = { askKeep = false },
        )
    }
}

/** A titled list of changes, with any extra rows ([more]) after them. */
private fun LazyListScope.section(key: String, title: String, subtitle: String, changes: List<VaultSync.Change>, more: LazyListScope.() -> Unit = {}) {
    item(key = "$key-title") { SectionHeading(title, subtitle, changes) }
    items(changes, key = { "$key-" + it.id }) { ChangeRow(it) }
    more()
}

@Composable
private fun Intro(review: SyncReview) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PassIcon(R.drawable.ic_sync, null, Modifier.size(28.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                Spacer(Modifier.width(12.dp))
                Text(stringResource(R.string.sync_intro_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            }
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.sync_intro_text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSecondaryContainer)
            if (review.writer.isNotBlank() && review.written > 0) {
                Spacer(Modifier.height(8.dp))
                Text(
                    stringResource(R.string.sync_last_saved_by, review.writer, relative(review.written)),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
private fun Notice(@DrawableRes icon: Int, title: Int, text: String, danger: Boolean = false, extra: @Composable () -> Unit = {}) {
    val container = if (danger) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh
    val content = if (danger) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = container, contentColor = content)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PassIcon(icon, null, Modifier.size(22.dp), tint = content)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.height(6.dp))
            Text(text, style = MaterialTheme.typography.bodyMedium)
            extra()
        }
    }
}

@Composable
private fun KeyChoice(writer: String, askPassword: Boolean, adopt: Boolean, onAdopt: (Boolean) -> Unit, password: String, onPassword: (String) -> Unit, wrong: Boolean) {
    Card(shape = RoundedCornerShape(20.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PassIcon(R.drawable.ic_lock_reset, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(10.dp))
                Text(stringResource(R.string.sync_key_title), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.sync_key_text, writer.ifBlank { stringResource(R.string.sync_other_phone) }),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
            Choice(adopt, stringResource(R.string.sync_key_adopt), stringResource(if (askPassword) R.string.sync_key_adopt_text else R.string.sync_key_adopt_given)) { onAdopt(true) }
            if (adopt && askPassword) {
                PasswordField(
                    value = password,
                    onValueChange = onPassword,
                    label = stringResource(R.string.sync_key_password),
                    isError = wrong,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
                )
                if (wrong) {
                    Text(stringResource(R.string.sync_key_wrong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 12.dp))
                }
            }
            Choice(!adopt, stringResource(R.string.sync_key_keep), stringResource(R.string.sync_key_keep_text)) { onAdopt(false) }
        }
    }
}

@Composable
private fun Choice(selected: Boolean, title: String, detail: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, modifier = Modifier.padding(horizontal = 8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun SectionHeading(title: String, subtitle: String, changes: List<VaultSync.Change> = emptyList()) {
    Column(Modifier.padding(top = 8.dp, start = 4.dp, end = 4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val counts = VaultSync.ChangeType.entries.mapNotNull { type ->
            val n = changes.count { it.type == type }
            if (n == 0) null else pluralStringResource(countLabel(type), n, n)
        }
        if (counts.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(counts.joinToString(" · "), style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ChangeRow(change: VaultSync.Change) {
    val item = change.item
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ItemTile(item, 40.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    listOf(kindName(item.type, item.kind), changeText(change)).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = changeColor(change.type),
                )
            }
        }
    }
}

@Composable
private fun NoteRow(@DrawableRes icon: Int, text: String) {
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            PassIcon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun ConflictCard(c: VaultSync.Conflict, side: VaultSync.Side, writer: String, onChoose: (VaultSync.Side) -> Unit) {
    val item = c.item
    val differs = if (c.local != null && c.remote != null) VaultSync.fields(c.local, c.remote) else emptySet()
    Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ItemTile(item, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val line = buildList {
                        add(kindName(item.type, item.kind))
                        if (differs.isNotEmpty()) add(stringResource(R.string.sync_differs, fieldList(differs)))
                    }.joinToString(" · ")
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Choice(side == VaultSync.Side.THIS_PHONE, stringResource(R.string.sync_keep_mine), versionText(c.local)) { onChoose(VaultSync.Side.THIS_PHONE) }
            Choice(
                side == VaultSync.Side.OTHER,
                stringResource(R.string.sync_keep_theirs, writer.ifBlank { stringResource(R.string.sync_other_phone) }),
                versionText(c.remote),
            ) { onChoose(VaultSync.Side.OTHER) }
        }
    }
}

@Composable
private fun versionText(item: Item?): String = when {
    item == null -> stringResource(R.string.sync_version_deleted)
    item.inTrash -> stringResource(R.string.sync_version_trash, relative(item.updated))
    item.updated > 0 -> stringResource(R.string.sync_version_edited, relative(item.updated))
    else -> ""
}

/**
 * The backup file is sealed with another master password: the other phone's new one, or (with
 * [previous]) this phone's previous one, as the other phone saved changes before this phone's change.
 * Opened with that password, its changes are reviewed like any others.
 */
@Composable
private fun NewPasswordFile(padding: PaddingValues, previous: Boolean) {
    val app = LocalAppState.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var askKeep by remember { mutableStateOf(false) }
    val replaced = stringResource(R.string.sync_replaced)
    val failed = stringResource(R.string.backup_failed)
    Explained(
        padding,
        R.drawable.ic_lock_reset,
        if (previous) R.string.sync_old_password_title else R.string.sync_new_password_title,
        if (previous) R.string.sync_old_password_text else R.string.sync_new_password_text,
    ) {
        PasswordField(
            value = password,
            onValueChange = {
                password = it
                wrong = false
            },
            label = stringResource(if (previous) R.string.sync_old_password_field else R.string.sync_key_password),
            isError = wrong,
        )
        if (wrong) Text(stringResource(R.string.sync_key_wrong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Button(
            onClick = {
                busy = true
                scope.launch {
                    if (app.app.backup.openChanged(password) == UnlockResult.WRONG_PASSWORD) wrong = true
                    password = ""
                    busy = false
                }
            },
            enabled = password.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text(stringResource(R.string.sync_new_password_open))
        }
        OutlinedButton(onClick = { askKeep = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_keep_this_phone)) }
    }
    if (askKeep) {
        ConfirmDialog(
            title = stringResource(R.string.sync_keep_this_phone),
            text = stringResource(R.string.sync_keep_text),
            confirm = stringResource(R.string.sync_keep_confirm),
            danger = true,
            onConfirm = {
                askKeep = false
                scope.launch {
                    app.say(if (app.app.backup.keepThisPhone()) replaced else failed)
                    app.nav.pop()
                }
            },
            onDismiss = { askKeep = false },
        )
    }
}

@Composable
private fun DamagedFile(padding: PaddingValues) {
    val app = LocalAppState.current
    val scope = rememberCoroutineScope()
    var ask by remember { mutableStateOf(false) }
    val replaced = stringResource(R.string.sync_replaced)
    val failed = stringResource(R.string.backup_failed)
    Explained(padding, R.drawable.ic_warning, R.string.sync_damaged_title, R.string.sync_damaged_text, chooseFile = true) {
        Button(onClick = { ask = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.sync_replace_damaged)) }
    }
    if (ask) {
        ConfirmDialog(
            title = stringResource(R.string.sync_replace_damaged),
            text = stringResource(R.string.sync_replace_damaged_text),
            confirm = stringResource(R.string.sync_keep_confirm),
            danger = true,
            onConfirm = {
                ask = false
                scope.launch {
                    app.say(if (app.app.backup.keepThisPhone()) replaced else failed)
                    app.nav.pop()
                }
            },
            onDismiss = { ask = false },
        )
    }
}

@Composable
private fun JoinVault(padding: PaddingValues) {
    val app = LocalAppState.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val joined = stringResource(R.string.sync_joined)
    val failed = stringResource(R.string.sync_join_failed)
    Explained(padding, R.drawable.ic_sync, R.string.sync_other_title, R.string.sync_other_text, chooseFile = true) {
        PasswordField(
            value = password,
            onValueChange = {
                password = it
                wrong = false
            },
            label = stringResource(R.string.sync_join_password),
            isError = wrong,
        )
        if (wrong) Text(stringResource(R.string.sync_key_wrong), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        Text(stringResource(R.string.sync_join_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Button(
            onClick = {
                busy = true
                scope.launch {
                    when (app.app.backup.join(password)) {
                        UnlockResult.OK -> {
                            // The vault key is the joined vault's now: the fingerprint copy of the old one is useless.
                            app.app.biometric.disable()
                            app.say(joined)
                            app.nav.pop()
                        }
                        UnlockResult.WRONG_PASSWORD -> wrong = true
                        else -> app.say(failed)
                    }
                    busy = false
                }
            },
            enabled = password.isNotEmpty() && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary) else Text(stringResource(R.string.sync_join))
        }
    }
}

@Composable
private fun Checking(padding: PaddingValues) {
    Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator()
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.sync_checking), style = MaterialTheme.typography.bodyLarge)
    }
}

/** A short explanation with an icon, any [actions], and (with [chooseFile]) a way to pick another backup file. */
@Composable
private fun Explained(
    padding: PaddingValues,
    @DrawableRes icon: Int,
    title: Int,
    text: Int,
    chooseFile: Boolean = false,
    actions: @Composable () -> Unit = {},
) {
    val app = LocalAppState.current
    Column(
        Modifier.fillMaxSize().padding(padding).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PassIcon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
        Text(stringResource(title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(4.dp))
        actions()
        if (chooseFile) {
            OutlinedButton(onClick = { app.nav.replace(Screen.Backup) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.backup_change)) }
        }
    }
}

/** The banner on the Vault tab when the backup file needs the user (changes to review, damage, another vault…). */
@Composable
fun BackupAlert(modifier: Modifier = Modifier) {
    val app = LocalAppState.current
    val backup by app.app.backup.states.collectAsState()
    val review by app.app.backup.reviews.collectAsState()
    val from = backup.passwordFrom
    if (backup.problem == null && from != null) {
        PasswordTakenNotice(from, modifier)
        return
    }
    val (title, text) = when (backup.problem) {
        BackupProblem.CHANGED -> {
            val r = review ?: return
            val n = r.analysis.incoming.size + r.analysis.conflicts.size + (if (r.keyChanged || r.followsPassword) 1 else 0)
            stringResource(R.string.alert_changed_title, r.writer.ifBlank { stringResource(R.string.sync_other_phone) }) to
                pluralStringResource(R.plurals.alert_changed_text, n, n)
        }
        BackupProblem.DAMAGED -> stringResource(R.string.sync_damaged_title) to stringResource(R.string.alert_damaged_text)
        BackupProblem.OTHER_VAULT -> stringResource(R.string.sync_other_title) to stringResource(R.string.alert_other_text)
        BackupProblem.NEWER_APP -> stringResource(R.string.sync_newer_title) to stringResource(R.string.alert_newer_text)
        BackupProblem.NEW_PASSWORD -> stringResource(R.string.sync_new_password_title) to stringResource(R.string.alert_new_password_text)
        BackupProblem.OLD_PASSWORD -> stringResource(R.string.sync_old_password_title) to stringResource(R.string.alert_old_password_text)
        else -> return
    }
    val danger = backup.problem == BackupProblem.DAMAGED
    Card(
        onClick = { app.nav.push(Screen.SyncReview) },
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (danger) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = if (danger) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
        ),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PassIcon(if (danger) R.drawable.ic_warning else R.drawable.ic_sync, null, Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(text, style = MaterialTheme.typography.bodySmall)
            }
            Text(stringResource(R.string.sync_review), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 8.dp))
        }
    }
}

/** Shown on the Vault tab until dismissed: syncing switched this phone to the master password reset on [from]. */
@Composable
private fun PasswordTakenNotice(from: String, modifier: Modifier) {
    val app = LocalAppState.current
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ),
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PassIcon(R.drawable.ic_lock_reset, null, Modifier.size(24.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.sync_follow_password_title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(R.string.alert_password_taken_text, from.ifBlank { stringResource(R.string.sync_other_phone) }),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            IconButton(onClick = { app.app.backup.passwordNoticeSeen() }) { PassIcon(R.drawable.ic_close, stringResource(R.string.cd_close)) }
        }
    }
}

@Composable
private fun changeText(change: VaultSync.Change): String = when (change.type) {
    VaultSync.ChangeType.ADDED -> stringResource(R.string.sync_added)
    VaultSync.ChangeType.EDITED -> if (change.fields.isEmpty()) stringResource(R.string.sync_edited) else stringResource(R.string.sync_edited_fields, fieldList(change.fields))
    VaultSync.ChangeType.TRASHED -> stringResource(R.string.sync_trashed)
    VaultSync.ChangeType.RESTORED -> stringResource(R.string.sync_restored)
    VaultSync.ChangeType.DELETED -> stringResource(R.string.sync_deleted)
}

@Composable
private fun changeColor(type: VaultSync.ChangeType): Color = when (type) {
    VaultSync.ChangeType.ADDED, VaultSync.ChangeType.RESTORED -> Depth.Success
    VaultSync.ChangeType.TRASHED, VaultSync.ChangeType.DELETED -> MaterialTheme.colorScheme.error
    VaultSync.ChangeType.EDITED -> MaterialTheme.colorScheme.onSurfaceVariant
}

private fun countLabel(type: VaultSync.ChangeType) = when (type) {
    VaultSync.ChangeType.ADDED -> R.plurals.sync_count_added
    VaultSync.ChangeType.EDITED -> R.plurals.sync_count_edited
    VaultSync.ChangeType.TRASHED -> R.plurals.sync_count_trashed
    VaultSync.ChangeType.RESTORED -> R.plurals.sync_count_restored
    VaultSync.ChangeType.DELETED -> R.plurals.sync_count_deleted
}

@Composable
private fun fieldList(fields: Set<VaultSync.Field>): String = fields.map { stringResource(fieldLabel(it)) }.joinToString(", ")

private fun fieldLabel(f: VaultSync.Field) = when (f) {
    VaultSync.Field.NAME -> R.string.sync_field_name
    VaultSync.Field.USERNAME -> R.string.sync_field_username
    VaultSync.Field.PASSWORD -> R.string.sync_field_password
    VaultSync.Field.CODE -> R.string.sync_field_code
    VaultSync.Field.PASSKEY -> R.string.sync_field_passkey
    VaultSync.Field.WEBSITES -> R.string.sync_field_websites
    VaultSync.Field.NOTES -> R.string.sync_field_notes
    VaultSync.Field.FOLDER -> R.string.sync_field_folder
    VaultSync.Field.FAVORITE -> R.string.sync_field_favorite
    VaultSync.Field.FIELDS -> R.string.sync_field_fields
    VaultSync.Field.CARD -> R.string.sync_field_card
    VaultSync.Field.IDENTITY -> R.string.sync_field_identity
}

private fun relative(time: Long): String =
    DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS).toString()
