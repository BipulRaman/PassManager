package `in`.bipul.passman.ui.transfer

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.formats.Exporter
import `in`.bipul.passman.formats.ImportMerge
import `in`.bipul.passman.formats.ImportResult
import `in`.bipul.passman.formats.ImportSource
import `in`.bipul.passman.formats.Importer
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.components.BusyDialog
import `in`.bipul.passman.ui.components.MasterPasswordDialog
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.VaultFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate

enum class ExportFormat { ENCRYPTED, CSV }

/**
 * An import waiting for the user's go-ahead. [uri] is the file it came from (null for an on-device
 * transfer from another app, named by [from]).
 */
internal class Preview(val source: ImportSource, val items: List<Item>, val uri: Uri?, val from: String? = null) {
    val plain: Boolean get() = uri != null && source != ImportSource.PASSMANAGER
}

/** Importing from files and exporting to them: the pickers, the preview and the questions in between. */
@Stable
class Transfer internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val items: () -> List<Item>,
    private val leaving: () -> Unit,
) {
    internal var busy by mutableStateOf<String?>(null)
    internal var error by mutableStateOf<String?>(null)
    internal var preview by mutableStateOf<Preview?>(null)
    internal var encrypted by mutableStateOf<Pair<VaultFile, Uri>?>(null)
    internal var offerDelete by mutableStateOf<Uri?>(null)
    internal var choosingExport by mutableStateOf(false)
    internal var authorizing by mutableStateOf<ExportFormat?>(null)
    internal lateinit var openLauncher: () -> Unit
    internal lateinit var exportLauncher: (ExportFormat) -> Unit

    fun import() {
        leaving()
        openLauncher()
    }

    fun export() {
        choosingExport = true
    }

    internal fun read(uri: Uri, tooBig: String, unreadable: String, unknown: String, newer: String, bitwarden: String, authenticator: String, reading: String, openOwn: suspend (VaultFile) -> List<Item>?) {
        busy = reading
        scope.launch {
            val bytes = withContext(Dispatchers.IO) { readLimited(uri) }
            if (bytes == null) {
                busy = null
                error = unreadable
                return@launch
            }
            if (bytes.isEmpty()) {
                busy = null
                error = tooBig
                return@launch
            }
            val exported = withContext(Dispatchers.IO) { fileDate(uri) }
            when (val result = withContext(Dispatchers.Default) { Importer.read(bytes, exported) }) {
                is ImportResult.Items -> show(result.source, result.items, uri)
                is ImportResult.Encrypted -> {
                    val own = openOwn(result.file)
                    if (own != null) show(ImportSource.PASSMANAGER, own, uri) else encrypted = result.file to uri
                }
                ImportResult.Newer -> error = newer
                ImportResult.EncryptedBitwarden -> error = bitwarden
                ImportResult.EncryptedAuthenticator -> error = authenticator
                ImportResult.Unknown -> error = unknown
            }
            busy = null
        }
    }

    /** Shows the import preview for [imported]. */
    internal fun show(source: ImportSource, imported: List<Item>, uri: Uri?, from: String? = null) {
        preview = Preview(source, imported.filter { !it.inTrash }, uri, from)
    }

    /**
     * What importing [p] does: new items added (passwords, 2FA codes and passkeys as separate
     * entries), and entries already in the vault updated with newer details, or left alone when the
     * import is the older copy.
     */
    internal fun plan(p: Preview, updateExisting: Boolean): ImportMerge.Plan = ImportMerge.plan(p.items, items(), updateExisting)

    /** When the picked file was last changed (≈ when it was exported), or 0 if its app doesn't say. */
    private fun fileDate(uri: Uri): Long = try {
        context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0).coerceAtLeast(0L) else 0L
        } ?: 0L
    } catch (e: RuntimeException) {
        0L
    }

    /** Null if the file can't be read; empty if it's too big to be an export. */
    private fun readLimited(uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > MAX_FILE) return ByteArray(0)
            }
            out.toByteArray()
        }
    } catch (e: IOException) {
        null
    } catch (e: SecurityException) {
        null
    }

    /** Whether the picked file can be deleted from here (its app allows it). */
    internal fun deletable(uri: Uri): Boolean = try {
        DocumentsContract.isDocumentUri(context, uri) && context.contentResolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
            c.moveToFirst() && (c.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0
        } == true
    } catch (e: RuntimeException) {
        false
    }

    internal fun delete(uri: Uri): Boolean = try {
        DocumentsContract.deleteDocument(context.contentResolver, uri)
    } catch (e: RuntimeException) {
        false
    } catch (e: IOException) {
        false
    }

    private companion object {
        const val MAX_FILE = 32 * 1024 * 1024
    }
}

