package `in`.bipul.passman.passkey

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import androidx.credentials.exceptions.ClearCredentialException
import androidx.credentials.exceptions.CreateCredentialException
import androidx.credentials.exceptions.CreateCredentialNoCreateOptionException
import androidx.credentials.exceptions.CreateCredentialUnknownException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialUnknownException
import androidx.credentials.provider.AuthenticationAction
import androidx.credentials.provider.BeginCreateCredentialRequest
import androidx.credentials.provider.BeginCreateCredentialResponse
import androidx.credentials.provider.BeginCreatePasswordCredentialRequest
import androidx.credentials.provider.BeginCreatePublicKeyCredentialRequest
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPasswordOption
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CreateEntry
import androidx.credentials.provider.CredentialEntry
import androidx.credentials.provider.CredentialProviderService
import androidx.credentials.provider.PasswordCredentialEntry
import androidx.credentials.provider.ProviderClearCredentialStateRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import `in`.bipul.passman.R
import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.autofill.FillTarget
import `in`.bipul.passman.autofill.LoginMatcher
import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.passApp
import `in`.bipul.passman.vault.VaultState
import kotlinx.coroutines.runBlocking
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android 14+ Credential Manager provider service: serves WebAuthn passkeys (FIDO2 / ES256)
 * and vault passwords to browsers and native apps completely offline.
 *
 * When the vault is locked, zero credential metadata is exposed — only a single
 * "Unlock PassManager" authentication action is returned.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class PassCredentialService : CredentialProviderService() {

    override fun onBeginGetCredentialRequest(
        request: BeginGetCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginGetCredentialResponse, GetCredentialException>,
    ) {
        val callingAppInfo = request.callingAppInfo
        val app = callingAppInfo?.packageName.orEmpty()
        val keyOptions = request.beginGetCredentialOptions.filterIsInstance<BeginGetPublicKeyCredentialOption>()
        val caller = try {
            callingAppInfo?.let { PrivilegedApps.resolveCaller(this, it) }
        } catch (e: PasskeyError.SecurityError) {
            PasskeyDiagnostics.recordWithout(keyOptions, app, "", PasskeyVerdict.CALLER_NOT_VERIFIED)
            callback.onError(GetCredentialUnknownException(e.message))
            return
        }

        val state = ensureVaultReady()
        when (state) {
            VaultState.Locked -> {
                PasskeyDiagnostics.recordWithout(keyOptions, app, caller?.origin.orEmpty(), PasskeyVerdict.LOCKED)
                val unlockAction = AuthenticationAction(
                    title = getString(R.string.credential_unlock_title),
                    pendingIntent = CredentialEntries.mutablePendingIntent(this, CredentialActivity.unlockGetIntent(this)),
                )
                callback.onResult(BeginGetCredentialResponse(authenticationActions = listOf(unlockAction)))
            }
            is VaultState.Open -> {
                val response = CredentialEntries.buildGetResponse(this, state, request, caller)
                callback.onResult(response)
            }
            else -> {
                PasskeyDiagnostics.recordWithout(keyOptions, app, caller?.origin.orEmpty(), PasskeyVerdict.NO_VAULT)
                callback.onResult(BeginGetCredentialResponse())
            }
        }
    }

    override fun onBeginCreateCredentialRequest(
        request: BeginCreateCredentialRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<BeginCreateCredentialResponse, CreateCredentialException>,
    ) {
        val callingAppInfo = request.callingAppInfo
        val caller = try {
            callingAppInfo?.let { PrivilegedApps.resolveCaller(this, it) }
        } catch (e: PasskeyError.SecurityError) {
            callback.onError(CreateCredentialUnknownException(e.message))
            return
        }

        val state = ensureVaultReady()
        if (state !is VaultState.Open && state != VaultState.Locked) {
            callback.onError(CreateCredentialNoCreateOptionException(getString(R.string.credential_no_vault)))
            return
        }

        when (request) {
            is BeginCreatePublicKeyCredentialRequest -> {
                val parsed = try {
                    WebAuthn.parseCreateOptions(request.requestJson)
                } catch (e: PasskeyError.NotSupported) {
                    callback.onError(CreateCredentialNoCreateOptionException(e.message))
                    return
                } catch (e: PasskeyError.InvalidRequest) {
                    callback.onError(CreateCredentialUnknownException(e.message))
                    return
                }
                if (caller != null && caller.isPrivilegedBrowser &&
                    !WebAuthn.isValidRpIdForOrigin(parsed.rpId, caller.origin, PublicSuffixes.get(this))
                ) {
                    callback.onError(CreateCredentialUnknownException("rpId ${parsed.rpId} is not valid for origin ${caller.origin}"))
                    return
                }
                val entry = CreateEntry.Builder(
                    accountName = getString(R.string.app_name),
                    pendingIntent = CredentialEntries.mutablePendingIntent(this, CredentialActivity.createPasskeyIntent(this)),
                )
                    .setDescription(getString(R.string.credential_save_passkey_desc))
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_passkey))
                    .build()
                callback.onResult(BeginCreateCredentialResponse(createEntries = listOf(entry)))
            }

            is BeginCreatePasswordCredentialRequest -> {
                if (!passApp.settings.current.offerToSave) {
                    callback.onResult(BeginCreateCredentialResponse())
                    return
                }
                val entry = CreateEntry.Builder(
                    accountName = getString(R.string.app_name),
                    pendingIntent = CredentialEntries.mutablePendingIntent(this, CredentialActivity.createPasswordIntent(this)),
                )
                    .setDescription(getString(R.string.credential_save_password_desc))
                    .setIcon(Icon.createWithResource(this, R.drawable.ic_key))
                    .build()
                callback.onResult(BeginCreateCredentialResponse(createEntries = listOf(entry)))
            }

            else -> callback.onError(CreateCredentialNoCreateOptionException())
        }
    }

    override fun onClearCredentialStateRequest(
        request: ProviderClearCredentialStateRequest,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<Void?, ClearCredentialException>,
    ) {
        callback.onResult(null)
    }

    private fun ensureVaultReady(): VaultState {
        val app = passApp
        app.autoLock.lockIfDue()
        if (app.vault.current == VaultState.Loading) {
            runBlocking { app.vault.load() }
        }
        return app.vault.current
    }
}

