package `in`.bipul.passman.passkey

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.RequiresApi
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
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
import androidx.credentials.CreatePasswordRequest
import androidx.credentials.CreatePasswordResponse
import androidx.credentials.CreatePublicKeyCredentialRequest
import androidx.credentials.CreatePublicKeyCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PasswordCredential
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.CreateCredentialCancellationException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.domerrors.DataError
import androidx.credentials.exceptions.domerrors.InvalidStateError
import androidx.credentials.exceptions.domerrors.NotSupportedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.CreatePublicKeyCredentialDomException
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.PendingIntentHandler
import androidx.fragment.app.FragmentActivity
import `in`.bipul.passman.MainActivity
import `in`.bipul.passman.R
import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.autofill.FillTarget
import `in`.bipul.passman.autofill.LoginMatcher
import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.passApp
import `in`.bipul.passman.ui.components.PassIcon
import `in`.bipul.passman.ui.components.PasswordField
import `in`.bipul.passman.ui.components.Tile
import `in`.bipul.passman.ui.lock.UnlockScreen
import `in`.bipul.passman.ui.lock.confirmUser
import `in`.bipul.passman.ui.theme.PassTheme
import `in`.bipul.passman.ui.vault.appLabel
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.Passkey
import `in`.bipul.passman.vault.VaultLockedException
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import java.io.IOException

