package `in`.bipul.passman.ui.settings

import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import `in`.bipul.passman.R
import `in`.bipul.passman.exchange.CredentialExchange
import `in`.bipul.passman.formats.ImportSource
import `in`.bipul.passman.ui.LocalAppState
import `in`.bipul.passman.ui.Screen
import `in`.bipul.passman.ui.components.BackTopBar
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.SearchPill
import `in`.bipul.passman.ui.components.SectionTitle
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.transfer.Transfer
import `in`.bipul.passman.ui.transfer.TransferDialogs
import `in`.bipul.passman.ui.transfer.rememberTransfer
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.Passkey
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Date

/** Copying passwords, passkeys and 2FA codes from and to other password managers on the phone. */
@Stable
class Exchange internal constructor(private val scope: CoroutineScope, private val run: suspend () -> Unit) {
    /** A message to show in a dialog (a string resource), after a transfer couldn't run. */
    internal var notice by mutableStateOf<Int?>(null)

    /** What exactly went wrong, shown under [notice]. */
    internal var detail by mutableStateOf<String?>(null)

    /** The "copy to another app" dialog is open. */
    internal var offering by mutableStateOf(false)

    /** Until when other apps may copy from PassManager (0: they can't). */
    internal var offeredUntil by mutableLongStateOf(0L)

    /** Copies from another app the user picks on Android's selector, then shows the usual import preview. */
    fun copyFrom() {
        scope.launch { run() }
    }

    fun copyTo() {
        offering = true
    }
}

@Composable
fun rememberExchange(transfer: Transfer): Exchange {
    val app = LocalAppState.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    val exchange = remember {
        lateinit var self: Exchange
        self = Exchange(scope) {
            val host = activity ?: return@Exchange
            app.app.autoLock.allowLeaving()
            when (val result = CredentialExchange.importFrom(host)) {
                is CredentialExchange.ImportOutcome.Items -> transfer.show(ImportSource.CREDENTIAL_EXCHANGE, result.items, null, result.from)
                CredentialExchange.ImportOutcome.Cancelled -> Unit
                CredentialExchange.ImportOutcome.NothingOffered -> {
                    self.detail = null
                    self.notice = R.string.exchange_nothing_offered
                }
                is CredentialExchange.ImportOutcome.Failed -> {
                    self.detail = result.reason
                    self.notice = R.string.exchange_failed
                }
            }
        }
        self
    }
    return exchange
}

