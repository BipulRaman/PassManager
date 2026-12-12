package `in`.bipul.passman.exchange

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.providerevents.IntentHandler
import androidx.credentials.providerevents.exception.ImportCredentialsException
import androidx.credentials.providerevents.exception.ImportCredentialsNoExportOptionException
import androidx.credentials.providerevents.exception.ImportCredentialsUnknownCallerException
import androidx.credentials.providerevents.exception.ImportCredentialsUnknownErrorException
import androidx.credentials.providerevents.transfer.ImportCredentialsResponse
import androidx.credentials.providerevents.transfer.ProviderImportCredentialsRequest
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.MainActivity
import `in`.bipul.passman.R
import `in`.bipul.passman.formats.Cxf
import `in`.bipul.passman.passApp
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.lock.UnlockScreen
import `in`.bipul.passman.ui.theme.PassTheme
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Where another password manager on the phone copies PassManager's credentials (Android credential
 * transfer). Google Play services' selector opens it after the user picks PassManager there; it only
 * answers the current offer's one-time ID, shows which app is asking, and needs the master password
 * (or an unlock on this screen) before handing over the CXF document.
 */
class CredentialExportActivity : FragmentActivity() {

    private var completed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = passApp
        MainActivity.secureWindow(this, !app.settings.current.allowScreenshots)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS

        val request = try {
            IntentHandler.retrieveProviderImportCredentialsRequest(intent)
        } catch (e: RuntimeException) {
            null
        }
        if (request == null) {
            cancel()
            return
        }
        if (callingPackage != CredentialExchange.SELECTOR_PACKAGE) {
            fail(ImportCredentialsUnknownCallerException("Not started by the system's credential selector"))
            return
        }
        if (!CredentialExchange.isCurrentOffer(this, request.credId)) {
            fail(ImportCredentialsNoExportOptionException("PassManager isn't offering its credentials right now"))
            return
        }

        app.autoLock.lockIfDue()
        app.scope.launch { app.vault.load() }
        val destination = CredentialExchange.appName(this, request.callingAppInfo.packageName)

        setContent {
            val prefs by app.settings.values.collectAsState()
            val state by app.vault.states.collectAsState()
            var unlockedWithPasswordHere by remember { mutableStateOf(false) }
            PassTheme(prefs) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (val s = state) {
                        is VaultState.Open -> ConfirmExport(
                            state = s,
                            destination = destination,
                            request = request,
                            // Handing the vault to another app always takes the master password: a
                            // fingerprint unlock just now isn't enough.
                            needPassword = !unlockedWithPasswordHere,
                            onCopy = { json -> respond(request, json) },
                            onCancel = { cancel() },
                        )
                        VaultState.Locked -> UnlockScreen(title = stringResource(R.string.exchange_unlock_title, destination)) { withPassword ->
                            unlockedWithPasswordHere = withPassword
                            app.unlocked(withPassword)
                        }
                        VaultState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                        else -> {
                            LaunchedEffect(Unit) { fail(ImportCredentialsNoExportOptionException("No vault")) }
                            Box(Modifier.fillMaxSize())
                        }
                    }
                }
            }
        }
    }

    /** Writes the CXF document for the other app, ends the (one-time) offer and closes. */
    private suspend fun respond(request: ProviderImportCredentialsRequest, json: String): Boolean {
        val ok = withContext(Dispatchers.IO) {
            try {
                // Writes to the other app's content URI; the result carries nothing of the request back.
                IntentHandler.setImportCredentialsResponse(this@CredentialExportActivity, request.uri, Intent(), ImportCredentialsResponse(json))
                true
            } catch (e: IOException) {
                false
            } catch (e: RuntimeException) {
                false
            }
        }
        if (!ok) {
            fail(ImportCredentialsUnknownErrorException("The credentials couldn't be written"))
            return false
        }
        CredentialExchange.withdraw(this)
        if (!completed) {
            completed = true
            setResult(RESULT_OK, Intent())
            finish()
        }
        return true
    }

    private fun cancel() {
        if (completed) return
        completed = true
        setResult(RESULT_CANCELED)
        finish()
    }

    /** Errors go back with RESULT_OK: the system reads the exception from the result's extras. */
    private fun fail(exception: ImportCredentialsException) {
        if (completed) return
        completed = true
        val result = Intent()
        IntentHandler.setImportCredentialsException(result, exception)
        setResult(RESULT_OK, result)
        finish()
    }
}

@Composable
private fun ConfirmExport(
    state: VaultState.Open,
    destination: String,
    request: ProviderImportCredentialsRequest,
    needPassword: Boolean,
    onCopy: suspend (String) -> Boolean,
    onCancel: () -> Unit,
) {
    val app = androidx.compose.ui.platform.LocalContext.current.passApp
    val scope = rememberCoroutineScope()
    val export by produceState<Cxf.Export?>(null, state.revision) {
        value = withContext(Dispatchers.Default) { Cxf.write(state.active, request.request.credentialTypes) }
    }
    var password by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(MaterialTheme.colorScheme.primary, 64.dp) {
            PassIcon(R.drawable.ic_upload, null, Modifier.size(32.dp), tint = Color.White)
        }
        Text(stringResource(R.string.exchange_export_title, destination), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.exchange_export_text, destination), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val e = export
        if (e == null) {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (e.items == 0) Text(stringResource(R.string.exchange_export_nothing))
                    if (e.logins > 0) Text("• " + pluralStringResource(R.plurals.count_passwords, e.logins, e.logins))
                    if (e.passkeys > 0) Text("• " + pluralStringResource(R.plurals.count_passkeys, e.passkeys, e.passkeys))
                    if (e.codes > 0) Text("• " + pluralStringResource(R.plurals.count_codes, e.codes, e.codes))
                    if (e.cards > 0) Text("• " + pluralStringResource(R.plurals.count_cards, e.cards, e.cards))
                    if (e.notes > 0) Text("• " + pluralStringResource(R.plurals.count_notes, e.notes, e.notes))
                    if (e.identities > 0) Text("• " + pluralStringResource(R.plurals.count_identities, e.identities, e.identities))
                }
            }
            if (e.skippedPasskeys > 0) {
                Text(
                    pluralStringResource(R.plurals.exchange_skipped_passkeys, e.skippedPasskeys, e.skippedPasskeys),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (needPassword) {
                PasswordField(
                    value = password,
                    onValueChange = {
                        password = it
                        wrong = false
                    },
                    label = stringResource(R.string.master_password),
                    isError = wrong,
                    supportingText = if (wrong) stringResource(R.string.wrong_password) else null,
                )
            }
            Spacer(Modifier.height(4.dp))
            Button(
                onClick = {
                    working = true
                    scope.launch {
                        if (needPassword && !app.vault.checkPassword(password)) {
                            wrong = true
                            working = false
                            return@launch
                        }
                        password = ""
                        if (!onCopy(e.json)) working = false
                    }
                },
                enabled = !working && e.items > 0 && (!needPassword || password.isNotEmpty()),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.exchange_export_button, destination)) }
            TextButton(onClick = onCancel, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.cancel)) }
        }
    }
}