/**
 * Handles Android 14+ Credential Manager flows: unlocking to enumerate credentials, creating
 * and signing in with WebAuthn passkeys, and saving or supplying passwords.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class CredentialActivity : FragmentActivity() {

    private var completed = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        MainActivity.secureWindow(this, !passApp.settings.current.allowScreenshots)
        window.decorView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS

        val mode = intent.getStringExtra(EXTRA_MODE)
        if (mode == null) {
            finish()
            return
        }

        val app = passApp
        app.autoLock.lockIfDue()
        app.scope.launch { app.vault.load() }

        when (mode) {
            MODE_UNLOCK_GET -> handleUnlockGet()
            MODE_CREATE_PASSKEY -> handleCreatePasskey()
            MODE_GET_PASSKEY -> handleGetPasskey()
            MODE_CREATE_PASSWORD -> handleCreatePassword()
            MODE_GET_PASSWORD -> handleGetPassword()
            else -> finish()
        }
    }

    private fun handleUnlockGet() {
        val beginRequest = PendingIntentHandler.retrieveBeginGetCredentialRequest(intent)
        if (beginRequest == null) {
            failGet(GetCredentialUnknownException("Missing begin-get request"))
            return
        }
        val caller = try {
            beginRequest.callingAppInfo?.let { PrivilegedApps.resolveCaller(this, it) }
        } catch (e: PasskeyError.SecurityError) {
            failGet(GetCredentialUnknownException(e.message))
            return
        }
        renderWithVault(
            unlockTitle = R.string.credential_unlock_title,
            onNoVault = { failGet(NoCredentialException(getString(R.string.credential_no_vault))) },
        ) { state, _ ->
            LaunchedEffect(state.revision) {
                val response = CredentialEntries.buildGetResponse(this@CredentialActivity, state, beginRequest, caller)
                val result = Intent()
                PendingIntentHandler.setBeginGetCredentialResponse(result, response)
                finishOk(result)
            }
            LoadingBox()
        }
    }

    private fun handleCreatePasskey() {
        val providerReq = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)
        val pubKeyReq = providerReq?.callingRequest as? CreatePublicKeyCredentialRequest
        if (providerReq == null || pubKeyReq == null) {
            failCreate(CreateCredentialUnknownException("Invalid passkey creation request"))
            return
        }
        val caller = try {
            PrivilegedApps.resolveCaller(this, providerReq.callingAppInfo)
        } catch (e: PasskeyError.SecurityError) {
            failCreate(CreatePublicKeyCredentialDomException(SecurityError(), e.message))
            return
        }
        val options = try {
            WebAuthn.parseCreateOptions(pubKeyReq.requestJson)
        } catch (e: PasskeyError.NotSupported) {
            failCreate(CreatePublicKeyCredentialDomException(NotSupportedError(), e.message))
            return
        } catch (e: PasskeyError.InvalidRequest) {
            failCreate(CreatePublicKeyCredentialDomException(DataError(), e.message))
            return
        }
        if (caller.isPrivilegedBrowser && !WebAuthn.isValidRpIdForOrigin(options.rpId, caller.origin, PublicSuffixes.get(this))) {
            failCreate(CreatePublicKeyCredentialDomException(SecurityError(), "rpId ${options.rpId} is not valid for ${caller.origin}"))
            return
        }

        renderWithVault(
            unlockTitle = R.string.credential_unlock_title,
            onNoVault = { failCreate(CreateCredentialUnknownException(getString(R.string.credential_no_vault))) },
        ) { state, unlockedHere ->
            val existingForRp = remember(state.revision) {
                WebAuthn.findMatchingPasskeys(state.active, options.rpId).map { it.second }
            }
            val alreadyExists = remember(existingForRp, options.excludeCredentialIds) {
                options.excludeCredentialIds.isNotEmpty() && existingForRp.any { it.credentialId in options.excludeCredentialIds }
            }
            if (alreadyExists) {
                LaunchedEffect(Unit) {
                    failCreate(CreatePublicKeyCredentialDomException(InvalidStateError(), getString(R.string.passkey_already_exists)))
                }
                LoadingBox()
            } else {
                ConfirmCreatePasskey(
                    state = state,
                    options = options,
                    caller = caller,
                    clientDataHash = WebAuthn.clientDataHashFor(caller, pubKeyReq.clientDataHash),
                    unlockedHere = unlockedHere,
                    existingForRp = existingForRp,
                    onSuccess = { responseJson ->
                        val result = Intent()
                        PendingIntentHandler.setCreateCredentialResponse(result, CreatePublicKeyCredentialResponse(responseJson))
                        finishOk(result)
                    },
                    onError = ::failCreate,
                    onCancel = { failCreate(CreateCredentialCancellationException()) },
                )
            }
        }
    }

    private fun handleGetPasskey() {
        val providerReq = PendingIntentHandler.retrieveProviderGetCredentialRequest(intent)
        val option = providerReq?.credentialOptions?.filterIsInstance<GetPublicKeyCredentialOption>()?.firstOrNull()
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)
        val credId = intent.getStringExtra(EXTRA_CREDENTIAL_ID)
        if (providerReq == null || option == null || itemId == null || credId == null) {
            failGet(GetCredentialUnknownException("Invalid passkey assertion request"))
            return
        }
        val caller = try {
            PrivilegedApps.resolveCaller(this, providerReq.callingAppInfo)
        } catch (e: PasskeyError.SecurityError) {
            failGet(GetPublicKeyCredentialDomException(SecurityError(), e.message))
            return
        }
        val options = try {
            WebAuthn.parseGetOptions(option.requestJson)
        } catch (e: PasskeyError.InvalidRequest) {
            failGet(GetPublicKeyCredentialDomException(DataError(), e.message))
            return
        }
        if (caller.isPrivilegedBrowser && !WebAuthn.isValidRpIdForOrigin(options.rpId, caller.origin, PublicSuffixes.get(this))) {
            failGet(GetPublicKeyCredentialDomException(SecurityError(), "rpId ${options.rpId} is not valid for ${caller.origin}"))
            return
        }

        renderWithVault(
            unlockTitle = R.string.credential_unlock_title,
            onNoVault = { failGet(NoCredentialException(getString(R.string.credential_no_vault))) },
        ) { state, unlockedHere ->
            val item = remember(state.revision) { state.find(itemId)?.takeIf { !it.inTrash } }
            val passkey = remember(item) {
                item?.login?.passkeys?.firstOrNull {
                    it.credentialId == credId && it.rpId.equals(options.rpId, ignoreCase = true)
                }
            }
            if (item == null || passkey == null) {
                LaunchedEffect(Unit) {
                    failGet(NoCredentialException(getString(R.string.passkey_missing)))
                }
                LoadingBox()
            } else {
                ConfirmGetPasskey(
                    item = item,
                    passkey = passkey,
                    options = options,
                    caller = caller,
                    clientDataHash = WebAuthn.clientDataHashFor(caller, option.clientDataHash),
                    unlockedHere = unlockedHere,
                    onSuccess = { responseJson ->
                        val result = Intent()
                        PendingIntentHandler.setGetCredentialResponse(result, GetCredentialResponse(PublicKeyCredential(responseJson)))
                        finishOk(result)
                    },
                    onError = ::failGet,
                    onCancel = { failGet(GetCredentialCancellationException()) },
                )
            }
        }
    }

    private fun handleCreatePassword() {
        val providerReq = PendingIntentHandler.retrieveProviderCreateCredentialRequest(intent)
        val pwReq = providerReq?.callingRequest as? CreatePasswordRequest
        if (providerReq == null || pwReq == null) {
            failCreate(CreateCredentialUnknownException("Invalid password creation request"))
            return
        }
        val caller = try {
            PrivilegedApps.resolveCaller(this, providerReq.callingAppInfo)
        } catch (e: PasskeyError.SecurityError) {
            failCreate(CreateCredentialUnknownException(e.message))
            return
        }
        val target = CredentialEntries.fillTargetOf(caller)

        renderWithVault(
            unlockTitle = R.string.credential_unlock_title,
            onNoVault = { failCreate(CreateCredentialUnknownException(getString(R.string.credential_no_vault))) },
        ) { state, _ ->
            ConfirmCreatePassword(
                state = state,
                target = target,
                username = pwReq.id,
                password = pwReq.password,
                onSaved = {
                    val result = Intent()
                    PendingIntentHandler.setCreateCredentialResponse(result, CreatePasswordResponse())
                    finishOk(result)
                },
                onCancel = { failCreate(CreateCredentialCancellationException()) },
            )
        }
    }

    private fun handleGetPassword() {
        val itemId = intent.getStringExtra(EXTRA_ITEM_ID)
        if (itemId == null) {
            failGet(GetCredentialUnknownException("Missing password item"))
            return
        }
        renderWithVault(
            unlockTitle = R.string.credential_unlock_title,
            onNoVault = { failGet(NoCredentialException(getString(R.string.credential_no_vault))) },
        ) { state, _ ->
            LaunchedEffect(state.revision) {
                val item = state.find(itemId)
                if (item == null || item.login.password.isEmpty()) {
                    failGet(NoCredentialException())
                } else {
                    val result = Intent()
                    PendingIntentHandler.setGetCredentialResponse(
                        result,
                        GetCredentialResponse(PasswordCredential(item.login.username, item.login.password)),
                    )
                    finishOk(result)
                }
            }
            LoadingBox()
        }
    }

    private fun renderWithVault(
        unlockTitle: Int,
        onNoVault: () -> Unit,
        onOpen: @Composable (VaultState.Open, unlockedHere: Boolean) -> Unit,
    ) {
        val app = passApp
        setContent {
            val prefs by app.settings.values.collectAsState()
            val state by app.vault.states.collectAsState()
            var unlockedHere by remember { mutableStateOf(false) }
            PassTheme(prefs) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    when (val s = state) {
                        is VaultState.Open -> onOpen(s, unlockedHere)
                        VaultState.Locked -> UnlockScreen(
                            title = stringResource(unlockTitle),
                            onUnlocked = {
                                unlockedHere = true
                                app.unlocked(it)
                            },
                        )
                        VaultState.Loading -> LoadingBox()
                        else -> NoVaultView(onClose = onNoVault)
                    }
                }
            }
        }
    }

    private fun finishOk(data: Intent) {
        if (completed) return
        completed = true
        setResult(RESULT_OK, data)
        finish()
    }

    private fun failCreate(exception: CreateCredentialException) {
        if (completed) return
        completed = true
        val result = Intent()
        PendingIntentHandler.setCreateCredentialException(result, exception)
        setResult(RESULT_OK, result)
        finish()
    }

    private fun failGet(exception: GetCredentialException) {
        if (completed) return
        completed = true
        val result = Intent()
        PendingIntentHandler.setGetCredentialException(result, exception)
        setResult(RESULT_OK, result)
        finish()
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_ITEM_ID = "item_id"
        private const val EXTRA_CREDENTIAL_ID = "credential_id"
        private const val MODE_UNLOCK_GET = "unlock_get"
        private const val MODE_CREATE_PASSKEY = "create_passkey"
        private const val MODE_GET_PASSKEY = "get_passkey"
        private const val MODE_CREATE_PASSWORD = "create_password"
        private const val MODE_GET_PASSWORD = "get_password"

        fun unlockGetIntent(context: Context): Intent =
            Intent(context, CredentialActivity::class.java).putExtra(EXTRA_MODE, MODE_UNLOCK_GET)

        fun createPasskeyIntent(context: Context): Intent =
            Intent(context, CredentialActivity::class.java).putExtra(EXTRA_MODE, MODE_CREATE_PASSKEY)

        fun getPasskeyIntent(context: Context, itemId: String, credentialId: String): Intent =
            Intent(context, CredentialActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_GET_PASSKEY)
                .putExtra(EXTRA_ITEM_ID, itemId)
                .putExtra(EXTRA_CREDENTIAL_ID, credentialId)

        fun createPasswordIntent(context: Context): Intent =
            Intent(context, CredentialActivity::class.java).putExtra(EXTRA_MODE, MODE_CREATE_PASSWORD)

        fun getPasswordIntent(context: Context, itemId: String): Intent =
            Intent(context, CredentialActivity::class.java)
                .putExtra(EXTRA_MODE, MODE_GET_PASSWORD)
                .putExtra(EXTRA_ITEM_ID, itemId)
    }
}

@Composable
private fun LoadingBox() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

@Composable
private fun NoVaultView(onClose: () -> Unit) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.credential_no_vault), style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        Button(onClick = onClose) { Text(stringResource(R.string.close)) }
    }
}

@Composable
private fun NativeAppNotice(caller: CallerOrigin, rpId: String) {
    val context = LocalContext.current
    val appName = remember(caller.packageName) { appLabel(context, caller.packageName) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.passkey_offline_app_title, appName), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.passkey_offline_app_body, caller.packageName, rpId),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun ConfirmCreatePasskey(
    state: VaultState.Open,
    options: CreatePasskeyOptions,
    caller: CallerOrigin,
    clientDataHash: ByteArray?,
    unlockedHere: Boolean,
    existingForRp: List<Passkey>,
    onSuccess: (String) -> Unit,
    onError: (CreateCredentialException) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.passApp
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    val savedMsg = stringResource(R.string.passkey_saved)
    val check = rememberUserCheck(stringResource(R.string.passkey_verify_create, options.rpId))
    UserCheckDialog(check)

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(MaterialTheme.colorScheme.primary, 64.dp) {
            PassIcon(R.drawable.ic_passkey, null, Modifier.size(32.dp), tint = Color.White)
        }
        Text(stringResource(R.string.passkey_create_title), style = MaterialTheme.typography.headlineSmall)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(options.rpName, style = MaterialTheme.typography.titleMedium)
                Text(options.rpId, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val acct = options.userName.ifBlank { options.userDisplayName }
                if (acct.isNotBlank()) {
                    Text(acct, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (!caller.isPrivilegedBrowser) {
            NativeAppNotice(caller, options.rpId)
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                saving = true
                scope.launch {
                    val verified = when (check.run(unlockedHere, options.userVerification)) {
                        UserCheck.Result.VERIFIED -> true
                        UserCheck.Result.NOT_ASKED -> false
                        UserCheck.Result.DECLINED -> {
                            saving = false
                            return@launch
                        }
                    }
                    try {
                        val created = WebAuthn.createPasskey(
                            options = options,
                            origin = caller.origin,
                            packageName = caller.packageName,
                            clientDataHash = clientDataHash,
                            existingForRp = existingForRp,
                            userVerified = verified,
                        )
                        // A passkey is always an entry of its own, never added to a password login.
                        val toSave = Item(
                            type = ItemType.LOGIN,
                            name = options.rpName.ifBlank { options.rpId.removePrefix("www.") },
                            login = Login(
                                username = options.userName.ifBlank { options.userDisplayName },
                                uris = listOf(Domains.webUri(options.rpId)),
                                passkeys = listOf(created.passkey),
                            ),
                        )
                        // WebAuthn discoverable credentials replace an existing key for the same (rpId, userHandle).
                        val replaced = state.active.filter { item ->
                            item.login.passkeys.any {
                                it.rpId.equals(created.passkey.rpId, ignoreCase = true) && it.userHandle == created.passkey.userHandle
                            }
                        }.map { it.id }.toSet()
                        app.vault.save(toSave)
                        if (replaced.isNotEmpty()) app.vault.trash(replaced)
                        Toast.makeText(context, savedMsg, Toast.LENGTH_SHORT).show()
                        onSuccess(created.responseJson)
                    } catch (e: PasskeyError.AlreadyExists) {
                        onError(CreatePublicKeyCredentialDomException(InvalidStateError(), e.message))
                    } catch (e: VaultLockedException) {
                        saving = false
                    } catch (e: IOException) {
                        saving = false
                        onError(CreateCredentialUnknownException(e.message))
                    } catch (e: Exception) {
                        saving = false
                        onError(CreateCredentialUnknownException(e.message))
                    }
                }
            },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text(stringResource(R.string.passkey_save_button))
        }
        TextButton(onClick = onCancel, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.cancel))
        }
    }
}

@Composable
private fun ConfirmGetPasskey(
    item: Item,
    passkey: Passkey,
    options: GetPasskeyOptions,
    caller: CallerOrigin,
    clientDataHash: ByteArray?,
    unlockedHere: Boolean,
    onSuccess: (String) -> Unit,
    onError: (GetCredentialException) -> Unit,
    onCancel: () -> Unit,
) {
    val app = LocalContext.current.passApp
    val scope = rememberCoroutineScope()
    var signing by remember { mutableStateOf(false) }
    val check = rememberUserCheck(stringResource(R.string.passkey_verify_use, passkey.rpId))
    UserCheckDialog(check)

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Tile(MaterialTheme.colorScheme.primary, 64.dp) {
            PassIcon(R.drawable.ic_passkey, null, Modifier.size(32.dp), tint = Color.White)
        }
        Text(stringResource(R.string.passkey_signin_title), style = MaterialTheme.typography.headlineSmall)
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(passkey.rpName.ifBlank { item.name }, style = MaterialTheme.typography.titleMedium)
                Text(passkey.rpId, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val acct = passkey.userName.ifBlank { passkey.userDisplayName.ifBlank { item.login.username } }
                if (acct.isNotBlank()) Text(acct, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!caller.isPrivilegedBrowser) {
            NativeAppNotice(caller, options.rpId)
        }
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = {
                signing = true
                scope.launch {
                    val verified = when (check.run(unlockedHere, options.userVerification)) {
                        UserCheck.Result.VERIFIED -> true
                        UserCheck.Result.NOT_ASKED -> false
                        UserCheck.Result.DECLINED -> {
                            signing = false
                            return@launch
                        }
                    }
                    try {
                        val assertion = WebAuthn.assertPasskey(
                            passkey = passkey,
                            options = options,
                            origin = caller.origin,
                            packageName = caller.packageName,
                            clientDataHash = clientDataHash,
                            userVerified = verified,
                        )
                        // Record lastUsed (keep signCount at 0 for backup-capable synced passkeys).
                        val now = System.currentTimeMillis()
                        val updatedPasskeys = item.login.passkeys.map { pk ->
                            if (pk.credentialId == passkey.credentialId) {
                                pk.copy(lastUsed = now, signCount = if (pk.signCount > 0L) pk.signCount + 1L else 0L)
                            } else {
                                pk
                            }
                        }
                        try {
                            app.vault.save(item.copy(login = item.login.copy(passkeys = updatedPasskeys)))
                        } catch (_: Exception) {
                            // Never block sign-in if updating lastUsed fails.
                        }
                        onSuccess(assertion.responseJson)
                    } catch (e: Exception) {
                        signing = false
                        onError(GetCredentialUnknownException(e.message))
                    }
                }
            },
            enabled = !signing,
            modifier = Modifier.fillMaxWidth().height(52.dp),
        ) {
            Text(stringResource(R.string.passkey_signin_button))
        }
        TextButton(onClick = onCancel, enabled = !signing, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.cancel))
        }
    }
}

@Composable
private fun ConfirmCreatePassword(
    state: VaultState.Open,
    target: FillTarget,
    username: String,
    password: String,
    onSaved: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val app = context.passApp
    val scope = rememberCoroutineScope()
    val matcher = remember { LoginMatcher(PublicSuffixes.get(context)) }
    val label = remember(target) {
        target.webDomain?.removePrefix("www.") ?: appLabel(context, target.packageName)
    }
    val matches = remember(state.revision) { matcher.matches(state.active, target) }
    val existing = remember(matches) { matches.firstOrNull { it.login.username.equals(username, ignoreCase = true) } }
    var name by remember { mutableStateOf(label) }
    var user by remember { mutableStateOf(username) }
    var pass by remember { mutableStateOf(password) }
    var saving by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.autofill_saved)

    fun saveItem(item: Item) {
        saving = true
        scope.launch {
            try {
                app.vault.save(item)
                Toast.makeText(context, savedText, Toast.LENGTH_SHORT).show()
                onSaved()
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
        Tile(MaterialTheme.colorScheme.primary, 64.dp) {
            PassIcon(R.drawable.ic_key, null, Modifier.size(32.dp), tint = Color.White)
        }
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
        val newLogin = {
            Item(
                type = ItemType.LOGIN,
                name = name.trim().ifEmpty { label },
                login = Login(username = user.trim(), password = pass, uris = listOfNotNull(target.uri)),
            )
        }
        if (existing != null) {
            Button(
                onClick = { saveItem(existing.copy(login = existing.login.copy(password = pass))) },
                enabled = !saving && pass.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.autofill_update)) }
            OutlinedButton(
                onClick = { saveItem(newLogin()) },
                enabled = !saving && pass.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.autofill_save_new)) }
        } else {
            Button(
                onClick = { saveItem(newLogin()) },
                enabled = !saving && pass.isNotEmpty(),
                modifier = Modifier.fillMaxWidth().height(52.dp),
            ) { Text(stringResource(R.string.save)) }
        }
        TextButton(onClick = onCancel, enabled = !saving, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.not_now))
        }
    }
}

/**
 * Proves the user is here before a passkey is used or saved, when the site asks for it (WebAuthn user
 * verification) and the vault wasn't just unlocked for this very request: a fingerprint or the screen
 * lock, or the master password on a phone with neither. Only then does PassManager tell the site the
 * user was verified.
 */
