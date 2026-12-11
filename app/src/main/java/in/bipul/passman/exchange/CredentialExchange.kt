package `in`.bipul.passman.exchange

import android.app.Activity
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import androidx.credentials.providerevents.ProviderEventsManager
import androidx.credentials.providerevents.exception.ClearExportException
import androidx.credentials.providerevents.exception.ImportCredentialsCancellationException
import androidx.credentials.providerevents.exception.ImportCredentialsException
import androidx.credentials.providerevents.exception.ImportCredentialsNoExportOptionException
import androidx.credentials.providerevents.exception.RegisterExportException
import androidx.credentials.providerevents.transfer.ClearExportRequest
import androidx.credentials.providerevents.transfer.ExportEntry
import androidx.credentials.providerevents.transfer.ImportCredentialsRequest
import androidx.credentials.providerevents.transfer.RegisterExportRequest
import `in`.bipul.passman.R
import `in`.bipul.passman.formats.Cxf
import `in`.bipul.passman.passkey.Base64Url
import `in`.bipul.passman.ui.vault.appLabel
import `in`.bipul.passman.vault.Item
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Android's on-device credential transfer (FIDO Credential Exchange, through Google Play services):
 * copying passwords, passkeys and 2FA codes from another password manager on this phone (Google
 * Password Manager, Bitwarden, 1Password…), or letting one of them copy PassManager's.
 *
 * Copying out is offered only for a short while after the user asks, under a random one-time ID
 * that the export screen checks, and every copy needs the master password (or a fresh unlock).
 */
object CredentialExchange {

    sealed interface ImportOutcome {
        data class Items(val items: List<Item>, val from: String) : ImportOutcome

        data object Cancelled : ImportOutcome

        /** No app on the phone offers its credentials. */
        data object NothingOffered : ImportOutcome

        /** The transfer couldn't run (Google Play services missing or too old, or a bad payload); [reason] says why. */
        data class Failed(val reason: String) : ImportOutcome
    }

    /** How long another app may come and copy PassManager's credentials after the user allows it. */
    const val OFFER_MILLIS = 30 * 60_000L

    /** The credential selector that launches the export screen lives in Google Play services. */
    const val SELECTOR_PACKAGE = "com.google.android.gms"

    private const val PREFS = "exchange"
    private const val KEY_ID = "export_id"
    private const val KEY_UNTIL = "export_until"

    private val random = SecureRandom()

    /** Copies credentials from another password manager the user picks on Android's selector. */
    suspend fun importFrom(activity: Activity): ImportOutcome = try {
        val request = ImportCredentialsRequest(Cxf.IMPORT_TYPES, emptySet())
        val response = ProviderEventsManager.create(activity).importCredentials(activity, request)
        val items = withContext(Dispatchers.Default) { Cxf.read(response.response.responseJson) }
        ImportOutcome.Items(items, appName(activity, response.callingAppInfo.packageName))
    } catch (e: ImportCredentialsCancellationException) {
        ImportOutcome.Cancelled
    } catch (e: ImportCredentialsNoExportOptionException) {
        ImportOutcome.NothingOffered
    } catch (e: ImportCredentialsException) {
        ImportOutcome.Failed(reason(e.type, e.errorMessage))
    } catch (e: JSONException) {
        ImportOutcome.Failed(reason(e.javaClass.simpleName, e.message))
    } catch (e: RuntimeException) {
        // No Google Play services (or a version without credential transfer).
        ImportOutcome.Failed(reason(e.javaClass.simpleName, e.message))
    }

    /** When the current offer to other apps ends, or 0 if PassManager isn't offering its credentials. */
    fun offeredUntil(context: Context): Long {
        val until = prefs(context).getLong(KEY_UNTIL, 0L)
        return if (until > System.currentTimeMillis()) until else 0L
    }

    /**
     * Lets other password managers on the phone ask to copy PassManager's credentials, for
     * [OFFER_MILLIS]. Null when it worked; otherwise why it didn't.
     */
    suspend fun offer(context: Context): String? {
        val id = Base64Url.encode(ByteArray(32).also(random::nextBytes))
        val until = System.currentTimeMillis() + OFFER_MILLIS
        val icon = ContextCompat.getDrawable(context, R.mipmap.ic_launcher)?.toBitmap(96, 96) ?: return "No app icon"
        val entry = ExportEntry(
            id,
            context.getString(R.string.app_name),
            context.getString(R.string.exchange_entry_user),
            icon,
            Cxf.EXPORT_TYPES,
        )
        return try {
            ProviderEventsManager.create(context).registerExport(RegisterExportRequest.create(context, listOf(entry)))
            prefs(context).edit { putString(KEY_ID, id).putLong(KEY_UNTIL, until) }
            null
        } catch (e: RegisterExportException) {
            reason(e.type, e.errorMessage)
        } catch (e: RuntimeException) {
            reason(e.javaClass.simpleName, e.message)
        }
    }

    /** What went wrong, for the error dialog: the error's kind (the library's type names survive R8) and message. */
    private fun reason(kind: String, message: String?): String =
        listOfNotNull(kind.substringAfterLast('.').takeIf { it.isNotBlank() }, message?.takeIf { it.isNotBlank() }).joinToString(": ")

    /** Stops offering PassManager's credentials to other apps. */
    suspend fun withdraw(context: Context) {
        val had = prefs(context).contains(KEY_ID)
        prefs(context).edit { remove(KEY_ID).remove(KEY_UNTIL) }
        if (!had) return
        try {
            ProviderEventsManager.create(context).clearExport(ClearExportRequest())
        } catch (e: ClearExportException) {
            // The offer ends anyway: the export screen refuses its ID now.
        } catch (e: RuntimeException) {
            // Same.
        }
    }

    /** Clears an offer whose time is up (on app start), so PassManager stops showing in other apps' lists. */
    suspend fun withdrawIfExpired(context: Context) {
        val p = prefs(context)
        if (p.contains(KEY_ID) && p.getLong(KEY_UNTIL, 0L) <= System.currentTimeMillis()) withdraw(context)
    }

    /** Whether [id] is the current, unexpired offer's (compared in constant time). */
    fun isCurrentOffer(context: Context, id: String?): Boolean {
        val p = prefs(context)
        val expected = p.getString(KEY_ID, null) ?: return false
        if (id == null || p.getLong(KEY_UNTIL, 0L) <= System.currentTimeMillis()) return false
        return MessageDigest.isEqual(expected.toByteArray(), id.toByteArray())
    }

    /** An app's name for the screens: Google Password Manager lives inside Google Play services. */
    fun appName(context: Context, packageName: String): String =
        if (packageName == SELECTOR_PACKAGE) context.getString(R.string.exchange_google) else appLabel(context, packageName)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
