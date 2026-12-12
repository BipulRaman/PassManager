package `in`.bipul.passman.ui.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.health.HealthReport
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.Tab
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.health.healthColor
import `in`.bipul.passman.ui.settings.BackupAlert
import `in`.bipul.passman.ui.settings.SettingsTab
import `in`.bipul.passman.ui.settings.rememberAutofillStatus
import `in`.bipul.passman.ui.settings.rememberBiometricSetup
import `in`.bipul.passman.ui.settings.rememberPasskeyStatus
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.ui.transfer.Transfer
import `in`.bipul.passman.ui.transfer.TransferDialogs
import `in`.bipul.passman.ui.transfer.rememberTransfer
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.VaultState
import java.text.Normalizer

/** What a list shows: the Vault tab picks one of [VAULT_TYPES]; the Notes and Cards tabs use [NOTES] and [CARDS]. */
enum class Filter { LOGINS, PASSKEYS, NOTES, CARDS }

/** The Vault tab's types, one shown at a time and never mixed (2FA codes, cards and notes have tabs of their own). */
private val VAULT_TYPES = listOf(Filter.LOGINS, Filter.PASSKEYS)

/** What the Vault tab lists: passwords and passkeys. 2FA codes, cards and notes each have their own tab. */
fun inVaultTab(item: Item): Boolean = item.type == ItemType.LOGIN && item.kind != LoginKind.TOTP