@Stable
private class UserCheck(private val activity: FragmentActivity?, private val title: String, private val subtitle: String) {
    enum class Result { VERIFIED, NOT_ASKED, DECLINED }

    /** Set while the master password is being asked for (the phone has no fingerprint or screen lock). */
    var password by mutableStateOf<CompletableDeferred<Boolean>?>(null)

    suspend fun run(unlockedHere: Boolean, userVerification: String): Result {
        if (unlockedHere) return Result.VERIFIED
        if (!WebAuthn.wantsUserVerification(userVerification)) return Result.NOT_ASKED
        val viaLock = activity?.let { confirmUser(it, title, subtitle) }
        val ok = viaLock ?: CompletableDeferred<Boolean>().also { password = it }.await().also { password = null }
        return if (ok) Result.VERIFIED else Result.DECLINED
    }
}

@Composable
private fun rememberUserCheck(subtitle: String): UserCheck {
    val activity = LocalActivity.current as? FragmentActivity
    val title = stringResource(R.string.passkey_verify_title)
    return remember(activity, subtitle) { UserCheck(activity, title, subtitle) }
}

@Composable
private fun UserCheckDialog(check: UserCheck) {
    val pending = check.password ?: return
    val app = LocalContext.current.passApp
    val scope = rememberCoroutineScope()
    var value by remember(pending) { mutableStateOf("") }
    var wrong by remember(pending) { mutableStateOf(false) }
    var checking by remember(pending) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!checking) pending.complete(false) },
        title = { Text(stringResource(R.string.passkey_verify_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.passkey_verify_password))
                PasswordField(
                    value = value,
                    onValueChange = {
                        value = it
                        wrong = false
                    },
                    label = stringResource(R.string.master_password),
                    isError = wrong,
                    supportingText = if (wrong) stringResource(R.string.wrong_password) else null,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = value.isNotEmpty() && !checking,
                onClick = {
                    checking = true
                    scope.launch {
                        val ok = app.vault.checkPassword(value)
                        checking = false
                        if (ok) {
                            value = ""
                            pending.complete(true)
                        } else {
                            wrong = true
                        }
                    }
                },
            ) { Text(stringResource(R.string.passkey_verify_continue)) }
        },
        dismissButton = { TextButton(onClick = { pending.complete(false) }, enabled = !checking) { Text(stringResource(R.string.cancel)) } },
    )
}