/** Shared Credential Manager entry builders used by both [PassCredentialService] and [CredentialActivity]. */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
internal object CredentialEntries {
    private val requestCodes = AtomicInteger(10_000)

    fun mutablePendingIntent(context: Context, intent: Intent): PendingIntent = PendingIntent.getActivity(
        context,
        requestCodes.getAndIncrement(),
        intent,
        PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun buildGetResponse(
        context: Context,
        state: VaultState.Open,
        request: BeginGetCredentialRequest,
        caller: CallerOrigin?,
    ): BeginGetCredentialResponse {
        val entries = mutableListOf<CredentialEntry>()
        for (option in request.beginGetCredentialOptions) {
            when (option) {
                is BeginGetPublicKeyCredentialOption -> {
                    val app = request.callingAppInfo?.packageName.orEmpty()
                    val origin = caller?.origin.orEmpty()
                    val parsed = try {
                        WebAuthn.parseGetOptions(option.requestJson)
                    } catch (_: PasskeyError) {
                        PasskeyDiagnostics.recordWithout(listOf(option), app, origin, PasskeyVerdict.UNREADABLE_REQUEST)
                        continue
                    }
                    if (caller != null && caller.isPrivilegedBrowser &&
                        !WebAuthn.isValidRpIdForOrigin(parsed.rpId, caller.origin, PublicSuffixes.get(context))
                    ) {
                        PasskeyDiagnostics.record(context, state.active, app, origin, parsed.rpId, parsed.allowCredentialIds, 0, PasskeyVerdict.SITE_NOT_ALLOWED)
                        continue
                    }
                    val matches = WebAuthn.findMatchingPasskeys(state.active, parsed.rpId, parsed.allowCredentialIds)
                    PasskeyDiagnostics.record(context, state.active, app, origin, parsed.rpId, parsed.allowCredentialIds, matches.size)
                    for ((item, passkey) in matches) {
                        val username = passkey.userName.ifBlank { passkey.userDisplayName.ifBlank { item.login.username.ifBlank { item.name } } }
                        val displayName = passkey.userDisplayName.takeIf { it.isNotBlank() && it != username }
                            ?: item.name.takeIf { it.isNotBlank() && it != username }
                        val pi = mutablePendingIntent(context, CredentialActivity.getPasskeyIntent(context, item.id, passkey.credentialId))
                        val builder = PublicKeyCredentialEntry.Builder(context, username, pi, option)
                            .setDisplayName(displayName)
                            .setIcon(Icon.createWithResource(context, R.drawable.ic_passkey))
                            .setAutoSelectAllowed(false)
                        if (passkey.lastUsed > 0L) builder.setLastUsedTime(Instant.ofEpochMilli(passkey.lastUsed))
                        entries += builder.build()
                    }
                }

                is BeginGetPasswordOption -> {
                    if (caller == null) continue
                    val target = fillTargetOf(caller)
                    val matcher = LoginMatcher(PublicSuffixes.get(context))
                    val allowed = option.allowedUserIds
                    val matches = matcher.matches(state.active, target)
                        .filter { it.login.password.isNotEmpty() }
                        .filter { allowed.isEmpty() || it.login.username in allowed }
                    for (item in matches) {
                        val username = item.login.username.ifBlank { item.name }
                        val displayName = item.name.takeIf { it.isNotBlank() && it != username }
                        val pi = mutablePendingIntent(context, CredentialActivity.getPasswordIntent(context, item.id))
                        val builder = PasswordCredentialEntry.Builder(context, username, pi, option)
                            .setDisplayName(displayName)
                            .setIcon(Icon.createWithResource(context, R.drawable.ic_key))
                            .setAutoSelectAllowed(false)
                        entries += builder.build()
                    }
                }
            }
        }
        return BeginGetCredentialResponse(credentialEntries = entries)
    }

    fun fillTargetOf(caller: CallerOrigin): FillTarget {
        val domain = if (caller.isPrivilegedBrowser) Domains.hostOf(caller.origin) else null
        return FillTarget(
            packageName = caller.packageName,
            webDomain = domain,
            browser = caller.isPrivilegedBrowser,
            siteHint = domain,
        )
    }
}
