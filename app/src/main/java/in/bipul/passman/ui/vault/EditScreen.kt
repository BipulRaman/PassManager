package `in`.bipul.passman.ui.vault

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.formats.Importer
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.otp.Base32
import `in`.bipul.passman.otp.QrCodes
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.FieldCard
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.StrengthMeterBar
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.components.kindIcon
import `in`.bipul.passman.ui.components.kindName
import `in`.bipul.passman.ui.components.typeIcon
import `in`.bipul.passman.ui.components.typeName
import `in`.bipul.passman.ui.generator.GeneratorPanel
import `in`.bipul.passman.ui.scan.QrScanDialog
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.CustomField
import `in`.bipul.passman.vault.Identity
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * What's being edited. Kept in memory only: never in the activity's saved state, which Android may write out.
 * A login is edited as what it holds ([kind]): a password, a 2FA code or a passkey, never more than one.
 * A new one is a password login, or (with [newTotp]) a 2FA entry, filled in from [template]'s account.
 */
@Stable
class EditState(val original: Item?, val type: ItemType, folder: String, template: Item? = null, newTotp: Boolean = false) {
    val kind: LoginKind = original?.kind ?: if (newTotp) LoginKind.TOTP else LoginKind.PASSWORD
    var name by mutableStateOf(original?.name ?: template?.name.orEmpty())
    var folder by mutableStateOf(original?.folder ?: template?.folder ?: folder)
    var notes by mutableStateOf(original?.notes.orEmpty())
    var favorite by mutableStateOf(original?.favorite ?: false)
    var login by mutableStateOf(original?.login ?: Login(username = template?.login?.username.orEmpty()))
    val uris = mutableStateListOf<String>().apply {
        addAll((original ?: template)?.login?.uris?.ifEmpty { listOf("") } ?: listOf(""))
    }
    var card by mutableStateOf(original?.card ?: Card())
    var identity by mutableStateOf(original?.identity ?: Identity())
    val fields = mutableStateListOf<CustomField>().apply { addAll(original?.fields.orEmpty()) }

    private val baseline: Item = build("")

    fun build(untitled: String): Item {
        val cleanUris = uris.map { it.trim() }.filter { it.isNotEmpty() }
        val title = name.trim().ifEmpty {
            when (type) {
                ItemType.LOGIN -> if (cleanUris.isEmpty() && login.username.isBlank() && login.totp.isBlank()) untitled else Importer.nameFor(cleanUris, login.username.trim(), login.totp)
                ItemType.CARD -> listOf(card.brand.ifBlank { cardBrand(card.number) }, card.number.filter(Char::isDigit).takeLast(4)).filter { it.isNotBlank() }.joinToString(" ").ifEmpty { untitled }
                ItemType.IDENTITY -> identity.fullName.ifEmpty { untitled }
                ItemType.NOTE -> untitled
            }
        }
        val base = original ?: Item(type = type, name = title)
        return base.copy(
            name = title,
            folder = folder.trim(),
            notes = notes,
            favorite = favorite,
            fields = fields.filter { it.name.isNotBlank() || it.value.isNotBlank() },
            login = when (kind) {
                LoginKind.PASSWORD -> login.copy(totp = "", passkeys = emptyList())
                LoginKind.TOTP -> login.copy(password = "", history = emptyList(), passkeys = emptyList(), totp = login.totp.trim())
                LoginKind.PASSKEY -> login.copy(password = "", history = emptyList(), totp = "")
            }.copy(username = login.username.trim(), uris = cleanUris),
            card = card,
            identity = identity,
        ).normalized()
    }

    fun changed(): Boolean = !build("").sameContent(baseline)