/** The dialogs of [exchange]; place once, next to the screen that uses it. */
@Composable
fun ExchangeDialogs(exchange: Exchange) {
    val app = LocalAppState.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    exchange.notice?.let { text ->
        AlertDialog(
            onDismissRequest = { exchange.notice = null },
            icon = { PassIcon(R.drawable.ic_warning, null) },
            title = { Text(stringResource(R.string.exchange_section)) },
            text = {
                Column {
                    Text(stringResource(text))
                    exchange.detail?.let {
                        Spacer(Modifier.height(12.dp))
                        Text(stringResource(R.string.exchange_detail, it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { exchange.notice = null }) { Text(stringResource(R.string.ok)) } },
        )
    }
    if (exchange.offering) {
        val until = remember(exchange.offering, exchange.offeredUntil) { CredentialExchange.offeredUntil(context) }
        val ready = stringResource(R.string.exchange_offer_ready)
        var working by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { exchange.offering = false },
            icon = { PassIcon(R.drawable.ic_upload, null) },
            title = { Text(stringResource(R.string.exchange_copy_to)) },
            text = {
                Column {
                    Text(stringResource(R.string.exchange_offer_text))
                    if (until > 0) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.exchange_offered_until, DateFormat.getTimeFormat(context).format(Date(until))),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            },
            confirmButton = {
                if (until > 0) {
                    TextButton(onClick = { exchange.offering = false }) { Text(stringResource(R.string.close)) }
                } else {
                    TextButton(
                        enabled = !working,
                        onClick = {
                            working = true
                            scope.launch {
                                val problem = CredentialExchange.offer(context)
                                working = false
                                exchange.offeredUntil = CredentialExchange.offeredUntil(context)
                                exchange.offering = false
                                if (problem == null) {
                                    app.say(ready)
                                } else {
                                    exchange.detail = problem
                                    exchange.notice = R.string.exchange_failed
                                }
                            }
                        },
                    ) { Text(stringResource(R.string.exchange_offer_allow)) }
                }
            },
            dismissButton = {
                if (until > 0) {
                    TextButton(onClick = {
                        scope.launch {
                            CredentialExchange.withdraw(context)
                            exchange.offeredUntil = 0L
                            exchange.offering = false
                        }
                    }) { Text(stringResource(R.string.exchange_offer_stop)) }
                } else {
                    TextButton(onClick = { exchange.offering = false }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
}

/**
 * Everything about passkeys in one place: the vault's passkeys (searchable), whether PassManager is the
 * phone's passkey provider, and copying from and to other password managers.
 */
@Composable
fun PasskeysScreen(state: VaultState.Open) {
    val app = LocalAppState.current
    val status = rememberPasskeyStatus()
    val transfer = rememberTransfer { (app.vault.current as? VaultState.Open)?.contents?.items.orEmpty() }
    val exchange = rememberExchange(transfer)
    var query by rememberSaveable { mutableStateOf("") }
    val all = remember(state.revision) {
        state.active.flatMap { item -> item.login.passkeys.map { item to it } }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { (item, p) -> p.rpName.ifBlank { item.name } })
    }
    val shown = remember(all, query) {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        all.filter { (item, p) ->
            val text = listOf(item.name, p.rpName, p.rpId, p.userName, p.userDisplayName, item.folder).joinToString(" ").lowercase()
            words.all { it in text }
        }
    }
    Scaffold(
        topBar = { BackTopBar(title = stringResource(R.string.passkeys), onBack = { app.nav.pop() }) },
        snackbarHost = { SnackbarHost(app.snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (all.isNotEmpty()) SearchPill(query, { query = it }, stringResource(R.string.search_passkeys))
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = padding.calculateBottomPadding() + 32.dp)) {
                if (query.isBlank()) {
                    item(key = "provider") { ProviderCard(status) }
                    item(key = "move-title") { SectionTitle(stringResource(R.string.exchange_section)) }
                    item(key = "move") {
                        Group {
                            Setting(R.drawable.ic_download, stringResource(R.string.exchange_copy_from), stringResource(R.string.exchange_copy_from_text)) { exchange.copyFrom() }
                            Setting(R.drawable.ic_upload, stringResource(R.string.exchange_copy_to), stringResource(R.string.exchange_copy_to_text)) { exchange.copyTo() }
                        }
                        Text(
                            stringResource(R.string.exchange_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                    item(key = "list-title") { SectionTitle(stringResource(R.string.passkeys_list_title, all.size)) }
                }
                when {
                    all.isEmpty() -> item(key = "empty") {
                        Text(
                            stringResource(R.string.passkeys_list_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                        )
                    }
                    shown.isEmpty() -> item(key = "none") {
                        Text(
                            stringResource(R.string.no_results),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
                        )
                    }
                    else -> items(shown, key = { (item, p) -> item.id + "/" + p.credentialId }) { (item, p) ->
                        PasskeyRow(item, p) { app.nav.push(Screen.Details(item.id)) }
                    }
                }
            }
        }
    }
    TransferDialogs(transfer)
    ExchangeDialogs(exchange)
}

@Composable
private fun ProviderCard(status: PasskeyStatus) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (status.enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tile(MaterialTheme.colorScheme.primary, 44.dp) { PassIcon(R.drawable.ic_passkey, null, Modifier.size(24.dp), tint = Color.White) }
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.passkeys_provider_title), style = MaterialTheme.typography.titleMedium)
                    Text(
                        stringResource(
                            when {
                                !status.supported -> R.string.setting_passkeys_unsupported
                                status.enabled -> R.string.setting_passkeys_on
                                else -> R.string.passkeys_provider_off
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (status.supported) {
                Spacer(Modifier.height(12.dp))
                FilledTonalButton(onClick = status.openSettings) {
                    Text(stringResource(if (status.enabled) R.string.passkey_open_settings else R.string.passkeys_turn_on))
                }
            }
        }
    }
}

@Composable
private fun PasskeyRow(item: Item, passkey: Passkey, onClick: () -> Unit) {
    val account = passkey.userName.ifBlank { passkey.userDisplayName.ifBlank { item.login.username } }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Tile(MaterialTheme.colorScheme.secondaryContainer, 40.dp) {
            PassIcon(R.drawable.ic_passkey, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(passkey.rpName.ifBlank { item.name }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOf(account, passkey.rpId).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        PassIcon(R.drawable.ic_chevron_right, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