@Composable
fun rememberTransfer(items: () -> List<Item>): Transfer {
    val app = LocalAppState.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val transfer = remember { Transfer(context, scope, items) { app.app.autoLock.allowLeaving() } }
    val tooBig = stringResource(R.string.import_too_big)
    val unreadable = stringResource(R.string.file_unreadable)
    val unknown = stringResource(R.string.import_unknown)
    val newer = stringResource(R.string.unreadable_newer_text)
    val bitwarden = stringResource(R.string.import_bitwarden_encrypted)
    val authenticator = stringResource(R.string.import_authenticator_encrypted)
    val reading = stringResource(R.string.import_reading)
    val exportFailed = stringResource(R.string.export_failed)
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            transfer.read(uri, tooBig, unreadable, unknown, newer, bitwarden, authenticator, reading) { file ->
                app.vault.openBackup(file, null)?.items
            }
        }
    }
    val exported = LocalResources.current
    fun write(uri: Uri?, format: ExportFormat) {
        if (uri == null) return
        scope.launch {
            val list = items()
            val bytes = when (format) {
                ExportFormat.ENCRYPTED -> app.vault.fileBytes()
                ExportFormat.CSV -> Exporter.csv(list).toByteArray(Charsets.UTF_8)
            }
            val ok = bytes != null && withContext(Dispatchers.IO) {
                try {
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } != null
                } catch (e: IOException) {
                    false
                } catch (e: SecurityException) {
                    false
                } catch (e: IllegalArgumentException) {
                    false
                }
            }
            if (!ok) {
                app.say(exportFailed)
                return@launch
            }
            val count = if (format == ExportFormat.CSV) Exporter.csvCount(list) else list.count { !it.inTrash }
            app.say(exported.getQuantityString(R.plurals.exported, count, count))
        }
    }
    val encryptedOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(VaultFile.MIME_TYPE)) { write(it, ExportFormat.ENCRYPTED) }
    val csvOut = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { write(it, ExportFormat.CSV) }
    transfer.openLauncher = { open.launch(arrayOf("*/*")) }
    transfer.exportLauncher = { format ->
        app.app.autoLock.allowLeaving()
        val date = LocalDate.now()
        when (format) {
            ExportFormat.ENCRYPTED -> encryptedOut.launch("PassManager-$date.json")
            ExportFormat.CSV -> csvOut.launch("PassManager-$date.csv")
        }
    }
    return transfer
}

