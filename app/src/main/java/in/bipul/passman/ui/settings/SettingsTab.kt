package `in`.bipul.passman.ui.settings

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.BuildConfig
import `in`.bipul.passman.R
import `in`.bipul.passman.backup.BackupProblem
import `in`.bipul.passman.backup.BackupState
import `in`.bipul.passman.data.AutoLock
import `in`.bipul.passman.data.ClipboardClear
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.data.ThemeMode
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.ChoiceDialog
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.MasterPasswordDialog
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.TabHeader
import `in`.bipul.passman.ui.transfer.Transfer
import `in`.bipul.passman.vault.VaultState
import java.text.DateFormat
import java.util.Date

private enum class SettingsDialog { AUTO_LOCK, CLIPBOARD, THEME, DELETE, DELETE_CONFIRM }

@Composable
fun SettingsTab(state: VaultState.Open, prefs: Preferences, transfer: Transfer) {
    val app = LocalAppState.current
    val autofill = rememberAutofillStatus()
    val passkeys = rememberPasskeyStatus()
    val exchange = rememberExchange(transfer)
    val biometric = rememberBiometricSetup()
    val backup by app.app.backup.states.collectAsState()
    var dialog by remember { mutableStateOf<SettingsDialog?>(null) }
    Column(Modifier.fillMaxSize()) {
        TabHeader(stringResource(R.string.tab_settings))
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            // Deleted items first: the place people look for when something went missing.
            Group(Modifier.padding(top = 8.dp)) {
                Setting(R.drawable.ic_delete, stringResource(R.string.trash), pluralStringResource(R.plurals.trash_count, state.trash.size, state.trash.size)) { app.nav.push(Screen.Trash) }
            }

            // Unlocking and locking the vault.
            SectionTitle(stringResource(R.string.settings_security))
            Group {
                Setting(
                    icon = R.drawable.ic_fingerprint,
                    title = stringResource(R.string.setting_biometric),
                    subtitle = stringResource(
                        when (biometric.availability) {
                            BiometricUnlock.Availability.READY -> R.string.setting_biometric_text
                            BiometricUnlock.Availability.NOT_ENROLLED -> R.string.setting_biometric_none
                            BiometricUnlock.Availability.UNAVAILABLE -> R.string.setting_biometric_unavailable
                        },
                    ),
                    enabled = biometric.availability == BiometricUnlock.Availability.READY || biometric.enabled,
                    checked = biometric.enabled,
                    onClick = { if (biometric.enabled) biometric.turnOff() else biometric.turnOn() },
                )
                Setting(R.drawable.ic_timer, stringResource(R.string.setting_auto_lock), autoLockLabel(prefs.autoLock)) { dialog = SettingsDialog.AUTO_LOCK }
                Setting(R.drawable.ic_lock_reset, stringResource(R.string.change_password), stringResource(R.string.change_password_text)) { app.nav.push(Screen.ChangePassword) }
                Setting(R.drawable.ic_lock, stringResource(R.string.lock_now), null) { app.vault.lock() }
            }

            // What other apps and people can see of PassManager.
            SectionTitle(stringResource(R.string.settings_privacy))
            Group {
                Setting(R.drawable.ic_copy, stringResource(R.string.setting_clipboard), clipboardLabel(prefs.clipboardClear)) { dialog = SettingsDialog.CLIPBOARD }
                Setting(
                    icon = R.drawable.ic_visibility_off,
                    title = stringResource(R.string.setting_screenshots),
                    subtitle = stringResource(R.string.setting_screenshots_text),
                    checked = prefs.allowScreenshots,
                    onClick = { app.settings.update { it.copy(allowScreenshots = !it.allowScreenshots) } },
                )
            }

            // Signing in elsewhere: filling passwords, saving new ones, passkeys.
            SectionTitle(stringResource(R.string.settings_autofill_passkeys))
            Group {
                Setting(
                    icon = R.drawable.ic_keyboard,
                    title = stringResource(R.string.setting_autofill),
                    subtitle = stringResource(
                        when {
                            !autofill.supported -> R.string.setting_autofill_unsupported
                            autofill.enabled -> R.string.setting_autofill_on
                            else -> R.string.setting_autofill_off
                        },
                    ),
                    enabled = autofill.supported,
                    onClick = autofill.turnOn,
                )
                Setting(
                    icon = R.drawable.ic_add,
                    title = stringResource(R.string.setting_offer_save),
                    subtitle = stringResource(R.string.setting_offer_save_text),
                    checked = prefs.offerToSave,
                    onClick = { app.settings.update { it.copy(offerToSave = !it.offerToSave) } },
                )
                Setting(
                    icon = R.drawable.ic_passkey,
                    title = stringResource(R.string.setting_passkeys),
                    subtitle = stringResource(
                        when {
                            !passkeys.supported -> R.string.setting_passkeys_unsupported
                            passkeys.enabled -> R.string.setting_passkeys_on
                            else -> R.string.setting_passkeys_off
                        },
                    ),
                    onClick = { app.nav.push(Screen.Passkeys) },
                )
            }
            Text(
                stringResource(R.string.setting_autofill_chrome),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            )

            // Keeping the vault safe from loss: the backup file.
            SectionTitle(stringResource(R.string.settings_backup))
            Group {
                Setting(R.drawable.ic_backup, stringResource(R.string.backup_title), backupSummary(backup)) { app.nav.push(Screen.Backup) }
            }

            // Moving data in and out: files, and other password managers on this phone.
            SectionTitle(stringResource(R.string.settings_transfer))
            Group {
                Setting(R.drawable.ic_download, stringResource(R.string.settings_import_file), stringResource(R.string.import_text)) { transfer.import() }
                Setting(R.drawable.ic_smartphone, stringResource(R.string.exchange_copy_from), stringResource(R.string.exchange_copy_from_text)) { exchange.copyFrom() }
                Setting(R.drawable.ic_upload, stringResource(R.string.settings_export_file), stringResource(R.string.export_text)) { transfer.export() }
                Setting(R.drawable.ic_apps, stringResource(R.string.exchange_copy_to), stringResource(R.string.exchange_copy_to_text)) { exchange.copyTo() }
            }

            SectionTitle(stringResource(R.string.settings_appearance))
            Group {
                Setting(R.drawable.ic_palette, stringResource(R.string.setting_theme), themeLabel(prefs.theme)) { dialog = SettingsDialog.THEME }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Setting(
                        icon = R.drawable.ic_tune,
                        title = stringResource(R.string.setting_dynamic),
                        subtitle = stringResource(R.string.setting_dynamic_text),
                        checked = prefs.dynamicColor,
                        onClick = { app.settings.update { it.copy(dynamicColor = !it.dynamicColor) } },
                    )
                }
            }

            SectionTitle(stringResource(R.string.settings_about))
            Group {
                Setting(R.drawable.ic_info, stringResource(R.string.about_title), stringResource(R.string.version, BuildConfig.VERSION_NAME)) { app.nav.push(Screen.About) }
            }

            SectionTitle(stringResource(R.string.settings_danger))
            Group {
                Setting(R.drawable.ic_delete_forever, stringResource(R.string.delete_vault), stringResource(R.string.delete_vault_text), danger = true) { dialog = SettingsDialog.DELETE }
            }
        }
    }

    when (dialog) {
        SettingsDialog.AUTO_LOCK -> ChoiceDialog(
            title = stringResource(R.string.setting_auto_lock),
            options = AutoLock.entries,
            selected = prefs.autoLock,
            label = { autoLockLabel(it) },
            onSelect = { v ->
                app.settings.update { it.copy(autoLock = v) }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.CLIPBOARD -> ChoiceDialog(
            title = stringResource(R.string.setting_clipboard),
            options = ClipboardClear.entries,
            selected = prefs.clipboardClear,
            label = { clipboardLabel(it) },
            onSelect = { v ->
                app.settings.update { it.copy(clipboardClear = v) }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.THEME -> ChoiceDialog(
            title = stringResource(R.string.setting_theme),
            options = ThemeMode.entries,
            selected = prefs.theme,
            label = { themeLabel(it) },
            onSelect = { v ->
                app.settings.update { it.copy(theme = v) }
                dialog = null
            },
            onDismiss = { dialog = null },
        )
        SettingsDialog.DELETE -> MasterPasswordDialog(
            title = stringResource(R.string.delete_vault),
            text = stringResource(R.string.delete_vault_password),
            confirm = stringResource(R.string.next),
            onConfirmed = { dialog = SettingsDialog.DELETE_CONFIRM },
            onDismiss = { dialog = null },
        )
        SettingsDialog.DELETE_CONFIRM -> ConfirmDialog(
            title = stringResource(R.string.delete_vault),
            text = stringResource(R.string.delete_vault_confirm),
            confirm = stringResource(R.string.delete),
            danger = true,
            onConfirm = {
                dialog = null
                app.launch {
                    app.app.backup.turnOff()
                    app.app.biometric.disable()
                    app.settings.update { it.copy(checklistDismissed = false) }
                    app.vault.erase()
                }
            },
            onDismiss = { dialog = null },
        )
        null -> Unit
    }
    ExchangeDialogs(exchange)
}

@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Card(
        modifier = modifier.padding(horizontal = 16.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
    ) { Column(Modifier.padding(vertical = 4.dp)) { content() } }
}

@Composable
fun Setting(
    icon: Int,
    title: String,
    subtitle: String?,
    enabled: Boolean = true,
    checked: Boolean? = null,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    ListItem(
        headlineContent = { Text(title, color = if (enabled) color else color.copy(alpha = 0.5f)) },
        supportingContent = subtitle?.let { { Text(it) } },
        leadingContent = { PassIcon(icon, null, tint = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) },
        trailingContent = checked?.let { { Switch(checked = it, onCheckedChange = { onClick() }, enabled = enabled) } },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(enabled = enabled, onClick = onClick),
    )
}

@Composable
fun autoLockLabel(v: AutoLock): String = stringResource(
    when (v) {
        AutoLock.IMMEDIATELY -> R.string.lock_immediately
        AutoLock.ONE_MINUTE -> R.string.lock_1_minute
        AutoLock.FIVE_MINUTES -> R.string.lock_5_minutes
        AutoLock.FIFTEEN_MINUTES -> R.string.lock_15_minutes
        AutoLock.ONE_HOUR -> R.string.lock_1_hour
        AutoLock.NEVER -> R.string.lock_never
    },
)

@Composable
fun clipboardLabel(v: ClipboardClear): String = stringResource(
    when (v) {
        ClipboardClear.NEVER -> R.string.clipboard_never
        ClipboardClear.THIRTY_SECONDS -> R.string.clipboard_30_seconds
        ClipboardClear.ONE_MINUTE -> R.string.clipboard_1_minute
        ClipboardClear.TWO_MINUTES -> R.string.clipboard_2_minutes
        ClipboardClear.FIVE_MINUTES -> R.string.clipboard_5_minutes
    },
)

@Composable
fun themeLabel(v: ThemeMode): String = stringResource(
    when (v) {
        ThemeMode.SYSTEM -> R.string.theme_system
        ThemeMode.LIGHT -> R.string.theme_light
        ThemeMode.DARK -> R.string.theme_dark
    },
)

@Composable
fun backupSummary(b: BackupState): String = when {
    !b.on -> stringResource(R.string.backup_off)
    b.problem == BackupProblem.CHANGED -> stringResource(R.string.backup_short_changed)
    b.problem == BackupProblem.DAMAGED -> stringResource(R.string.sync_damaged_title)
    b.problem == BackupProblem.OTHER_VAULT -> stringResource(R.string.sync_other_title)
    b.problem == BackupProblem.NEWER_APP -> stringResource(R.string.sync_newer_title)
    b.problem == BackupProblem.NEW_PASSWORD -> stringResource(R.string.sync_new_password_title)
    b.problem == BackupProblem.OLD_PASSWORD -> stringResource(R.string.sync_old_password_title)
    b.problem != null -> stringResource(R.string.backup_problem_short)
    b.lastSaved > 0 -> stringResource(R.string.backup_last, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(b.lastSaved)))
    else -> stringResource(R.string.backup_waiting)
}
