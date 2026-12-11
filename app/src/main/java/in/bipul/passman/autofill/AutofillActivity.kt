package `in`.bipul.passman.autofill

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.autofill.AutofillId
import android.view.autofill.AutofillManager
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.MainActivity
import `in`.bipul.passman.R
import `in`.bipul.passman.passApp
import `in`.bipul.passman.ui.components.ItemTile
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.lock.UnlockScreen
import `in`.bipul.passman.ui.theme.PassTheme
import `in`.bipul.passman.ui.vault.appLabel
import `in`.bipul.passman.ui.vault.search
import `in`.bipul.passman.ui.vault.Filter
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.VaultLockedException
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Autofill's own screen, opened from a suggestion: it unlocks the vault if needed, then either
 * lets the user pick the login to fill, or asks whether to save one typed into another app.
 */
class AutofillActivity : FragmentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        MainActivity.secureWindow(this, !passApp.settings.current.allowScreenshots)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        val target = readTarget(intent)
        if (target == null) {
            finish()
            return
        }
        val saving = intent.getStringExtra(EXTRA_MODE) == MODE_SAVE
        val usernameIds = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_USERNAME_IDS, AutofillId::class.java).orEmpty()
        val passwordIds = IntentCompat.getParcelableArrayListExtra(intent, EXTRA_PASSWORD_IDS, AutofillId::class.java).orEmpty()
        val fromLocked = intent.getBooleanExtra(EXTRA_FROM_LOCKED, false)
        val username = intent.getStringExtra(EXTRA_USERNAME).orEmpty()
        val password = intent.getStringExtra(EXTRA_PASSWORD).orEmpty()
        val app = passApp
        app.scope.launch { app.vault.load() }
        setContent {
            val prefs by app.settings.values.collectAsState()
            val state by app.vault.states.collectAsState()
            PassTheme(prefs) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (val s = state) {
                        is VaultState.Open -> if (saving) {
                            SaveLogin(s, target, username, password, onDone = ::finish)
                        } else {
                            PickLogin(s, target, fromLocked, usernameIds, passwordIds, onPicked = ::fill, onCancel = ::finish)
                        }
                        VaultState.Locked -> UnlockScreen(title = stringResource(R.string.autofill_unlock), onUnlocked = { app.unlocked(it) })
                        VaultState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else -> NoVault(onClose = ::finish)
                    }
                }
            }
        }
    }

    private fun fill(item: Item, usernameIds: List<AutofillId>, passwordIds: List<AutofillId>) {
        val form = LoginForm(usernameIds.map { FormField(it) }, passwordIds.map { FormField(it) }, emptyList())
        val dataset = Responses.dataset(this, form, item)
        if (dataset == null) {
            Toast.makeText(this, R.string.autofill_nothing_to_fill, Toast.LENGTH_SHORT).show()
            return
        }
        setResult(RESULT_OK, Intent().putExtra(AutofillManager.EXTRA_AUTHENTICATION_RESULT, dataset))
        finish()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val MODE_PICK = "pick"
        private const val MODE_SAVE = "save"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_WEB_DOMAIN = "web_domain"
        private const val EXTRA_BROWSER = "browser"
        private const val EXTRA_SITE_HINT = "site_hint"
        private const val EXTRA_USERNAME_IDS = "username_ids"
        private const val EXTRA_PASSWORD_IDS = "password_ids"
        private const val EXTRA_FROM_LOCKED = "from_locked"
        private const val EXTRA_USERNAME = "username"
        private const val EXTRA_PASSWORD = "password"

        fun pickIntent(context: Context, target: FillTarget, usernameIds: List<AutofillId>, passwordIds: List<AutofillId>, fromLocked: Boolean): Intent =
            base(context, target, MODE_PICK)
                .putParcelableArrayListExtra(EXTRA_USERNAME_IDS, ArrayList(usernameIds))
                .putParcelableArrayListExtra(EXTRA_PASSWORD_IDS, ArrayList(passwordIds))
                .putExtra(EXTRA_FROM_LOCKED, fromLocked)

        fun saveIntent(context: Context, target: FillTarget, username: String, password: String): Intent =
            base(context, target, MODE_SAVE)
                .putExtra(EXTRA_USERNAME, username)
                .putExtra(EXTRA_PASSWORD, password)

        private fun base(context: Context, target: FillTarget, mode: String): Intent = Intent(context, AutofillActivity::class.java)
            .putExtra(EXTRA_MODE, mode)
            .putExtra(EXTRA_PACKAGE, target.packageName)
            .putExtra(EXTRA_WEB_DOMAIN, target.webDomain)
            .putExtra(EXTRA_BROWSER, target.browser)
            .putExtra(EXTRA_SITE_HINT, target.siteHint)

        private fun readTarget(intent: Intent): FillTarget? {
            val pkg = intent.getStringExtra(EXTRA_PACKAGE) ?: return null
            return FillTarget(pkg, intent.getStringExtra(EXTRA_WEB_DOMAIN), intent.getBooleanExtra(EXTRA_BROWSER, false), intent.getStringExtra(EXTRA_SITE_HINT))
        }
    }
}

