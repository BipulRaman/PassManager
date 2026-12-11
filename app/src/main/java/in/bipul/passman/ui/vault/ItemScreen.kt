package `in`.bipul.passman.ui.vault

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.net.toUri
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.ConfirmDialog
import `in`.bipul.passman.ui.components.FieldCard
import `in`.bipul.passman.ui.components.FieldRow
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.strengthLabel
import `in`.bipul.passman.ui.components.kindIcon
import `in`.bipul.passman.ui.components.kindLabel
import `in`.bipul.passman.ui.components.kindName
import `in`.bipul.passman.ui.theme.Depth
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.Passkey
import java.text.DateFormat
import java.util.Date

/**
 * An item's page: every field, with copy buttons; secrets hidden until revealed. A login's page also
 * lists the separate password, 2FA code and passkey entries for the same account among [all].
 */
@Composable
fun ItemScreen(item: Item?, all: List<Item> = emptyList()) {
    val app = LocalAppState.current
    LaunchedEffect(item == null) { if (item == null) app.nav.pop() }
    if (item == null) return
    var menu by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    val movedToTrash = stringResource(R.string.moved_to_trash)
    Scaffold(
        topBar = {
            BackTopBar(title = "", onBack = { app.nav.pop() }) {
                if (!item.inTrash) {
                    IconButton(onClick = { app.launch { app.vault.setFavorite(item.id, !item.favorite) } }) {
                        PassIcon(
                            if (item.favorite) R.drawable.ic_star_filled else R.drawable.ic_star,
                            stringResource(if (item.favorite) R.string.unfavorite else R.string.favorite),
                            tint = if (item.favorite) Depth.Star else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { app.nav.push(Screen.Edit(item.id, item.type)) }) { PassIcon(R.drawable.ic_edit, stringResource(R.string.edit)) }
                    IconButton(onClick = { menu = true }) { PassIcon(R.drawable.ic_more_vert, stringResource(R.string.cd_more)) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.duplicate)) },
                            leadingIcon = { PassIcon(R.drawable.ic_copy, null) },
                            onClick = {
                                menu = false
                                val copy = item.copy(id = Item.newId(), name = item.name + " " + app.app.getString(R.string.copy_suffix), favorite = false)
                                app.launch {
                                    app.vault.save(copy)
                                    app.nav.replace(Screen.Details(copy.id))
                                }
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.move_to_trash)) },
                            leadingIcon = { PassIcon(R.drawable.ic_delete, null) },
                            onClick = {
                                menu = false
                                app.launch {
                                    app.vault.trash(setOf(item.id))
                                    app.nav.pop()
                                    app.undoable(movedToTrash) { app.vault.restore(setOf(item.id)) }
                                }
                            },
                        )
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item { Heading(item) }
            if (item.inTrash) {
                item {
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.padding(16.dp)) {
                            Text(stringResource(R.string.in_trash_text), color = MaterialTheme.colorScheme.onErrorContainer)
                            Spacer(Modifier.height(12.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { app.launch { app.vault.restore(setOf(item.id)) } }) { Text(stringResource(R.string.restore)) }
                                OutlinedButton(onClick = { askDelete = true }) { Text(stringResource(R.string.delete_forever)) }
                            }
                        }
                    }
                }
            }
            when (item.type) {
                ItemType.LOGIN -> item { LoginFields(item) }
                ItemType.CARD -> item { CardFields(item) }
                ItemType.IDENTITY -> item { IdentityFields(item) }
                ItemType.NOTE -> Unit
            }
            if (item.type == ItemType.LOGIN && item.login.passkeys.isNotEmpty()) item { PasskeysSection(item) }
            if (item.type == ItemType.LOGIN && !item.inTrash) item { Related(item, relatedEntries(item, all)) }
            if (item.type == ItemType.LOGIN && item.login.uris.isNotEmpty()) item { Websites(item) }
            if (item.notes.isNotEmpty()) {
                item {
                    FieldCard {
                        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text(stringResource(R.string.notes), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(4.dp))
                            SelectionContainer { Text(item.notes, style = MaterialTheme.typography.bodyLarge) }
                        }
                    }
                }
            }
            if (item.fields.isNotEmpty()) {
                item {
                    FieldCard {
                        for (f in item.fields) FieldRow(f.name.ifBlank { stringResource(R.string.field) }, f.value, secret = f.hidden)
                    }
                }
            }
            if (item.type == ItemType.LOGIN && item.login.history.isNotEmpty()) item { History(item) }
            item { Footer(item) }
        }
    }
    if (askDelete) {
        ConfirmDialog(
            title = stringResource(R.string.delete_forever_title),
            text = stringResource(R.string.delete_forever_text, item.name),
            confirm = stringResource(R.string.delete),
            danger = true,
            onConfirm = {
                askDelete = false
                app.launch {
                    app.vault.deleteForever(setOf(item.id))
                    app.nav.pop()
                }
            },
            onDismiss = { askDelete = false },
        )
    }
}

