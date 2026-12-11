package `in`.bipul.passman.ui.vault

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.security.BiometricUnlock
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.Tab
import `in`.bipul.passman.ui.components.EmptyState
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.components.typeIcon
import `in`.bipul.passman.ui.components.typeName
import `in`.bipul.passman.ui.generator.GeneratorTab
import `in`.bipul.passman.ui.health.HealthTab
import `in`.bipul.passman.ui.settings.SettingsTab
import `in`.bipul.passman.ui.settings.rememberAutofillStatus
import `in`.bipul.passman.ui.settings.rememberBiometricSetup
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.ui.transfer.Transfer
import `in`.bipul.passman.ui.transfer.TransferDialogs
import `in`.bipul.passman.ui.transfer.rememberTransfer
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.VaultState
import java.text.Normalizer

enum class Filter { ALL, FAVORITES, LOGINS, NOTES, CARDS, IDENTITIES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(state: VaultState.Open, prefs: Preferences) {
    val app = LocalAppState.current
    val transfer = rememberTransfer { (app.vault.current as? VaultState.Open)?.contents?.items.orEmpty() }
    var newItem by remember { mutableStateOf(false) }
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        snackbarHost = { SnackbarHost(app.snackbar) },
        floatingActionButton = {
            if (app.nav.tab == Tab.VAULT && state.active.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { newItem = true },
                    icon = { PassIcon(R.drawable.ic_add, null) },
                    text = { Text(stringResource(R.string.new_item)) },
                )
            }
        },
        bottomBar = {
            NavigationBar {
                for (tab in Tab.entries) {
                    NavigationBarItem(
                        selected = app.nav.tab == tab,
                        onClick = { app.nav.tab = tab },
                        icon = { PassIcon(tabIcon(tab), null) },
                        label = { Text(stringResource(tabLabel(tab))) },
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when (app.nav.tab) {
                Tab.VAULT -> VaultTab(state, prefs, transfer, onNewItem = { newItem = true })
                Tab.GENERATOR -> GeneratorTab()
                Tab.HEALTH -> HealthTab(state)
                Tab.SETTINGS -> SettingsTab(state, prefs, transfer)
            }
        }
    }
    TransferDialogs(transfer)
    if (newItem) {
        ModalBottomSheet(onDismissRequest = { newItem = false }) {
            Text(stringResource(R.string.new_item), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 24.dp, bottom = 8.dp))
            for (type in ItemType.entries) {
                ListItem(
                    headlineContent = { Text(typeName(type)) },
                    supportingContent = { Text(stringResource(typeHint(type))) },
                    leadingContent = { Tile(Depth.typeColor(type), 40.dp) { PassIcon(typeIcon(type), null, Modifier.size(22.dp), tint = androidx.compose.ui.graphics.Color.White) } },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
                    modifier = Modifier.clickable(onClick = {
                        newItem = false
                        app.nav.push(Screen.Edit(null, type))
                    }),
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun tabIcon(tab: Tab) = when (tab) {
    Tab.VAULT -> R.drawable.ic_vault
    Tab.GENERATOR -> R.drawable.ic_casino
    Tab.HEALTH -> R.drawable.ic_health
    Tab.SETTINGS -> R.drawable.ic_settings
}

private fun tabLabel(tab: Tab) = when (tab) {
    Tab.VAULT -> R.string.tab_vault
    Tab.GENERATOR -> R.string.tab_generator
    Tab.HEALTH -> R.string.tab_health
    Tab.SETTINGS -> R.string.tab_settings
}

private fun typeHint(type: ItemType) = when (type) {
    ItemType.LOGIN -> R.string.type_login_hint
    ItemType.NOTE -> R.string.type_note_hint
    ItemType.CARD -> R.string.type_card_hint
    ItemType.IDENTITY -> R.string.type_identity_hint
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultTab(state: VaultState.Open, prefs: Preferences, transfer: Transfer, onNewItem: () -> Unit) {
    val app = LocalAppState.current
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var folder by rememberSaveable { mutableStateOf("") }
    val results = remember(state.revision, query, filter, folder) { search(state.active, query, filter, folder) }
    val browsing = query.isBlank() && filter == Filter.ALL && folder.isEmpty()
    val favorites = remember(results, browsing) { if (browsing) results.filter { it.favorite } else emptyList() }
    Column(Modifier.fillMaxSize()) {
        SearchHeader(query, onQuery = { query = it }, onLock = { app.vault.lock() })
        if (state.active.isNotEmpty()) {
            Filters(filter, onFilter = { filter = it }, folder, state.folders, onFolder = { folder = it })
        }
        if (state.active.isEmpty()) {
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
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            if (browsing && !prefs.checklistDismissed) item(key = "checklist") { Checklist(transfer, empty = false) }
            if (results.isEmpty()) {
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

@Composable
private fun SearchHeader(query: String, onQuery: (String) -> Unit, onLock: () -> Unit) {
    Row(
        Modifier
            .statusBarsPadding()
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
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
                        Text(stringResource(R.string.search_hint), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        IconButton(onClick = onLock) { PassIcon(R.drawable.ic_lock, stringResource(R.string.lock_now)) }
    }
}

@Composable
private fun Filters(filter: Filter, onFilter: (Filter) -> Unit, folder: String, folders: List<String>, onFolder: (String) -> Unit) {
    var folderMenu by remember { mutableStateOf(false) }
    Row(
        Modifier
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (f in Filter.entries) {
            FilterChip(selected = filter == f, onClick = { onFilter(if (filter == f) Filter.ALL else f) }, label = { Text(stringResource(filterLabel(f))) })
        }
        if (folders.isNotEmpty()) {
            Box {
                FilterChip(
                    selected = folder.isNotEmpty(),
                    onClick = { folderMenu = true },
                    label = { Text(folder.ifEmpty { stringResource(R.string.folder) }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
        }
    }
}

private fun filterLabel(f: Filter) = when (f) {
    Filter.ALL -> R.string.filter_all
    Filter.FAVORITES -> R.string.favorites
    Filter.LOGINS -> R.string.filter_logins
    Filter.NOTES -> R.string.filter_notes
    Filter.CARDS -> R.string.filter_cards
    Filter.IDENTITIES -> R.string.filter_identities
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
    val numberLabel = stringResource(R.string.card_number)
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
    ItemType.LOGIN -> item.login.username.ifEmpty { item.login.uris.firstOrNull().orEmpty() }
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

/** The items matching [query] (any word of their name, username, websites, folder, notes…), A–Z. */
fun search(items: List<Item>, query: String, filter: Filter, folder: String): List<Item> {
    val words = stripAccents(query.trim().lowercase()).split(Regex("\\s+")).filter { it.isNotEmpty() }
    return items.asSequence()
        .filter {
            when (filter) {
                Filter.ALL -> true
                Filter.FAVORITES -> it.favorite
                Filter.LOGINS -> it.type == ItemType.LOGIN
                Filter.NOTES -> it.type == ItemType.NOTE
                Filter.CARDS -> it.type == ItemType.CARD
                Filter.IDENTITIES -> it.type == ItemType.IDENTITY
            }
        }
        .filter { folder.isEmpty() || it.folder.trim().equals(folder, ignoreCase = true) }
        .filter { item ->
            if (words.isEmpty()) return@filter true
            val text = stripAccents(
                listOf(
                    item.name, item.folder, item.notes, item.login.username, item.login.uris.joinToString(" "),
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
    val biometric = rememberBiometricSetup()
    val backup by app.app.backup.states.collectAsState()
    val steps = buildList {
        if (autofill.supported && !autofill.enabled) add(Triple(R.drawable.ic_keyboard, R.string.step_autofill, autofill.turnOn))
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