/** What the login is for, as the user knows it: the website, or the app's name. */
@Composable
private fun targetLabel(target: FillTarget): String {
    val context = LocalContext.current
    return remember(target) {
        target.webDomain?.removePrefix("www.") ?: target.siteHint?.removePrefix("www.")?.takeIf { target.browser } ?: appLabel(context, target.packageName)
    }
}

@Composable
private fun PickLogin(
    state: VaultState.Open,
    target: FillTarget,
    fromLocked: Boolean,
    usernameIds: List<AutofillId>,
    passwordIds: List<AutofillId>,
    onPicked: (Item, List<AutofillId>, List<AutofillId>) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.passApp
    val scope = rememberCoroutineScope()
    val matcher = remember { LoginMatcher(PublicSuffixes.get(context)) }
    val matches = remember(state.revision) { matcher.matches(state.active, target) }
    var query by remember { mutableStateOf("") }
    val logins = remember(state.revision, query) { search(state.active, query, Filter.LOGINS, "") }
    val appTarget = target.uri?.takeIf { target.webDomain == null }
    var rememberApp by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        // Unlocked just for this: with one login for the site or app, fill it straight away.
        if (fromLocked && matches.size == 1) onPicked(matches[0], usernameIds, passwordIds)
    }
    val pick: (Item) -> Unit = { item ->
        if (appTarget != null && rememberApp && item !in matches) {
            app.scope.launch {
                try {
                    app.vault.save(item.copy(login = item.login.copy(uris = item.login.uris + appTarget)))
                } catch (_: VaultLockedException) {
                    // Vault locked before the association could be saved.
                } catch (_: IOException) {
                    // Ignore disk error here; filling still proceeds.
                }
            }
        }
        onPicked(item, usernameIds, passwordIds)
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.autofill_pick_title), style = MaterialTheme.typography.titleLarge)
                Text(targetLabel(target), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_hint)) },
            leadingIcon = { PassIcon(R.drawable.ic_search, null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        )
        if (appTarget != null) {
            Row(Modifier.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = rememberApp, onCheckedChange = { rememberApp = it })
                Text(stringResource(R.string.autofill_remember_app, targetLabel(target)), style = MaterialTheme.typography.bodyMedium)
            }
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (query.isBlank() && matches.isNotEmpty()) {
                item { Header(stringResource(R.string.autofill_suggested)) }
                items(matches, key = { "m-" + it.id }) { LoginRow(it) { pick(it) } }
                item { Header(stringResource(R.string.autofill_all_logins)) }
            }
            items(logins, key = { it.id }) { LoginRow(it) { pick(it) } }
            if (logins.isEmpty()) {
                item {
                    Text(
                        stringResource(if (state.active.any { it.type == ItemType.LOGIN }) R.string.no_results else R.string.autofill_no_logins),
                        modifier = Modifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Header(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 20.dp, top = 12.dp, bottom = 4.dp))
}

@Composable
private fun LoginRow(item: Item, onClick: () -> Unit) {
    Surface(onClick = onClick, color = Color.Transparent) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            ItemTile(item, 40.dp)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                val sub = item.login.username.ifEmpty { item.login.uris.firstOrNull().orEmpty() }
                if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
        }
    }
}