@Composable
private fun Heading(item: Item) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        ItemTile(item, 72.dp)
        Spacer(Modifier.height(14.dp))
        Text(item.name, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AssistChip(onClick = {}, label = { Text(kindName(item.type, item.kind)) })
            if (item.folder.isNotBlank()) {
                AssistChip(onClick = {}, label = { Text(item.folder) }, leadingIcon = { PassIcon(R.drawable.ic_folder, null, Modifier.size(18.dp)) })
            }
        }
    }
}

@Composable
private fun LoginFields(item: Item) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val now = rememberTicker()
    val strength = remember(item.login.password) { StrengthMeter.get(context).estimate(item.login.password) }
    val otp = remember(item.login.totp) { Totp.parse(item.login.totp) }
    val kind = item.kind
    if (item.login.username.isBlank() && kind != LoginKind.PASSWORD && kind != LoginKind.TOTP) return
    FieldCard {
        FieldRow(stringResource(if (kind == LoginKind.TOTP) R.string.auth_account_optional else R.string.username), item.login.username)
        if (kind == LoginKind.PASSWORD) {
            FieldRow(
                stringResource(R.string.password),
                item.login.password,
                secret = true,
                extra = {
                    Text(strengthLabel(strength), style = MaterialTheme.typography.labelSmall, color = Depth.strength(strength.level))
                },
            )
        }
        if (kind == LoginKind.TOTP) {
            if (item.login.username.isNotBlank()) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            if (otp != null) {
                val label = stringResource(R.string.totp_code)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(2.dp))
                        TotpCode(otp, now)
                    }
                    IconButton(onClick = { app.copy(label, Totp.code(otp), secret = true) }) { PassIcon(R.drawable.ic_copy, stringResource(R.string.cd_copy, label)) }
                }
            } else {
                FieldRow(stringResource(R.string.totp_secret), item.login.totp, secret = true)
            }
        }
    }
}

/**
 * The other entries for the same account: passwords, 2FA codes and passkeys are kept apart, so a
 * login's page links to the others for the same site (and username, when both have one).
 */
internal fun relatedEntries(item: Item, all: List<Item>): List<Item> {
    if (item.type != ItemType.LOGIN) return emptyList()
    fun sites(i: Item) = i.login.uris.mapNotNullTo(HashSet()) { Domains.hostOf(it)?.removePrefix("www.") ?: Domains.appOf(it)?.let { app -> "app:$app" } }
    val mine = sites(item)
    val name = item.name.trim().lowercase()
    val user = item.login.username.trim().lowercase()
    return all.filter { other ->
        other.id != item.id && other.type == ItemType.LOGIN && !other.inTrash && other.kind != item.kind &&
            (sites(other).any { it in mine } || (name.isNotEmpty() && other.name.trim().equals(name, ignoreCase = true))) &&
            (user.isEmpty() || other.login.username.isBlank() || other.login.username.trim().equals(user, ignoreCase = true))
    }.sortedWith(compareBy({ it.kind.ordinal }, { it.name.lowercase() }))
}

