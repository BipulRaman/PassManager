package `in`.bipul.passman.passkey

import android.content.Context
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import `in`.bipul.passman.autofill.PublicSuffixes
import `in`.bipul.passman.vault.Item
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Why PassManager offered (or didn't offer) its passkeys for a sign-in. */
enum class PasskeyVerdict {
    OFFERED,

    /** The vault was locked: only "Unlock PassManager" was offered (under the sheet's sign-in options). */
    LOCKED,

    /** No passkey for the site in the vault. */
    NO_PASSKEY_FOR_SITE,

    /** The site asked for specific passkeys (its account's), and the vault's passkeys for it aren't among them. */
    NOT_FOR_THIS_ACCOUNT,

    /** The page's address isn't allowed to use passkeys for the site it named. */
    SITE_NOT_ALLOWED,

    /** The app asking couldn't be verified as a trusted browser (or as itself). */
    CALLER_NOT_VERIFIED,

    /** The request couldn't be read. */
    UNREADABLE_REQUEST,

    /** There's no vault on this phone. */
    NO_VAULT,
}

/**
 * The last passkey sign-in PassManager was asked about. [requested]: how many specific passkeys the
 * site asked for (0: any of its passkeys); [forSite]: the vault's passkeys for [rpId], with their
 * [accounts]; [similar]: other names of the same site the vault has passkeys for.
 */
data class PasskeyCheck(
    val at: Long,
    val app: String,
    val origin: String,
    val rpId: String,
    val requested: Int,
    val forSite: Int,
    val offered: Int,
    val verdict: PasskeyVerdict,
    val accounts: List<String> = emptyList(),
    val similar: List<String> = emptyList(),
)

/**
 * Remembers the last passkey request (in memory only: never written anywhere), so the Passkeys screen
 * can say why a site's passkey prompt did or didn't list PassManager.
 */
object PasskeyDiagnostics {
    private val last = MutableStateFlow<PasskeyCheck?>(null)
    val checks: StateFlow<PasskeyCheck?> = last.asStateFlow()

    /** A request PassManager couldn't look into (locked, caller not verified, no vault). */
    fun recordWithout(options: List<BeginGetPublicKeyCredentialOption>, app: String, origin: String, verdict: PasskeyVerdict) {
        val option = options.firstOrNull() ?: return
        val parsed = try {
            WebAuthn.parseGetOptions(option.requestJson)
        } catch (_: PasskeyError) {
            null
        }
        last.value = PasskeyCheck(
            at = System.currentTimeMillis(),
            app = app,
            origin = origin,
            rpId = parsed?.rpId.orEmpty(),
            requested = parsed?.allowCredentialIds?.size ?: 0,
            forSite = 0,
            offered = 0,
            verdict = if (parsed == null && verdict == PasskeyVerdict.LOCKED) PasskeyVerdict.UNREADABLE_REQUEST else verdict,
        )
    }

    /** A request looked into with the vault open: what it asked for, what the vault has, what was offered. */
    fun record(
        context: Context,
        items: List<Item>,
        app: String,
        origin: String,
        rpId: String,
        requested: Set<String>,
        offered: Int,
        verdict: PasskeyVerdict? = null,
    ) {
        val forSite = WebAuthn.findMatchingPasskeys(items, rpId)
        val suffixes = PublicSuffixes.get(context)
        val site = suffixes.registrable(rpId) ?: rpId
        val similar = items.asSequence()
            .filter { !it.inTrash }
            .flatMap { it.login.passkeys.asSequence() }
            .map { it.rpId.lowercase() }
            .filter { it != rpId && (suffixes.registrable(it) ?: it) == site }
            .distinct()
            .toList()
        last.value = PasskeyCheck(
            at = System.currentTimeMillis(),
            app = app,
            origin = origin,
            rpId = rpId,
            requested = requested.size,
            forSite = forSite.size,
            offered = offered,
            verdict = verdict ?: when {
                offered > 0 -> PasskeyVerdict.OFFERED
                forSite.isEmpty() -> PasskeyVerdict.NO_PASSKEY_FOR_SITE
                else -> PasskeyVerdict.NOT_FOR_THIS_ACCOUNT
            },
            accounts = forSite.map { (item, p) -> p.userName.ifBlank { p.userDisplayName.ifBlank { item.login.username } } }.filter { it.isNotBlank() }.distinct(),
            similar = similar,
        )
    }

    /** The vault locked: keeps what the request said, drops what came from the vault (account names, other sites). */
    fun forgetVaultDetails() {
        last.value = last.value?.copy(accounts = emptyList(), similar = emptyList())
    }
}