@Composable
private fun SaveLogin(state: VaultState.Open, target: FillTarget, username: String, password: String, onDone: () -> Unit) {
    val context = LocalContext.current
    val app = context.passApp
    val scope = rememberCoroutineScope()
    val matcher = remember { LoginMatcher(PublicSuffixes.get(context)) }
    val label = targetLabel(target)
    val matches = remember(state.revision) { matcher.matches(state.active, target) }
    val existing = remember(matches) { matches.firstOrNull { it.login.username.equals(username, ignoreCase = true) } }
    val never = remember(state.revision) { matcher.neverSave(state.contents.neverSave, target) }
    LaunchedEffect(Unit) {
        when {
            !app.settings.current.offerToSave || never -> onDone()
            existing != null && existing.login.password == password -> {
                Toast.makeText(context, R.string.autofill_already_saved, Toast.LENGTH_SHORT).show()
                onDone()
            }
        }
    }
    var name by remember { mutableStateOf(label) }
    var user by remember { mutableStateOf(username) }
    var pass by remember { mutableStateOf(password) }
    var saving by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.autofill_saved)
    fun finish(item: Item) {
        saving = true
        scope.launch {
            try {
                app.vault.save(item)
                Toast.makeText(context, savedText, Toast.LENGTH_SHORT).show()
                onDone()
            } catch (_: VaultLockedException) {
                saving = false
            } catch (_: IOException) {
                saving = false
            }
        }
    }
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(MaterialTheme.colorScheme.primary, 64.dp) { PassIcon(R.drawable.ic_key, null, Modifier.size(32.dp), tint = Color.White) }
        Text(
            stringResource(if (existing != null) R.string.autofill_update_title else R.string.autofill_save_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            if (existing != null) stringResource(R.string.autofill_update_text, existing.name) else stringResource(R.string.autofill_save_text, label),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (existing == null) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = user,
                onValueChange = { user = it },
                label = { Text(stringResource(R.string.username)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        PasswordField(value = pass, onValueChange = { pass = it }, label = stringResource(R.string.password))
        Spacer(Modifier.height(8.dp))
        if (existing != null) {
            Button(onClick = { finish(existing.copy(login = existing.login.copy(password = pass))) }, enabled = !saving && pass.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.autofill_update))
            }
        }
        val newLogin = {
            Item(
                type = ItemType.LOGIN,
                name = name.trim().ifEmpty { label },
                login = Login(username = user.trim(), password = pass, uris = listOfNotNull(target.uri)),
            )
        }
        if (existing == null) {
            Button(onClick = { finish(newLogin()) }, enabled = !saving && pass.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.save))
            }
        } else {
            OutlinedButton(onClick = { finish(newLogin()) }, enabled = !saving && pass.isNotEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                Text(stringResource(R.string.autofill_save_new))
            }
        }
        TextButton(onClick = onDone, enabled = !saving, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.not_now)) }
        val neverUri = target.uri
        if (neverUri != null) {
            TextButton(
                onClick = {
                    saving = true
                    scope.launch {
                        try {
                            app.vault.setNeverSave(neverUri, true)
                            onDone()
                        } catch (_: VaultLockedException) {
                            saving = false
                        } catch (_: IOException) {
                            saving = false
                        }
                    }
                },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.autofill_never, label)) }
        }
    }
}

@Composable
private fun NoVault(onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.autofill_no_vault), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onClose) { Text(stringResource(R.string.close)) }
    }
}