@Composable
private fun Related(item: Item, related: List<Item>) {
    val app = LocalAppState.current
    val canAddCode = item.kind == LoginKind.PASSWORD && related.none { it.kind == LoginKind.TOTP }
    if (related.isEmpty() && !canAddCode) return
    Column {
        if (related.isNotEmpty()) {
            Text(
                stringResource(R.string.related_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp, bottom = 6.dp),
            )
            FieldCard {
                related.forEachIndexed { index, other ->
                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    Row(
                        Modifier.fillMaxWidth().clickable { app.nav.push(Screen.Details(other.id)) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PassIcon(kindIcon(other.kind), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.size(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(kindLabel(other.kind)), style = MaterialTheme.typography.bodyLarge)
                            val sub = listOf(other.name, other.login.username).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                            if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        PassIcon(R.drawable.ic_chevron_right, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (canAddCode) {
            TextButton(
                onClick = { app.nav.push(Screen.Edit(null, ItemType.LOGIN, item.folder, startTotp = true, from = item.id)) },
                modifier = Modifier.padding(top = 2.dp),
            ) {
                PassIcon(R.drawable.ic_timer, null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.totp_add_separate))
            }
        }
    }
}
@Composable
private fun PasskeysSection(item: Item) {
    val app = LocalAppState.current
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    var deleting by remember { mutableStateOf<Passkey?>(null) }
    val deletedMsg = stringResource(R.string.passkey_deleted)
    FieldCard {
        item.login.passkeys.forEachIndexed { index, pk ->
            if (index > 0) {
                HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PassIcon(R.drawable.ic_passkey, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.size(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        pk.rpName.ifBlank { pk.rpId },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val userLine = listOf(pk.userName, pk.rpId)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" · ")
                    if (userLine.isNotEmpty()) {
                        Text(userLine, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    val usage = if (pk.lastUsed > 0) {
                        stringResource(R.string.passkey_last_used, format.format(Date(pk.lastUsed)))
                    } else if (pk.created > 0) {
                        stringResource(R.string.created_on, format.format(Date(pk.created)))
                    } else {
                        stringResource(R.string.passkey_never_used)
                    }
                    Text(usage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (!item.inTrash) {
                    IconButton(onClick = { deleting = pk }) {
                        PassIcon(R.drawable.ic_delete, stringResource(R.string.delete), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    deleting?.let { pk ->
        ConfirmDialog(
            title = stringResource(R.string.passkey_delete_title),
            text = stringResource(R.string.passkey_delete_text, pk.rpName.ifBlank { pk.rpId }),
            confirm = stringResource(R.string.delete),
            danger = true,
            onConfirm = {
                deleting = null
                // A passkey is its entry: deleting it moves the entry to the Trash (restorable for 30 days).
                app.launch {
                    app.vault.trash(setOf(item.id))
                    app.nav.pop()
                    app.undoable(deletedMsg) { app.vault.restore(setOf(item.id)) }
                }
            },
            onDismiss = { deleting = null },
        )
    }
}

@Composable
private fun Websites(item: Item) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val cannotOpen = stringResource(R.string.cannot_open)
    FieldCard {
        for (uri in item.login.uris) {
            val host = Domains.hostOf(uri)
            val pkg = Domains.appOf(uri)
            val label = stringResource(if (pkg != null) R.string.app else R.string.website)
            FieldRow(
                label = label,
                value = host?.let { uri } ?: pkg?.let { appLabel(context, it) } ?: uri,
                leading = { PassIcon(if (pkg != null) R.drawable.ic_apps else R.drawable.ic_web, null, tint = MaterialTheme.colorScheme.primary) },
                onClick = {
                    val intent = when {
                        host != null -> Intent(Intent.ACTION_VIEW, (if (uri.contains("://")) uri else "https://$uri").toUri())
                        pkg != null -> context.packageManager.getLaunchIntentForPackage(pkg)
                        else -> null
                    }
                    try {
                        if (intent == null) app.say(cannotOpen) else context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: ActivityNotFoundException) {
                        app.say(cannotOpen)
                    }
                },
            )
        }
    }
}

/** An app's name, as the launcher shows it; its package name if it isn't installed. */
fun appLabel(context: android.content.Context, packageName: String): String = try {
    val pm = context.packageManager
    pm.getApplicationInfo(packageName, 0).loadLabel(pm).toString()
} catch (e: android.content.pm.PackageManager.NameNotFoundException) {
    packageName
}

@Composable
private fun CardFields(item: Item) {
    val c = item.card
    FieldCard {
        FieldRow(stringResource(R.string.card_holder), c.holder)
        FieldRow(stringResource(R.string.card_number), c.number, secret = true, monospace = true)
        FieldRow(stringResource(R.string.card_brand), c.brand.ifBlank { cardBrand(c.number) })
        val expiry = listOf(c.expMonth.padStart(2, '0').takeIf { c.expMonth.isNotBlank() }, c.expYear.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" / ")
        FieldRow(stringResource(R.string.card_expiry), expiry)
        FieldRow(stringResource(R.string.card_code), c.code, secret = true)
        FieldRow(stringResource(R.string.card_pin), c.pin, secret = true)
    }
}

@Composable
private fun IdentityFields(item: Item) {
    val i = item.identity
    val address = listOf(i.address1, i.address2, listOf(i.city, i.state, i.postalCode).filter { it.isNotBlank() }.joinToString(" "), i.country)
        .filter { it.isNotBlank() }.joinToString("\n")
    FieldCard {
        FieldRow(stringResource(R.string.identity_name), i.fullName)
        FieldRow(stringResource(R.string.identity_email), i.email)
        FieldRow(stringResource(R.string.identity_phone), i.phone)
        FieldRow(stringResource(R.string.identity_address), address)
        FieldRow(stringResource(R.string.identity_company), i.company)
        FieldRow(stringResource(R.string.username), i.username)
        FieldRow(stringResource(R.string.identity_passport), i.passport, secret = true)
        FieldRow(stringResource(R.string.identity_license), i.license, secret = true)
        FieldRow(stringResource(R.string.identity_national_id), i.nationalId, secret = true)
    }
}

@Composable
private fun History(item: Item) {
    var open by remember { mutableStateOf(false) }
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column {
        TextButton(onClick = { open = !open }) {
            PassIcon(R.drawable.ic_history, null, Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.password_history, item.login.history.size))
            PassIcon(if (open) R.drawable.ic_expand_less else R.drawable.ic_expand_more, null, Modifier.size(18.dp))
        }
        if (open) {
            FieldCard {
                for (old in item.login.history) {
                    FieldRow(stringResource(R.string.replaced_on, format.format(Date(old.replaced))), old.password, secret = true, copyLabel = stringResource(R.string.password))
                }
            }
        }
    }
}

@Composable
private fun Footer(item: Item) {
    val format = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (item.created > 0) Text(stringResource(R.string.created_on, format.format(Date(item.created))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (item.updated > 0) Text(stringResource(R.string.updated_on, format.format(Date(item.updated))), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
