package `in`.bipul.passman.passkey

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.credentials.provider.CallingAppInfo
import `in`.bipul.passman.R

/** Verified caller identity for a Credential Manager request. */
data class CallerOrigin(
    val origin: String,
    val isPrivilegedBrowser: Boolean,
    val packageName: String,
)

/**
 * Loads the bundled offline allowlist of privileged browsers (Chrome, Firefox, Edge, Brave,
 * Samsung Internet, Opera, Vivaldi, DuckDuckGo, Vanadium…) so PassManager can verify browser
 * origins cryptographically without any internet access.
 */
object PrivilegedApps {
    @Volatile
    private var cached: String? = null

    fun allowlist(context: Context): String = cached ?: synchronized(this) {
        cached ?: context.resources.openRawResource(R.raw.privileged_apps).bufferedReader().use { it.readText() }
            .also { cached = it }
    }

    /**
     * Resolves the caller's WebAuthn origin:
     * - For a privileged browser whose package + signing cert match [allowlist], returns its
     *   supplied web origin (`https://...`) with [CallerOrigin.isPrivilegedBrowser] = true.
     * - For an unprivileged app trying to spoof an origin, throws [PasskeyError.SecurityError].
     * - For a native Android app (no spoofed origin), derives `android:apk-key-hash:<sha256>`
     *   from its signing certificate with [CallerOrigin.isPrivilegedBrowser] = false.
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun resolveCaller(context: Context, callingAppInfo: CallingAppInfo): CallerOrigin {
        val browserOrigin = try {
            callingAppInfo.getOrigin(allowlist(context))
        } catch (e: IllegalStateException) {
            throw PasskeyError.SecurityError("Calling app ${callingAppInfo.packageName} is not an allowlisted browser")
        }
        if (browserOrigin != null) {
            return CallerOrigin(
                origin = browserOrigin,
                isPrivilegedBrowser = true,
                packageName = callingAppInfo.packageName,
            )
        }
        val signingInfo = callingAppInfo.signingInfo
        val cert = signingInfo.apkContentsSigners?.firstOrNull()
            ?: signingInfo.signingCertificateHistory?.firstOrNull()
            ?: throw PasskeyError.SecurityError("Missing signing certificate for ${callingAppInfo.packageName}")
        val hash = Base64Url.encode(PasskeyCrypto.sha256(cert.toByteArray()))
        return CallerOrigin(
            origin = "android:apk-key-hash:$hash",
            isPrivilegedBrowser = false,
            packageName = callingAppInfo.packageName,
        )
    }
}