/** The dialogs of [transfer]; place once, next to the screen that uses it. */
@Composable
fun TransferDialogs(transfer: Transfer) {
    val app = LocalAppState.current
    val context = LocalContext.current
    transfer.busy?.let { BusyDialog(it) }
    transfer.error?.let {
        AlertDialog(
            onDismissRequest = { transfer.error = null },
            icon = { PassIcon(R.drawable.ic_warning, null) },
            title = { Text(stringResource(R.string.import_title)) },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { transfer.error = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
    transfer.encrypted?.let { (file, uri) ->
        BackupPasswordDialog(
            onDismiss = { transfer.encrypted = null },
            open = { password -> app.vault.openBackup(file, password) },
            onOpened = { contents ->
                transfer.encrypted = null
                transfer.show(ImportSource.PASSMANAGER, contents, uri)
            },
        )
    }
    transfer.preview?.let { p ->
        val full = remember(p) { transfer.plan(p, updateExisting = true) }
        val onlyNew = remember(p) { transfer.plan(p, updateExisting = false) }
        val counts = remember(full) { countsOf(full.added) }
        val refreshed = full.updated.size
        AlertDialog(
            onDismissRequest = { transfer.preview = null },
            icon = { PassIcon(R.drawable.ic_download, null) },
            title = { Text(stringResource(R.string.import_title)) },
            text = {
                Column {
                    Text(stringResource(R.string.import_from, p.from ?: sourceName(p.source)), style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(12.dp))
                    if (p.items.isEmpty()) {
                        Text(stringResource(R.string.import_nothing))
                    } else {
                        if (full.added.isNotEmpty()) {
                            Text(stringResource(R.string.import_new_heading), style = MaterialTheme.typography.titleSmall)
                            for ((plural, n) in counts) {
                                Text("• " + pluralStringResource(plural, n, n), style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        val notes = buildList {
                            if (refreshed > 0) add(pluralStringResource(R.plurals.import_updated, refreshed, refreshed))
                            if (full.stale > 0) add(pluralStringResource(R.plurals.import_stale, full.stale, full.stale))
                            if (full.unchanged > 0) add(pluralStringResource(R.plurals.import_duplicates, full.unchanged, full.unchanged))
                        }
                        for (line in notes) {
                            Spacer(Modifier.height(8.dp))
                            Text(line, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (full.changes == 0) {
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.import_up_to_date), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                if (full.changes > 0) {
                    TextButton(onClick = {
                        transfer.preview = null
                        finishImport(app, transfer, full, p, context)
                    }) { Text(stringResource(R.string.import_go)) }
                }
            },
            dismissButton = {
                Row {
                    // Leaves every entry already in the vault exactly as it is.
                    if (refreshed > 0 && onlyNew.changes > 0) {
                        TextButton(onClick = {
                            transfer.preview = null
                            finishImport(app, transfer, onlyNew, p, context)
                        }) { Text(stringResource(R.string.import_only_new)) }
                    }
                    TextButton(onClick = { transfer.preview = null }) { Text(stringResource(if (full.changes > 0) R.string.cancel else R.string.close)) }
                }
            },
        )
    }
    transfer.offerDelete?.let { uri ->
        val deletedMsg = stringResource(R.string.import_deleted)
        val deleteFailedMsg = stringResource(R.string.import_delete_failed)
        AlertDialog(
            onDismissRequest = { transfer.offerDelete = null },
            icon = { PassIcon(R.drawable.ic_delete, null) },
            title = { Text(stringResource(R.string.import_delete_title)) },
            text = { Text(stringResource(R.string.import_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    transfer.offerDelete = null
                    app.say(if (transfer.delete(uri)) deletedMsg else deleteFailedMsg)
                }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { transfer.offerDelete = null }) { Text(stringResource(R.string.keep)) } },
        )
    }
    if (transfer.choosingExport) {
        ExportChoiceDialog(
            onChoose = {
                transfer.choosingExport = false
                transfer.authorizing = it
            },
            onDismiss = { transfer.choosingExport = false },
        )
    }
    transfer.authorizing?.let { format ->
        MasterPasswordDialog(
            title = stringResource(R.string.export_title),
            text = stringResource(if (format == ExportFormat.CSV) R.string.export_confirm_csv else R.string.export_confirm_encrypted),
            confirm = stringResource(R.string.export),
            onConfirmed = {
                transfer.authorizing = null
                transfer.exportLauncher(format)
            },
            onDismiss = { transfer.authorizing = null },
        )
    }
}

private fun finishImport(app: `in`.bipul.passman.ui.AppState, transfer: Transfer, plan: ImportMerge.Plan, p: Preview, context: Context) {
    app.launch {
        app.vault.applyImport(plan.added, plan.updated)
        val added = plan.added.size
        val updated = plan.updated.size
        app.say(
            if (updated == 0) {
                context.resources.getQuantityString(R.plurals.imported, added, added)
            } else {
                context.getString(R.string.import_done, added, updated)
            },
        )
        val uri = p.uri
        if (p.plain && uri != null && transfer.deletable(uri)) transfer.offerDelete = uri
    }
}

@Composable
private fun BackupPasswordDialog(onDismiss: () -> Unit, open: suspend (String) -> `in`.bipul.passman.vault.VaultContents?, onOpened: (List<Item>) -> Unit) {
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val submit = {
        if (password.isNotEmpty() && !busy) {
            busy = true
            scope.launch {
                val contents = open(password)
                busy = false
                if (contents == null) wrong = true else onOpened(contents.items)
            }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(stringResource(R.string.import_title)) },
        text = {
            Column {
                Text(stringResource(R.string.import_backup_password))
                Spacer(Modifier.height(16.dp))
                PasswordField(
                    value = password,
                    onValueChange = {
                        password = it
                        wrong = false
                    },
                    label = stringResource(R.string.master_password),
                    isError = wrong,
                    supportingText = if (wrong) stringResource(R.string.wrong_password) else null,
                    onDone = { submit() },
                )
            }
        },
        confirmButton = { TextButton(onClick = { submit() }, enabled = password.isNotEmpty() && !busy) { Text(stringResource(R.string.open)) } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ExportChoiceDialog(onChoose: (ExportFormat) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { PassIcon(R.drawable.ic_upload, null) },
        title = { Text(stringResource(R.string.export_title)) },
        text = {
            Column {
                ExportOption(R.drawable.ic_encrypted, stringResource(R.string.export_encrypted), stringResource(R.string.export_encrypted_text)) { onChoose(ExportFormat.ENCRYPTED) }
                Spacer(Modifier.height(8.dp))
                ExportOption(R.drawable.ic_warning, stringResource(R.string.export_csv), stringResource(R.string.export_csv_text)) { onChoose(ExportFormat.CSV) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ExportOption(icon: Int, title: String, text: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
            PassIcon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(2.dp))
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun sourceName(source: ImportSource): String = stringResource(
    when (source) {
        ImportSource.PASSMANAGER -> R.string.source_passmanager
        ImportSource.BITWARDEN -> R.string.source_bitwarden
        ImportSource.CHROME -> R.string.source_chrome
        ImportSource.FIREFOX -> R.string.source_firefox
        ImportSource.APPLE -> R.string.source_apple
        ImportSource.ONEPASSWORD -> R.string.source_1password
        ImportSource.LASTPASS -> R.string.source_lastpass
        ImportSource.KEEPASS -> R.string.source_keepass
        ImportSource.KEEPASSXC -> R.string.source_keepassxc
        ImportSource.DASHLANE -> R.string.source_dashlane
        ImportSource.PROTON -> R.string.source_proton
        ImportSource.OTHER_CSV -> R.string.source_csv
        ImportSource.AUTHENTICATOR -> R.string.source_authenticator
        ImportSource.CREDENTIAL_EXCHANGE -> R.string.source_exchange
    },
)

/** How many of each there are among [items]: passwords, 2FA codes and passkeys (each its own entry), notes, cards, identities. */
private fun countsOf(items: List<Item>): List<Pair<Int, Int>> = listOf(
    R.plurals.count_passwords to items.count { it.type == ItemType.LOGIN && it.kind == LoginKind.PASSWORD },
    R.plurals.count_codes to items.count { it.type == ItemType.LOGIN && it.kind == LoginKind.TOTP },
    R.plurals.count_passkeys to items.count { it.type == ItemType.LOGIN && it.kind == LoginKind.PASSKEY },
    R.plurals.count_notes to items.count { it.type == ItemType.NOTE },
    R.plurals.count_cards to items.count { it.type == ItemType.CARD },
    R.plurals.count_identities to items.count { it.type == ItemType.IDENTITY },
).filter { it.second > 0 }