    /** Sets the 2FA key from a QR code or a typed key; false if [text] isn't a single TOTP. */
    fun setTotp(text: String): Boolean {
        val trimmed = text.trim()
        val parsed = Totp.parseAll(trimmed)
        if (parsed.size != 1) return false
        val otp = parsed.first()
        val stored = when {
            trimmed.startsWith("otpauth-migration://", ignoreCase = true) -> Totp.uri(otp)
            trimmed.contains("://") -> trimmed
            else -> Base32.encode(otp.secret)
        }
        login = login.copy(totp = stored, username = login.username.ifBlank { otp.account })
        if (name.isBlank() && otp.issuer.isNotBlank()) name = otp.issuer
        return true
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(screen: Screen.Edit, state: VaultState.Open) {
    val app = LocalAppState.current
    val original = remember(screen.key) { screen.id?.let(state::find) }
    val template = remember(screen.key) { screen.from?.let(state::find) }
    val edit = remember(screen.key) { EditState(original, screen.type, screen.folder, template, newTotp = screen.startTotp) }
    val what = kindName(screen.type, edit.kind)
    var askDiscard by remember { mutableStateOf(false) }
    val untitled = stringResource(R.string.untitled)
    val close: () -> Unit = {
        if (edit.changed()) askDiscard = true else app.nav.pop()
    }
    BackHandler(onBack = close)
    val save = {
        val item = edit.build(untitled)
        app.launch {
            app.vault.save(item)
            if (original == null) app.nav.replace(Screen.Details(item.id)) else app.nav.pop()
        }
        Unit
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (original == null) R.string.new_type else R.string.edit_type, what.replaceFirstChar { it.lowercaseChar() })) },
                navigationIcon = { IconButton(onClick = close) { PassIcon(R.drawable.ic_close, stringResource(R.string.cd_close)) } },
                actions = { TextButton(onClick = save) { Text(stringResource(R.string.save)) } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val icon = if (screen.type == ItemType.LOGIN) kindIcon(edit.kind) else typeIcon(screen.type)
                Tile(Depth.typeColor(screen.type), 52.dp) { PassIcon(icon, null, Modifier.size(28.dp), tint = Color.White) }
                Spacer(Modifier.width(16.dp))
                Text(edit.name.ifBlank { what }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 2)
                IconButton(onClick = { edit.favorite = !edit.favorite }) {
                    PassIcon(
                        if (edit.favorite) R.drawable.ic_star_filled else R.drawable.ic_star,
                        stringResource(if (edit.favorite) R.string.unfavorite else R.string.favorite),
                        tint = if (edit.favorite) Depth.Star else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            TextInput(edit.name, { edit.name = it }, stringResource(R.string.name), capitalize = true)
            FolderInput(edit.folder, state.folders) { edit.folder = it }
            when (screen.type) {
                ItemType.LOGIN -> LoginEditor(edit, startTotp = screen.startTotp && original == null)
                ItemType.CARD -> CardEditor(edit)
                ItemType.IDENTITY -> IdentityEditor(edit)
                ItemType.NOTE -> Unit
            }
            OutlinedTextField(
                value = edit.notes,
                onValueChange = { edit.notes = it },
                label = { Text(stringResource(R.string.notes)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = if (screen.type == ItemType.NOTE) 8 else 3,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            )
            CustomFieldsEditor(edit)
            Spacer(Modifier.navigationBarsPadding().height(32.dp))
        }
    }
    if (askDiscard) {
        ConfirmDialog(
            title = stringResource(R.string.discard_title),
            text = stringResource(R.string.discard_text),
            confirm = stringResource(R.string.discard),
            danger = true,
            onConfirm = {
                askDiscard = false
                app.nav.pop()
            },
            onDismiss = { askDiscard = false },
        )
    }
}

@Composable
private fun TextInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    capitalize: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        modifier = modifier.fillMaxWidth(),
        trailingIcon = trailing,
        keyboardOptions = KeyboardOptions(
            capitalization = if (capitalize) KeyboardCapitalization.Words else KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = keyboardType,
            imeAction = ImeAction.Next,
        ),
    )
}

@Composable
private fun FolderInput(value: String, folders: List<String>, onValueChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextInput(
            value = value,
            onValueChange = onValueChange,
            label = stringResource(R.string.folder),
            capitalize = true,
            trailing = if (folders.isEmpty()) null else {
                { IconButton(onClick = { open = true }) { PassIcon(R.drawable.ic_expand_more, stringResource(R.string.choose_folder)) } }
            },
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.no_folder)) }, onClick = {
                onValueChange("")
                open = false
            })
            for (folder in folders) {
                DropdownMenuItem(
                    text = { Text(folder) },
                    leadingIcon = { PassIcon(R.drawable.ic_folder, null) },
                    onClick = {
                        onValueChange(folder)
                        open = false
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LoginEditor(edit: EditState, startTotp: Boolean = false) {
    val context = LocalContext.current
    val app = LocalAppState.current
    var generator by remember { mutableStateOf(false) }
    var totpSheet by remember { mutableStateOf(startTotp) }
    var scanning by remember { mutableStateOf(false) }
    var typingKey by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val meter = remember { StrengthMeter.get(context) }
    val strength = remember(edit.login.password) { meter.estimate(edit.login.password) }
    val notTotp = stringResource(R.string.totp_invalid)
    val multiTotp = stringResource(R.string.totp_migration_use_tab)
    val noQr = stringResource(R.string.qr_not_found)
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val text = withContext(Dispatchers.Default) { decodeQrPicture(context, uri)?.let(QrCodes::decode) }
            when {
                text == null -> app.say(noQr)
                Totp.parseAll(text).size > 1 -> app.say(multiTotp)
                !edit.setTotp(text) -> app.say(notTotp)
            }
        }
    }

    TextInput(
        edit.login.username,
        { edit.login = edit.login.copy(username = it) },
        stringResource(if (edit.kind == LoginKind.TOTP) R.string.auth_account_optional else R.string.username),
        keyboardType = KeyboardType.Email,
    )
    if (edit.kind == LoginKind.PASSWORD) Column {
        PasswordField(
            value = edit.login.password,
            onValueChange = { edit.login = edit.login.copy(password = it) },
            label = stringResource(R.string.password),
            imeAction = ImeAction.Next,
            trailingExtra = {
                IconButton(onClick = { generator = true }) { PassIcon(R.drawable.ic_casino, stringResource(R.string.generate_password)) }
            },
        )
        if (edit.login.password.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            StrengthMeterBar(strength, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
        }
    }

    // A 2FA entry's code (passwords and passkeys never hold one).
    val otp = remember(edit.login.totp) { Totp.parse(edit.login.totp) }
    if (edit.kind != LoginKind.TOTP) {
        // Nothing: only 2FA entries show the 2FA key.
    } else if (edit.login.totp.isBlank()) {
        OutlinedButton(onClick = { totpSheet = true }, modifier = Modifier.fillMaxWidth()) {
            PassIcon(R.drawable.ic_timer, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.totp_add))
        }
    } else {
        FieldCard {
            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.totp_code), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (otp != null) TotpCode(otp, rememberTicker()) else Text(stringResource(R.string.totp_invalid), color = MaterialTheme.colorScheme.error)
                    val label = listOfNotNull(otp?.issuer?.takeIf { it.isNotBlank() }, otp?.account?.takeIf { it.isNotBlank() }).joinToString(" · ")
                    if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { totpSheet = true }) { PassIcon(R.drawable.ic_edit, stringResource(R.string.totp_change)) }
                IconButton(onClick = { edit.login = edit.login.copy(totp = "") }) { PassIcon(R.drawable.ic_delete, stringResource(R.string.totp_remove)) }
            }
        }
    }

    if (edit.kind == LoginKind.PASSKEY && edit.login.passkeys.isNotEmpty()) {
        SectionTitle(stringResource(R.string.passkeys), Modifier.padding(top = 4.dp))
        FieldCard {
            edit.login.passkeys.forEach { pk ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PassIcon(R.drawable.ic_passkey, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(pk.rpName.ifBlank { pk.rpId }, style = MaterialTheme.typography.bodyLarge)
                        val subtitle = listOf(pk.userName, pk.rpId).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                        if (subtitle.isNotEmpty()) {
                            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                }
            }
        }
    }

    SectionTitle(stringResource(R.string.websites), Modifier.padding(top = 4.dp))
    edit.uris.forEachIndexed { index, uri ->
        TextInput(
            value = uri,
            onValueChange = { edit.uris[index] = it },
            label = stringResource(if (uri.startsWith("androidapp://")) R.string.app else R.string.website),
            keyboardType = KeyboardType.Uri,
            trailing = {
                IconButton(onClick = { if (edit.uris.size > 1) edit.uris.removeAt(index) else edit.uris[0] = "" }) {
                    PassIcon(R.drawable.ic_close, stringResource(R.string.remove))
                }
            },
        )
    }
    TextButton(onClick = { edit.uris.add("") }) {
        PassIcon(R.drawable.ic_add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.add_website))
    }

    if (generator) {
        ModalBottomSheet(onDismissRequest = { generator = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            GeneratorPanel(onUse = {
                edit.login = edit.login.copy(password = it)
                generator = false
            })
        }
    }
    if (totpSheet) {
        ModalBottomSheet(onDismissRequest = { totpSheet = false }) {
            Text(stringResource(R.string.totp_add), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, end = 24.dp))
            Text(
                stringResource(R.string.totp_add_text),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 8.dp),
            )
            SheetOption(R.drawable.ic_qr_scan, stringResource(R.string.totp_scan)) {
                totpSheet = false
                scanning = true
            }
            SheetOption(R.drawable.ic_image, stringResource(R.string.totp_image)) {
                totpSheet = false
                app.app.autoLock.allowLeaving()
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
            SheetOption(R.drawable.ic_keyboard, stringResource(R.string.totp_key)) {
                totpSheet = false
                typingKey = true
            }
            Spacer(Modifier.height(24.dp))
        }
    }
    if (scanning) {
        QrScanDialog(
            onResult = { text ->
                if (Totp.parseAll(text).size > 1) {
                    scanning = false
                    app.say(multiTotp)
                    true
                } else if (edit.setTotp(text)) {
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
                TextButton(onClick = { if (edit.setTotp(key)) typingKey = false else invalid = true }, enabled = key.isNotBlank()) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { typingKey = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun SheetOption(icon: Int, text: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(text) },
        leadingContent = { PassIcon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

@Composable
private fun CardEditor(edit: EditState) {
    val c = edit.card
    TextInput(c.holder, { edit.card = c.copy(holder = it) }, stringResource(R.string.card_holder), capitalize = true)
    PasswordField(
        value = c.number,
        onValueChange = { v -> edit.card = edit.card.copy(number = v.filter { it.isDigit() || it == ' ' }) },
        label = stringResource(R.string.card_number),
        imeAction = ImeAction.Next,
    )
    TextInput(
        c.brand,
        { edit.card = edit.card.copy(brand = it) },
        stringResource(R.string.card_brand) + cardBrand(c.number).takeIf { it.isNotEmpty() && c.brand.isBlank() }?.let { " ($it)" }.orEmpty(),
        capitalize = true,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextInput(c.expMonth, { v -> edit.card = edit.card.copy(expMonth = v.filter(Char::isDigit).take(2)) }, stringResource(R.string.card_month), Modifier.weight(1f), KeyboardType.Number)
        TextInput(c.expYear, { v -> edit.card = edit.card.copy(expYear = v.filter(Char::isDigit).take(4)) }, stringResource(R.string.card_year), Modifier.weight(1f), KeyboardType.Number)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PasswordField(c.code, { v -> edit.card = edit.card.copy(code = v.filter(Char::isDigit).take(4)) }, stringResource(R.string.card_code), Modifier.weight(1f), imeAction = ImeAction.Next)
        PasswordField(c.pin, { v -> edit.card = edit.card.copy(pin = v.filter(Char::isDigit).take(12)) }, stringResource(R.string.card_pin), Modifier.weight(1f), imeAction = ImeAction.Next)
    }
}

@Composable
private fun IdentityEditor(edit: EditState) {
    val i = edit.identity
    fun set(change: (Identity) -> Identity) {
        edit.identity = change(edit.identity)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextInput(i.title, { v -> set { it.copy(title = v) } }, stringResource(R.string.identity_title), Modifier.weight(0.6f), capitalize = true)
        TextInput(i.firstName, { v -> set { it.copy(firstName = v) } }, stringResource(R.string.identity_first), Modifier.weight(1.4f), capitalize = true)
    }
    TextInput(i.middleName, { v -> set { it.copy(middleName = v) } }, stringResource(R.string.identity_middle), capitalize = true)
    TextInput(i.lastName, { v -> set { it.copy(lastName = v) } }, stringResource(R.string.identity_last), capitalize = true)
    TextInput(i.email, { v -> set { it.copy(email = v) } }, stringResource(R.string.identity_email), keyboardType = KeyboardType.Email)
    TextInput(i.phone, { v -> set { it.copy(phone = v) } }, stringResource(R.string.identity_phone), keyboardType = KeyboardType.Phone)
    TextInput(i.company, { v -> set { it.copy(company = v) } }, stringResource(R.string.identity_company), capitalize = true)
    TextInput(i.address1, { v -> set { it.copy(address1 = v) } }, stringResource(R.string.identity_address1), capitalize = true)
    TextInput(i.address2, { v -> set { it.copy(address2 = v) } }, stringResource(R.string.identity_address2), capitalize = true)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextInput(i.city, { v -> set { it.copy(city = v) } }, stringResource(R.string.identity_city), Modifier.weight(1f), capitalize = true)
        TextInput(i.state, { v -> set { it.copy(state = v) } }, stringResource(R.string.identity_state), Modifier.weight(1f), capitalize = true)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        TextInput(i.postalCode, { v -> set { it.copy(postalCode = v) } }, stringResource(R.string.identity_postal), Modifier.weight(1f))
        TextInput(i.country, { v -> set { it.copy(country = v) } }, stringResource(R.string.identity_country), Modifier.weight(1f), capitalize = true)
    }
    TextInput(i.username, { v -> set { it.copy(username = v) } }, stringResource(R.string.username))
    PasswordField(i.passport, { v -> set { it.copy(passport = v) } }, stringResource(R.string.identity_passport), imeAction = ImeAction.Next)
    PasswordField(i.license, { v -> set { it.copy(license = v) } }, stringResource(R.string.identity_license), imeAction = ImeAction.Next)
    PasswordField(i.nationalId, { v -> set { it.copy(nationalId = v) } }, stringResource(R.string.identity_national_id), imeAction = ImeAction.Next)
}

@Composable
private fun CustomFieldsEditor(edit: EditState) {
    if (edit.fields.isNotEmpty()) SectionTitle(stringResource(R.string.custom_fields), Modifier.padding(top = 4.dp))
    edit.fields.forEachIndexed { index, field ->
        FieldCard {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextInput(field.name, { edit.fields[index] = field.copy(name = it) }, stringResource(R.string.field_name), Modifier.weight(1f), capitalize = true)
                    IconButton(onClick = { edit.fields.removeAt(index) }) { PassIcon(R.drawable.ic_delete, stringResource(R.string.remove)) }
                }
                if (field.hidden) {
                    PasswordField(field.value, { edit.fields[index] = field.copy(value = it) }, stringResource(R.string.field_value), imeAction = ImeAction.Next)
                } else {
                    TextInput(field.value, { edit.fields[index] = field.copy(value = it) }, stringResource(R.string.field_value))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.field_hidden), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Switch(checked = field.hidden, onCheckedChange = { edit.fields[index] = field.copy(hidden = it) })
                }
            }
        }
    }
    TextButton(onClick = { edit.fields.add(CustomField("", "")) }) {
        PassIcon(R.drawable.ic_add, null, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.add_field))
    }
}
