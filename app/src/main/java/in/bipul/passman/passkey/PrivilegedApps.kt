package `in`.bipul.passman.passkey

import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.credentials.provider.CallingAppInfo
import `in`.bipul.passman.R
import org.json.JSONArray
import org.json.JSONObject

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

    @Volatile
    private var certificates: Map<String, Set<String>>? = null

    /**
     * The allowlist, with release signing keys only. Entries for "userdebug" builds are dropped: some
     * are public test keys (the AOSP platform key, Chromium's debug key) that anyone can sign with, and
     * Android honours them on userdebug ROMs.
     */
    fun allowlist(context: Context): String = cached ?: synchronized(this) {
        cached ?: releaseOnly(context.resources.openRawResource(R.raw.privileged_apps).bufferedReader().use { it.readText() })
            .also { cached = it }
    }

    /** [json] (the allowlist format) without any signature that isn't a release build's. */
    internal fun releaseOnly(json: String): String {
        val root = JSONObject(json)
        val apps = root.optJSONArray("apps") ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until apps.length()) {
            val app = apps.optJSONObject(i) ?: continue
            val info = app.optJSONObject("info") ?: continue
            val signatures = info.optJSONArray("signatures") ?: continue
            val release = JSONArray()
            for (j in 0 until signatures.length()) {
                val signature = signatures.optJSONObject(j) ?: continue
                if (signature.optString("build") == "release") release.put(signature)
            }
            if (release.length() == 0) continue
            info.put("signatures", release)
            kept.put(app)
        }
        return root.put("apps", kept).toString()
    }

    /** Each allowlisted browser's release signing certificates (SHA-256, "AB:CD:…"), by package name. */
    fun browserCertificates(context: Context): Map<String, Set<String>> = certificates ?: synchronized(this) {
        certificates ?: certificatesOf(allowlist(context)).also { certificates = it }
    }

    internal fun certificatesOf(json: String): Map<String, Set<String>> {
        val apps = JSONObject(json).optJSONArray("apps") ?: return emptyMap()
        val out = HashMap<String, MutableSet<String>>()
        for (i in 0 until apps.length()) {
            val info = apps.optJSONObject(i)?.optJSONObject("info") ?: continue
            val pkg = info.optString("package_name").takeIf { it.isNotBlank() } ?: continue
            val signatures = info.optJSONArray("signatures") ?: continue
            for (j in 0 until signatures.length()) {
                val fp = signatures.optJSONObject(j)?.optString("cert_fingerprint_sha256")?.trim()?.uppercase().orEmpty()
                if (fp.isNotEmpty()) out.getOrPut(pkg) { HashSet() } += fp
            }
        }
        return out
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
