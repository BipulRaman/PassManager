package `in`.bipul.passman.autofill

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import `in`.bipul.passman.passkey.PrivilegedApps
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether an app may say which website it shows: only a browser whose installed copy is signed with
 * that browser's real release key (pinned in the bundled allowlist). A package name alone proves
 * nothing: anyone can publish or sideload an app under a browser's name and claim any website.
 */
internal object TrustedBrowsers {
    private class Checked(val updated: Long, val trusted: Boolean)

    private val cache = ConcurrentHashMap<String, Checked>()

    fun isTrusted(context: Context, packageName: String): Boolean {
        val pinned = PrivilegedApps.browserCertificates(context)[packageName] ?: return false
        val pm = context.packageManager
        return try {
            val updated = pm.getPackageInfo(packageName, 0).lastUpdateTime
            cache[packageName]?.takeIf { it.updated == updated }?.trusted
                ?: matches(signingCertificates(pm, packageName), pinned).also { cache[packageName] = Checked(updated, it) }
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
    }

    /** Whether any of [certificates] (DER) has one of the [pinned] SHA-256 fingerprints ("AB:CD:…"). */
    internal fun matches(certificates: List<ByteArray>, pinned: Set<String>): Boolean =
        certificates.any { fingerprint(it) in pinned }

    internal fun fingerprint(certificate: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(certificate).joinToString(":") { "%02X".format(it) }

    /**
     * The package's signing certificates. With key rotation, the earlier keys in its proven history
     * count too: the browser's own key signed off on each newer one.
     */
    private fun signingCertificates(pm: PackageManager, packageName: String): List<ByteArray> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return emptyList()
            val signers = if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
            signers.orEmpty().map { it.toByteArray() }
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures.orEmpty().map { it.toByteArray() }
        }
}