/** What the Notes tab lists: secure notes (and any identity an import brought in, so nothing is ever hidden). */
fun isNote(item: Item): Boolean = item.type == ItemType.NOTE || item.type == ItemType.IDENTITY

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: VaultState.Open, prefs: Preferences) {
    val app = LocalAppState.current
    val transfer = rememberTransfer { (app.vault.current as? VaultState.Open)?.contents?.items.orEmpty() }
    var newItem by remember { mutableStateOf(false) }
    var add2faSignal by remember { mutableIntStateOf(0) }
    val vaultItems = remember(state.revision) { state.active.filter(::inVaultTab) }
    val hasCards = remember(state.revision) { state.active.any { it.type == ItemType.CARD } }
    val hasNotes = remember(state.revision) { state.active.any(::isNote) }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(app.snackbar) },
        floatingActionButton = {
            when {
                app.nav.tab == Tab.VAULT && vaultItems.isNotEmpty() -> {
                    ExtendedFloatingActionButton(
                        onClick = { newItem = true },
                        icon = { PassIcon(R.drawable.ic_add, null) },
                        text = { Text(stringResource(R.string.new_item)) },
                    )
                }
                app.nav.tab == Tab.AUTHENTICATOR -> {
                    ExtendedFloatingActionButton(
                        onClick = { add2faSignal++ },
                        icon = { PassIcon(R.drawable.ic_qr_scan, null) },
                        text = { Text(stringResource(R.string.auth_add)) },
                    )
                }
                app.nav.tab == Tab.CARDS && hasCards -> {
                    ExtendedFloatingActionButton(
                        onClick = { app.nav.push(Screen.Edit(null, ItemType.CARD)) },
                        icon = { PassIcon(R.drawable.ic_add, null) },
                        text = { Text(stringResource(R.string.new_card)) },
                    )
                }
                app.nav.tab == Tab.NOTES && hasNotes -> {
                    ExtendedFloatingActionButton(
                        onClick = { app.nav.push(Screen.Edit(null, ItemType.NOTE)) },
                        icon = { PassIcon(R.drawable.ic_add, null) },
                        text = { Text(stringResource(R.string.new_note)) },
                    )
                }
            }
        },
        bottomBar = {
            NavigationBar {
                for (tab in Tab.entries) {
                    NavigationBarItem(
                        selected = app.nav.tab == tab,
                        onClick = { app.nav.tab = tab },
                        icon = { PassIcon(tabIcon(tab), null) },
                        label = { Text(stringResource(tabLabel(tab)), maxLines = 1) },
                    )
                }
            }
        },
    ) { padding ->
        // Every tab starts below the status bar, whose strip keeps the screen's solid background:
        // lists stop under the clock and icons instead of scrolling beneath them.
        Box(Modifier.fillMaxSize().padding(padding).statusBarsPadding()) {
            when (app.nav.tab) {
                Tab.VAULT -> VaultTab(
                    state = state,
                    vaultItems = vaultItems,
                    prefs = prefs,
                    transfer = transfer,
                    onNewItem = { newItem = true },
                )
                Tab.AUTHENTICATOR -> AuthenticatorTab(
                    state = state,
                    transfer = transfer,
                    openAddSignal = add2faSignal,
                    onAddSignalHandled = { add2faSignal = 0 },
                )
                Tab.CARDS -> CardsTab(state)
                Tab.NOTES -> NotesTab(state)
                Tab.SETTINGS -> SettingsTab(state, prefs, transfer)
            }
        }
    }
    TransferDialogs(transfer)
    if (newItem) {
        ModalBottomSheet(onDismissRequest = { newItem = false }) {
            Text(stringResource(R.string.new_item), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            ListItem(
                headlineContent = { Text(stringResource(R.string.kind_password)) },
                supportingContent = { Text(stringResource(R.string.type_login_hint)) },
                leadingContent = { Tile(Depth.typeColor(ItemType.LOGIN), 40.dp) { PassIcon(R.drawable.ic_password, null, Modifier.size(22.dp), tint = Color.White) } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable(onClick = {
                    newItem = false
                    app.nav.push(Screen.Edit(null, ItemType.LOGIN))
                }),
            )
            ListItem(
                headlineContent = { Text(stringResource(R.string.tab_generator)) },
                supportingContent = { Text(stringResource(R.string.new_generator_hint)) },
                leadingContent = {
                    Tile(MaterialTheme.colorScheme.tertiary, 40.dp) {
                        PassIcon(R.drawable.ic_casino, null, Modifier.size(22.dp), tint = Color.White)
                    }
                },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.clickable(onClick = {
                    newItem = false
                    app.nav.push(Screen.Generator)
                }),
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun tabIcon(tab: Tab) = when (tab) {
    Tab.VAULT -> R.drawable.ic_vault
    Tab.AUTHENTICATOR -> R.drawable.ic_timer
    Tab.CARDS -> R.drawable.ic_card
    Tab.NOTES -> R.drawable.ic_note
    Tab.SETTINGS -> R.drawable.ic_settings
}

private fun tabLabel(tab: Tab) = when (tab) {
    Tab.VAULT -> R.string.tab_vault
    Tab.AUTHENTICATOR -> R.string.tab_authenticator
    Tab.CARDS -> R.string.tab_cards
    Tab.NOTES -> R.string.tab_notes
    Tab.SETTINGS -> R.string.tab_settings
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultTab(
    state: VaultState.Open,
    vaultItems: List<Item>,
    prefs: Preferences,
    transfer: Transfer,
    onNewItem: () -> Unit,
) {
    val app = LocalAppState.current
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.LOGINS) }
    var folder by rememberSaveable { mutableStateOf("") }
    val passkeyStatus = rememberPasskeyStatus()
    val healthReport = remember(state.revision) { HealthReport.of(state.active, StrengthMeter.get(context)) }
    val ofType = remember(state.revision, filter) { search(vaultItems, "", filter, "") }
    val folders = remember(ofType) {
        ofType.map { it.folder.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.sortedWith(String.CASE_INSENSITIVE_ORDER)
    }
    val inFolder = folders.firstOrNull { it.equals(folder, ignoreCase = true) }.orEmpty()
    val results = remember(state.revision, query, filter, inFolder) { search(vaultItems, query, filter, inFolder) }
    val browsing = query.isBlank() && inFolder.isEmpty()
    val favorites = remember(results, browsing) { if (browsing) results.filter { it.favorite } else emptyList() }
    Column(Modifier.fillMaxSize()) {
        SearchHeader(
            query = query,
            onQuery = { query = it },
            hint = stringResource(searchHint(filter)),
            healthReport = healthReport,
            onHealthClick = { app.nav.push(Screen.Health) },
            onLock = { app.vault.lock() },
        )
        BackupAlert()
        if (vaultItems.isEmpty()) {
            Column(Modifier.fillMaxSize()) {
                if (!prefs.checklistDismissed) Checklist(transfer, empty = true)
                EmptyState(
                    icon = R.drawable.ic_vault,
                    title = stringResource(R.string.vault_empty_title),
                    text = stringResource(R.string.vault_empty_text),
                ) {
                    FilledTonalButton(onClick = onNewItem) { Text(stringResource(R.string.new_item)) }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = { transfer.import() }) { Text(stringResource(R.string.import_passwords)) }
                }
            }
            return@Column
        }
        TypeSelector(
            filter = filter,
            onFilter = {
                filter = it
                folder = ""
            },
            folder = inFolder,
            folders = folders,
            onFolder = { folder = it },
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (browsing && !prefs.checklistDismissed) item(key = "checklist") { Checklist(transfer, empty = false) }
            if (filter == Filter.PASSKEYS && ofType.isNotEmpty() && browsing) {
                item(key = "passkey-settings") {
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.passkey_open_settings)) },
                        supportingContent = { Text(stringResource(R.string.passkeys_settings_hint)) },
                        leadingContent = { PassIcon(R.drawable.ic_passkey, null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = { PassIcon(R.drawable.ic_chevron_right, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable { app.nav.push(Screen.Passkeys) },
                    )
                }
            }
            if (ofType.isEmpty() && filter == Filter.PASSKEYS) {
                item(key = "empty-$filter") {
                    EmptyState(
                        icon = R.drawable.ic_passkey,
                        title = stringResource(R.string.passkey_empty_title),
                        text = stringResource(if (passkeyStatus.supported) R.string.passkey_empty_text else R.string.passkey_empty_old_android),
                    ) {
                        FilledTonalButton(onClick = { app.nav.push(Screen.Passkeys) }) { Text(stringResource(R.string.passkey_open_settings)) }
                    }
                }
            } else if (ofType.isEmpty()) {
                item(key = "empty-$filter") {
                    EmptyState(
                        icon = R.drawable.ic_password,
                        title = stringResource(R.string.empty_passwords_title),
                        text = stringResource(R.string.empty_passwords_text),
                    ) {
                        FilledTonalButton(onClick = { app.nav.push(Screen.Edit(null, ItemType.LOGIN)) }) {
                            Text(stringResource(R.string.new_type, stringResource(R.string.kind_password).lowercase()))
                        }
                    }
                }
            } else if (results.isEmpty()) {
                item(key = "none") {
                    Text(
                        stringResource(R.string.no_results),
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (favorites.isNotEmpty()) {
                stickyHeader(key = "h-fav") { Header(stringResource(R.string.favorites)) }
                items(favorites, key = { "fav-" + it.id }) { ItemRow(it) }
            }
            val groups = results.groupBy { initialOf(it.name) }
            for ((letter, group) in groups) {
                stickyHeader(key = "h-$letter") { Header(letter) }
                items(group, key = { it.id }) { ItemRow(it) }
            }
        }
    }
}

private fun searchHint(filter: Filter) = when (filter) {
    Filter.LOGINS -> R.string.search_passwords
    Filter.PASSKEYS -> R.string.search_passkeys
    Filter.NOTES -> R.string.search_notes
    Filter.CARDS -> R.string.search_cards
}

@Composable
private fun SearchHeader(
    query: String,
    onQuery: (String) -> Unit,
    hint: String,
    healthReport: HealthReport,
    onHealthClick: () -> Unit,
    onLock: () -> Unit,
) {
    val healthTint = healthColor(healthReport, MaterialTheme.colorScheme.onSurfaceVariant)
    val healthDescription = if (healthReport.logins == 0) {
        stringResource(R.string.cd_vault_health)
    } else {
        stringResource(R.string.cd_vault_health_score, healthReport.score)
    }
    Row(
        Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.weight(1f).height(52.dp),
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                PassIcon(R.drawable.ic_search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(12.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(hint, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQuery,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQuery("") }) { PassIcon(R.drawable.ic_close, stringResource(R.string.cd_clear_search)) }
                }
            }
        }
        IconButton(onClick = onHealthClick) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(if (healthReport.logins == 0) Color.Transparent else healthTint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                PassIcon(R.drawable.ic_lightbulb, healthDescription, Modifier.size(21.dp), tint = healthTint)
            }
        }
        IconButton(onClick = onLock) { PassIcon(R.drawable.ic_lock, stringResource(R.string.lock_now)) }
    }
}

/** Passwords or Passkeys, one at a time and never mixed, plus a folder when there are folders. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TypeSelector(filter: Filter, onFilter: (Filter) -> Unit, folder: String, folders: List<String>, onFolder: (String) -> Unit) {
    var folderMenu by remember { mutableStateOf(false) }
    Column(Modifier.padding(horizontal = 16.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            VAULT_TYPES.forEachIndexed { index, f ->
                SegmentedButton(
                    selected = filter == f,
                    onClick = { onFilter(f) },
                    shape = SegmentedButtonDefaults.itemShape(index = index, count = VAULT_TYPES.size),
                    icon = {
                        SegmentedButtonDefaults.Icon(active = filter == f) {
                            PassIcon(if (f == Filter.PASSKEYS) R.drawable.ic_passkey else R.drawable.ic_password, null, Modifier.size(18.dp))
                        }
                    },
                    label = { Text(stringResource(filterLabel(f)), maxLines = 1) },
                )
            }
        }
        if (folders.isNotEmpty()) {
            Box(Modifier.padding(top = 4.dp)) {
                FilterChip(
                    selected = folder.isNotEmpty(),
                    onClick = { folderMenu = true },
                    label = { Text(folder.ifEmpty { stringResource(R.string.all_folders) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { PassIcon(R.drawable.ic_folder, null, Modifier.size(18.dp)) },
                    trailingIcon = { PassIcon(R.drawable.ic_expand_more, null, Modifier.size(18.dp)) },
                )
                DropdownMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.all_folders)) }, onClick = {
                        onFolder("")
                        folderMenu = false
                    })
                    for (name in folders) {
                        DropdownMenuItem(text = { Text(name) }, onClick = {
                            onFolder(name)
                            folderMenu = false
                        })
                    }
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun filterLabel(f: Filter) = when (f) {
    Filter.LOGINS -> R.string.filter_logins
    Filter.PASSKEYS -> R.string.filter_passkeys
    Filter.NOTES -> R.string.filter_notes
    Filter.CARDS -> R.string.filter_cards
}

@Composable
private fun Header(text: String) {
    Text(
        text,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(start = 24.dp, top = 12.dp, bottom = 4.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
fun ItemRow(item: Item, onClick: (() -> Unit)? = null, trailingCopy: Boolean = true) {
    val app = LocalAppState.current
    val passwordLabel = stringResource(R.string.password)
    val totpLabel = stringResource(R.string.totp_code)
    val numberLabel = stringResource(R.string.card_number)
    val otp = remember(item.login.totp) {
        if (item.type == ItemType.LOGIN && item.login.totp.isNotBlank()) Totp.parse(item.login.totp) else null
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick ?: { app.nav.push(Screen.Details(item.id)) })
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemTile(item)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (item.type == ItemType.LOGIN && item.login.passkeys.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    PassIcon(R.drawable.ic_passkey, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                }
                if (otp != null) {
                    Spacer(Modifier.width(6.dp))
                    PassIcon(R.drawable.ic_timer, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.tertiary)
                }
                if (item.favorite) {
                    Spacer(Modifier.width(6.dp))
                    PassIcon(R.drawable.ic_star_filled, null, Modifier.size(16.dp), tint = Depth.Star)
                }
            }
            val subtitle = subtitleOf(item)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (trailingCopy) {
            when {
                item.type == ItemType.LOGIN && item.login.password.isNotEmpty() ->
                    IconButton(onClick = { app.copy(passwordLabel, item.login.password, secret = true) }) {
                        PassIcon(R.drawable.ic_copy, stringResource(R.string.cd_copy, passwordLabel), tint = MaterialTheme.colorScheme.primary)
                    }
                item.type == ItemType.LOGIN && otp != null ->
                    IconButton(onClick = { app.copy(totpLabel, Totp.code(otp), secret = true) }) {
                        PassIcon(R.drawable.ic_copy, stringResource(R.string.cd_copy, totpLabel), tint = MaterialTheme.colorScheme.primary)
                    }
                item.type == ItemType.CARD && item.card.number.isNotEmpty() ->
                    IconButton(onClick = { app.copy(numberLabel, item.card.number.filter { it.isDigit() }, secret = true) }) {
                        PassIcon(R.drawable.ic_copy, stringResource(R.string.cd_copy, numberLabel), tint = MaterialTheme.colorScheme.primary)
                    }
            }
        }
    }
}

/** The line under an item's name: the username, the card's last digits, the person's name… */
@Composable
fun subtitleOf(item: Item): String = when (item.type) {
    ItemType.LOGIN -> item.login.username
        .ifEmpty { item.login.passkeys.firstOrNull()?.let { it.userName.ifEmpty { it.rpId } }.orEmpty() }
        .ifEmpty { item.login.uris.firstOrNull().orEmpty() }
    ItemType.NOTE -> stringResource(R.string.type_note)
    ItemType.CARD -> listOf(item.card.brand.ifBlank { cardBrand(item.card.number) }, lastDigits(item.card.number)).filter { it.isNotBlank() }.joinToString(" ")
    ItemType.IDENTITY -> item.identity.fullName.ifEmpty { item.identity.email }
}

fun lastDigits(number: String): String {
    val digits = number.filter { it.isDigit() }
    return if (digits.length >= 4) "•••• " + digits.takeLast(4) else ""
}

/** The card network, from its number's first digits. */
fun cardBrand(number: String): String {
    val d = number.filter { it.isDigit() }
    return when {
        d.startsWith("4") -> "Visa"
        d.length >= 2 && d.take(2).toInt() in 51..55 || d.length >= 4 && d.take(4).toInt() in 2221..2720 -> "Mastercard"
        d.startsWith("34") || d.startsWith("37") -> "American Express"
        d.startsWith("6011") || d.startsWith("65") -> "Discover"
        d.startsWith("35") -> "JCB"
        d.startsWith("36") || d.startsWith("30") || d.startsWith("38") -> "Diners Club"
        d.startsWith("60") || d.startsWith("81") || d.startsWith("82") || d.startsWith("508") -> "RuPay"
        d.startsWith("62") -> "UnionPay"
        else -> ""
    }
}

private fun initialOf(name: String): String {
    val c = stripAccents(name.trim()).firstOrNull()?.uppercaseChar() ?: return "#"
    return if (c.isLetter()) c.toString() else "#"
}

private fun stripAccents(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

/** The items matching [query] (any word of their name, username, passkeys, websites, folder, notes…), A–Z. */
fun search(items: List<Item>, query: String, filter: Filter, folder: String): List<Item> {
    val words = stripAccents(query.trim().lowercase()).split(Regex("\\s+")).filter { it.isNotEmpty() }
    return items.asSequence()
        .filter {
            when (filter) {
                Filter.LOGINS -> it.type == ItemType.LOGIN && it.kind == LoginKind.PASSWORD
                Filter.PASSKEYS -> it.type == ItemType.LOGIN && it.kind == LoginKind.PASSKEY
                Filter.NOTES -> isNote(it)
                Filter.CARDS -> it.type == ItemType.CARD
            }
        }
        .filter { folder.isEmpty() || it.folder.trim().equals(folder, ignoreCase = true) }
        .filter { item ->
            if (words.isEmpty()) return@filter true
            val passkeyText = item.login.passkeys.joinToString(" ") {
                listOf(it.rpId, it.rpName, it.userName, it.userDisplayName).joinToString(" ")
            }
            val text = stripAccents(
                listOf(
                    item.name, item.folder, item.notes, item.login.username, item.login.uris.joinToString(" "),
                    passkeyText,
                    item.card.holder, item.card.brand, item.card.number.filter { it.isDigit() }.takeLast(4),
                    item.identity.fullName, item.identity.email, item.identity.phone, item.identity.company,
                ).joinToString(" ").lowercase(),
            )
            words.all { it in text }
        }
        .sortedWith(compareBy<Item, String>(String.CASE_INSENSITIVE_ORDER) { stripAccents(it.name) }.thenBy { it.id })
        .toList()
}

/** "Get started": the steps that make PassManager useful, until done or closed. */
@Composable
private fun Checklist(transfer: Transfer, empty: Boolean) {
    val app = LocalAppState.current
    val autofill = rememberAutofillStatus()
    val passkeys = rememberPasskeyStatus()
    val biometric = rememberBiometricSetup()
    val backup by app.app.backup.states.collectAsState()
    val steps = buildList {
        if (autofill.supported && !autofill.enabled) add(Triple(R.drawable.ic_keyboard, R.string.step_autofill, autofill.turnOn))
        if (passkeys.supported && !passkeys.enabled) add(Triple(R.drawable.ic_passkey, R.string.step_passkeys, passkeys.openSettings))
        if (biometric.availability == BiometricUnlock.Availability.READY && !biometric.enabled) add(Triple(R.drawable.ic_fingerprint, R.string.step_biometric, biometric.turnOn))
        if (!backup.on) add(Triple(R.drawable.ic_backup, R.string.step_backup) { app.nav.push(Screen.Backup) })
        if (empty) add(Triple(R.drawable.ic_download, R.string.step_import) { transfer.import() })
    }
    if (steps.isEmpty()) return
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Row(Modifier.padding(start = 20.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.get_started), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
            IconButton(onClick = { app.settings.update { it.copy(checklistDismissed = true) } }) {
                PassIcon(R.drawable.ic_close, stringResource(R.string.cd_close), tint = MaterialTheme.colorScheme.onPrimaryContainer)
            }
        }
        for ((i, step) in steps.withIndex()) {
            if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.12f))
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = step.third)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PassIcon(step.first, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Spacer(Modifier.width(14.dp))
                Text(stringResource(step.second), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.weight(1f))
                PassIcon(R.drawable.ic_open_in_new, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f))
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}
