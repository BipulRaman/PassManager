package `in`.bipul.passman.ui.vault

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.formats.TotpImport
import `in`.bipul.passman.otp.Base32
import `in`.bipul.passman.otp.OtpSecret
import `in`.bipul.passman.otp.QrCodes
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.scan.QrScanDialog
import `in`.bipul.passman.ui.transfer.Transfer
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A login paired with its parsed 2FA secret, ready to display a live ticking code. */
data class TotpEntry(val item: Item, val secret: OtpSecret)

/** Active vault items that have a valid TOTP secret, filtered by [query] and sorted A–Z. */
fun totpEntries(items: List<Item>, query: String = ""): List<TotpEntry> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return items.asSequence()
        .filter { !it.inTrash && it.type == ItemType.LOGIN && it.login.totp.isNotBlank() }
        .mapNotNull { item -> Totp.parse(item.login.totp)?.let { TotpEntry(item, it) } }
        .filter { entry ->
            if (words.isEmpty()) return@filter true
            val haystack = listOf(
                entry.item.name,
                entry.item.login.username,
                entry.secret.issuer,
                entry.secret.account,
                entry.item.folder,
            ).joinToString(" ").lowercase()
            words.all { it in haystack }
        }
        .sortedWith(compareBy<TotpEntry, String>(String.CASE_INSENSITIVE_ORDER) { it.item.name }.thenBy { it.item.id })
        .toList()
}

/**
 * Dedicated 2FA / Authenticator tab: shows every one-time code ticking live, tap to copy,
 * search, and quick import via camera QR, screenshot, manual key, or Google Authenticator migration QR.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AuthenticatorTab(
    state: VaultState.Open,
    prefs: Preferences,
    transfer: Transfer,
    openAddSignal: Int,
    onAddSignalHandled: () -> Unit,
) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var addSheet by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var typingKey by remember { mutableStateOf(false) }
    var pendingSingle by remember { mutableStateOf<Pair<OtpSecret, String>?>(null) }
    var pendingBatch by remember { mutableStateOf<List<OtpSecret>?>(null) }

    LaunchedEffect(openAddSignal) {
        if (openAddSignal > 0) {
            addSheet = true
            onAddSignalHandled()
        }
    }

    val allEntries = remember(state.revision) { totpEntries(state.active) }
    val entries = remember(state.revision, query) { totpEntries(state.active, query) }
    val misplaced = remember(allEntries, prefs.keptTotp) { misplacedTotp(allEntries, prefs.keptTotp) }
    var reviewing by remember { mutableStateOf(false) }
    val notTotp = stringResource(R.string.totp_invalid)
    val noQr = stringResource(R.string.qr_not_found)
    val codeLabel = stringResource(R.string.totp_code)
    val savedMsg = stringResource(R.string.auth_saved)

    fun handleScanned(raw: String): Boolean {
        val parsed = Totp.parseAll(raw)
        if (parsed.isEmpty()) return false
        if (parsed.size == 1) {
            val single = parsed.first()
            val stored = if (raw.trim().startsWith("otpauth://", ignoreCase = true) || raw.trim().startsWith("steam://", ignoreCase = true)) {
                raw.trim()
            } else {
                Totp.uri(single)
            }
            pendingSingle = single to stored
        } else {
            pendingBatch = parsed
        }
        return true
    }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.Default) { decodeQrPicture(context, uri)?.let(QrCodes::decode) }
            when {
                text == null -> app.say(noQr)
                !handleScanned(text) -> app.say(notTotp)
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.statusBarsPadding().padding(start = 20.dp, end = 8.dp, top = 16.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.auth_title), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.vault.lock() }) { PassIcon(R.drawable.ic_lock, stringResource(R.string.lock_now)) }
        }
        if (allEntries.isEmpty()) {
            EmptyState(
                icon = R.drawable.ic_timer,
                title = stringResource(R.string.auth_empty_title),
                text = stringResource(R.string.auth_empty_text),
            ) {
                FilledTonalButton(onClick = { scanning = true }) {
                    PassIcon(R.drawable.ic_qr_scan, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.totp_scan))
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { addSheet = true }) { Text(stringResource(R.string.auth_add)) }
            }
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(48.dp),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    PassIcon(R.drawable.ic_search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(12.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            Text(stringResource(R.string.auth_search_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) { PassIcon(R.drawable.ic_close, stringResource(R.string.cd_clear_search)) }
                    }
                }
            }
            val now = rememberTicker()
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 96.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (entries.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            stringResource(R.string.no_results),
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    if (misplaced.isNotEmpty()) {
                        item(key = "misplaced") { MisplacedBanner(misplaced.size) { reviewing = true } }
                    }
                    item(key = "hint") {
                        Text(
                            stringResource(R.string.auth_tap_to_copy),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                        )
                    }
                    items(entries, key = { it.item.id }) { entry ->
                        AuthenticatorCard(
                            entry = entry,
                            now = now,
                            onCopy = { app.copy(codeLabel, Totp.code(entry.secret, now), secret = true) },
                            onOpen = { app.nav.push(Screen.Details(entry.item.id)) },
                        )
                    }
                }
            }
        }
    }

    if (addSheet) {
        ModalBottomSheet(onDismissRequest = { addSheet = false }) {
            Text(stringResource(R.string.totp_add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 24.dp))
            Text(
                stringResource(R.string.totp_add_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp),
            )
            AddOption(R.drawable.ic_qr_scan, stringResource(R.string.totp_scan)) {
                addSheet = false
                scanning = true
            }
            AddOption(R.drawable.ic_image, stringResource(R.string.totp_image)) {
                addSheet = false
                app.app.autoLock.allowLeaving()
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            AddOption(R.drawable.ic_keyboard, stringResource(R.string.totp_key)) {
                addSheet = false
                typingKey = true
            }
            AddOption(R.drawable.ic_download, stringResource(R.string.auth_file), stringResource(R.string.auth_file_text)) {
                addSheet = false
                transfer.import()
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (reviewing) {
        ReviewMisplacedDialog(
            entries = misplaced,
            onDone = { reviewing = false },
        )
    }

    if (scanning) {
        QrScanDialog(
            onResult = { text ->
                if (handleScanned(text)) {
                    scanning = false
                    true
                } else {
                    false
                }
            },
            onDismiss = { scanning = false },
        )
    }

    if (typingKey) {
        var key by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { typingKey = false },
            title = { Text(stringResource(R.string.totp_key)) },
            text = {
                Column {
                    Text(stringResource(R.string.totp_key_text))
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = key,
                        onValueChange = {
                            key = it
                            invalid = false
                        },
                        label = { Text(stringResource(R.string.totp_secret)) },
                        isError = invalid,
                        supportingText = if (invalid) ({ Text(notTotp) }) else null,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (handleScanned(key)) typingKey = false else invalid = true
                    },
                    enabled = key.isNotBlank(),
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { typingKey = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    pendingSingle?.let { (secret, storedUri) ->
        SaveSingleTotpDialog(
            state = state,
            secret = secret,
            storedUri = storedUri,
            onSaved = {
                pendingSingle = null
                app.say(savedMsg)
            },
            onDismiss = { pendingSingle = null },
        )
    }

    pendingBatch?.let { secrets ->
        ImportMigrationDialog(
            state = state,
            secrets = secrets,
            onImported = { count ->
                pendingBatch = null
                app.say(resources.getQuantityString(R.plurals.auth_imported, count, count))
            },
            onDismiss = { pendingBatch = null },
        )
    }
}

@Composable
private fun AuthenticatorCard(entry: TotpEntry, now: Long, onCopy: () -> Unit, onOpen: () -> Unit) {
    // A code kept in a login for another service is shown under its own service's name.
    val issuer = entry.secret.issuer.trim()
    val elsewhere = issuer.isNotEmpty() && !TotpImport.issuerMatches(entry.item, issuer)
    val title = if (elsewhere) issuer else entry.item.name
    val account = entry.item.login.username.ifBlank { entry.secret.account.ifBlank { if (elsewhere) "" else issuer } }
    Card(
        onClick = onCopy,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ItemTile(entry.item, 44.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull(
                    account.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) },
                    if (elsewhere) stringResource(R.string.auth_misplaced_in, entry.item.name) else null,
                ).joinToString(" · ")
                if (sub.isNotBlank()) {
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(6.dp))
                TotpCode(entry.secret, now)
            }
            IconButton(onClick = onOpen) {
                PassIcon(R.drawable.ic_open_in_new, stringResource(R.string.auth_open_item), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun MisplacedBanner(count: Int, onReview: () -> Unit) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            PassIcon(R.drawable.ic_warning, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${stringResource(R.string.auth_misplaced_title)} ($count)", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(stringResource(R.string.auth_misplaced_text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            TextButton(onClick = onReview) { Text(stringResource(R.string.auth_misplaced_review)) }
        }
    }
}

/** Lists the [entries] kept in another service's login; ticked ones move to logins of their own, the rest are kept. */
@Composable
private fun ReviewMisplacedDialog(entries: List<TotpEntry>, onDone: () -> Unit) {
    val app = LocalAppState.current
    val resources = LocalResources.current
    val untitled = stringResource(R.string.untitled)
    val ticked = remember(entries) { mutableStateListOf<String>().apply { addAll(entries.map { misplacedKey(it) }) } }
    AlertDialog(
        onDismissRequest = onDone,
        icon = { PassIcon(R.drawable.ic_warning, null) },
        title = { Text(stringResource(R.string.auth_misplaced_title)) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.auth_misplaced_dialog_text), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                for (entry in entries) {
                    val key = misplacedKey(entry)
                    val toggle = { if (key in ticked) ticked.remove(key) else ticked.add(key) }
                    Row(
                        Modifier.fillMaxWidth().clickable { toggle() }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = key in ticked, onCheckedChange = { toggle() })
                        Spacer(Modifier.width(4.dp))
                        Column(Modifier.weight(1f)) {
                            val who = entry.secret.account.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                            Text(entry.secret.issuer + who, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                stringResource(R.string.auth_misplaced_in, entry.item.name),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ticked.isNotEmpty(),
                onClick = {
                    val chosen = entries.filter { misplacedKey(it) in ticked }
                    val kept = entries.filter { misplacedKey(it) !in ticked }.map(::misplacedKey)
                    onDone()
                    app.launch {
                        val moved = chosen.map { separateTotp(it, untitled) }
                        for ((original, _) in moved) app.vault.save(original)
                        app.vault.add(moved.map { it.second })
                        if (kept.isNotEmpty()) app.settings.update { it.copy(keptTotp = it.keptTotp + kept) }
                        app.say(resources.getQuantityString(R.plurals.auth_misplaced_moved, moved.size, moved.size))
                    }
                },
            ) { Text(stringResource(R.string.auth_misplaced_move)) }
        },
        dismissButton = {
            TextButton(onClick = {
                val kept = entries.map(::misplacedKey)
                onDone()
                app.settings.update { it.copy(keptTotp = it.keptTotp + kept) }
            }) { Text(stringResource(R.string.auth_misplaced_keep)) }
        },
    )
}

@Composable
private fun AddOption(icon: Int, text: String, supporting: String? = null, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text) },
        supportingContent = supporting?.let { { Text(it) } },
        leadingContent = { PassIcon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun SaveSingleTotpDialog(
    state: VaultState.Open,
    secret: OtpSecret,
    storedUri: String,
    onSaved: () -> Unit,
    onDismiss: () -> Unit,
) {
    val app = LocalAppState.current
    val candidates = remember(state.revision, secret) {
        state.active
            .filter { it.type == ItemType.LOGIN && it.login.totp.isBlank() }
            .sortedWith(
                compareByDescending<Item> { TotpImport.issuerMatches(it, secret.issuer) }
                    .thenByDescending { secret.account.isNotBlank() && it.login.username.equals(secret.account, ignoreCase = true) }
                    .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
            )
    }
    val suggested = remember(candidates, secret) { TotpImport.findLoginFor(secret, candidates) }
    var targetId by remember(suggested) { mutableStateOf(suggested?.id) }
    var name by remember(secret) { mutableStateOf(TotpImport.nameFor(secret, "")) }
    var account by remember(secret) { mutableStateOf(secret.account) }
    val untitled = stringResource(R.string.untitled)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auth_save_title)) },
        text = {
            Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.auth_save_where), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Surface(onClick = { targetId = null }, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = targetId == null, onClick = { targetId = null })
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.auth_create_new), style = MaterialTheme.typography.bodyLarge)
                    }
                }
                if (targetId == null) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text(stringResource(R.string.auth_service_name)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = account,
                        onValueChange = { account = it },
                        label = { Text(stringResource(R.string.auth_account_optional)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                candidates.take(8).forEach { login ->
                    Surface(onClick = { targetId = login.id }, color = Color.Transparent, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = targetId == login.id, onClick = { targetId = login.id })
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(login.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (login.login.username.isNotBlank()) {
                                    Text(login.login.username, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val chosen = targetId?.let { id -> candidates.firstOrNull { it.id == id } }
                    val toSave = if (chosen != null) {
                        chosen.copy(login = chosen.login.copy(totp = storedUri, username = chosen.login.username.ifBlank { secret.account }))
                    } else {
                        val title = name.trim().ifBlank { account.trim().ifBlank { untitled } }
                        val acct = account.trim()
                        val uri = Totp.uri(
                            OtpSecret(
                                secret = secret.secret,
                                algorithm = secret.algorithm,
                                digits = secret.digits,
                                period = secret.period,
                                issuer = name.trim().ifBlank { secret.issuer },
                                account = acct.ifBlank { secret.account },
                            ),
                        )
                        Item(type = ItemType.LOGIN, name = title, login = Login(username = acct, totp = uri))
                    }
                    app.launch {
                        app.vault.save(toSave)
                        onSaved()
                    }
                },
            ) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Saves several 2FA codes at once (a Google Authenticator transfer QR): each into its own service's login, or a new one. */
@Composable
private fun ImportMigrationDialog(
    state: VaultState.Open,
    secrets: List<OtpSecret>,
    onImported: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val app = LocalAppState.current
    val untitled = stringResource(R.string.untitled)
    val newLabel = stringResource(R.string.auth_import_new)
    val plan = remember(state.revision, secrets) {
        TotpImport.plan(secrets.map { TotpImport.itemFor(it, untitled, System.currentTimeMillis()) }, state.active, untitled)
    }
    val known = remember(state.revision) { TotpImport.knownSecrets(state.active) }
    val into = remember(plan) { plan.updated.associate { it.login.totp to it.name } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.auth_import_title)) },
        text = {
            Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(pluralStringResource(R.plurals.auth_import_summary, secrets.size, secrets.size))
                if (plan.linked > 0) {
                    Text(pluralStringResource(R.plurals.auth_import_linked, plan.linked, plan.linked), style = MaterialTheme.typography.bodySmall)
                }
                if (plan.skipped > 0) {
                    Text(pluralStringResource(R.plurals.auth_import_known, plan.skipped, plan.skipped), style = MaterialTheme.typography.bodySmall)
                }
                Spacer(Modifier.height(4.dp))
                for (s in secrets) {
                    val title = TotpImport.nameFor(s, untitled)
                    val sub = s.account.takeIf { it.isNotBlank() && it != title }
                    val uri = Totp.uri(s)
                    val where = when {
                        Base32.encode(s.secret) in known -> null
                        into[uri] != null -> stringResource(R.string.auth_import_into, into.getValue(uri))
                        else -> newLabel
                    }
                    Text(
                        listOfNotNull("• $title" + (sub?.let { " ($it)" } ?: ""), where).joinToString(" → "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = plan.added.isNotEmpty() || plan.linked > 0,
                onClick = {
                    app.launch {
                        if (plan.added.isNotEmpty()) app.vault.add(plan.added)
                        for (item in plan.updated) app.vault.save(item)
                        onImported(plan.added.size + plan.linked)
                    }
                },
            ) { Text(stringResource(R.string.import_all)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
/**
 * 2FA codes kept in a login for some other service (their issuer names a different site), as
 * earlier versions' imports could leave them when a code's email address matched another login.
 */
internal fun misplacedTotp(entries: List<TotpEntry>, kept: Set<String> = emptySet()): List<TotpEntry> =
    entries.filter { it.secret.issuer.isNotBlank() && !TotpImport.issuerMatches(it.item, it.secret.issuer) && misplacedKey(it) !in kept }

/** The key under which "keep it where it is" is remembered for a [misplacedTotp] entry. */
internal fun misplacedKey(entry: TotpEntry): String = entry.item.id + "|" + entry.secret.issuer.trim().lowercase()

/** Moves a misplaced 2FA code out of its login into a login of its own: (the login without it, the new login). */
internal fun separateTotp(entry: TotpEntry, untitled: String): Pair<Item, Item> {
    val own = TotpImport.itemFor(entry.secret, untitled).copy(
        folder = entry.item.folder,
        login = Login(username = entry.secret.account, totp = entry.item.login.totp),
    )
    return entry.item.copy(login = entry.item.login.copy(totp = "")) to own
}