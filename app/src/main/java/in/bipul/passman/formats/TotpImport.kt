package `in`.bipul.passman.formats

import `in`.bipul.passman.otp.Base32
import `in`.bipul.passman.otp.OtpSecret
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * 2FA codes coming in from anywhere: QR codes, typed keys, Google Authenticator transfers, other
 * authenticator apps' export files, password managers' exports and on-device transfers. Each one
 * becomes a 2FA entry of its own, named after the service that issued it; it never joins a login.
 */
object TotpImport {

    /** What an authenticator app's export file holds. */
    sealed interface FileResult {
        data class Codes(val secrets: List<OtpSecret>) : FileResult

        /** A password-protected backup (Aegis, 2FAS…): it has to be exported again without encryption. */
        data object Encrypted : FileResult

        data object None : FileResult
    }

    /** The 2FA entry for [secret]: named after its issuer (or account). */
    fun itemFor(secret: OtpSecret, untitled: String = UNTITLED, now: Long = 0L): Item = Item(
        type = ItemType.LOGIN,
        name = nameFor(secret, untitled),
        login = Login(username = secret.account, totp = Totp.uri(secret)),
        created = now,
        updated = now,
    )

    fun nameFor(secret: OtpSecret, untitled: String = UNTITLED): String =
        secret.issuer.trim().ifBlank { secret.account.trim().ifBlank { untitled } }

    /** The issuer of a stored 2FA setup (otpauth:// URI), for naming items that have no name of their own. */
    fun issuerOf(totp: String): String = if (totp.isBlank()) "" else Totp.parse(totp)?.issuer.orEmpty()

    /** A 2FA code's identity (its secret), whatever way the setup is written. */
    fun secretKey(totp: String): String? = if (totp.isBlank()) null else Totp.parse(totp)?.let { Base32.encode(it.secret) }

    /**
     * Reads another authenticator app's export: Aegis, 2FAS, andOTP, FreeOTP+, LastPass Authenticator
     * and Bitwarden-style JSON, or any file listing otpauth:// links (Ente Auth, Proton Authenticator,
     * Aegis and others' plain-text exports).
     */
    fun readFile(text: String): FileResult {
        val t = text.trim().removePrefix("\uFEFF")
        if (t.startsWith("{") || t.startsWith("[")) {
            val json: Any? = try {
                if (t.startsWith("{")) JSONObject(t) else JSONArray(t)
            } catch (e: JSONException) {
                null
            }
            if (json != null) {
                val known = readJson(json)
                if (known != null) return known
                val links = mutableListOf<String>()
                collectLinks(json, links, 0)
                return codes(links.flatMap { Totp.parseAll(it) })
            }
        }
        val links = LINK.findAll(t.replace("\\/", "/")).map { it.value }.toList()
        return codes(links.flatMap { Totp.parseAll(it) })
    }

    private fun codes(secrets: List<OtpSecret>): FileResult = if (secrets.isEmpty()) FileResult.None else FileResult.Codes(secrets)

    private fun readJson(json: Any): FileResult? {
        if (json is JSONArray) {
            // andOTP: [{ secret, issuer, label, digits, period, algorithm, type }]
            val entries = objects(json)
            if (entries.isEmpty() || entries.none { it.has("secret") }) return null
            return codes(entries.mapNotNull { e ->
                secretOf(
                    secret = e.optString("secret"),
                    type = e.optString("type", "TOTP"),
                    algorithm = e.optString("algorithm", "SHA1"),
                    digits = e.optInt("digits", 6),
                    period = e.optInt("period", 30),
                    issuer = e.optString("issuer"),
                    account = e.optString("label"),
                )
            })
        }
        val root = json as JSONObject
        // Aegis: { header: { slots }, db: { entries: [...] } } – db is a Base64 string when encrypted.
        if (root.has("db") && root.has("header")) {
            val db = root.opt("db")
            if (db !is JSONObject) return FileResult.Encrypted
            return codes(objects(db.optJSONArray("entries")).mapNotNull { e ->
                val info = e.optJSONObject("info") ?: return@mapNotNull null
                secretOf(
                    secret = info.optString("secret"),
                    type = e.optString("type", "totp"),
                    algorithm = info.optString("algo", "SHA1"),
                    digits = info.optInt("digits", 6),
                    period = info.optInt("period", 30),
                    issuer = e.optString("issuer"),
                    account = e.optString("name"),
                )
            })
        }
        // 2FAS: { services: [{ name, secret, otp: { account, issuer, digits, period, algorithm, tokenType } }] }
        if (root.has("services") || root.has("servicesEncrypted")) {
            val services = objects(root.optJSONArray("services"))
            if (services.isEmpty() && root.optString("servicesEncrypted").isNotBlank()) return FileResult.Encrypted
            return codes(services.mapNotNull { s ->
                val otp = s.optJSONObject("otp") ?: JSONObject()
                secretOf(
                    secret = s.optString("secret"),
                    type = otp.optString("tokenType", "TOTP"),
                    algorithm = otp.optString("algorithm", "SHA1"),
                    digits = otp.optInt("digits", 6),
                    period = otp.optInt("period", 30),
                    issuer = otp.optString("issuer").ifBlank { s.optString("name") },
                    account = otp.optString("account").ifBlank { otp.optString("label").substringAfter(':') },
                )
            })
        }
        // FreeOTP+: { tokens: [{ secret: [bytes], issuerExt, label, algo, digits, period, type }] }
        if (root.has("tokens") && root.has("tokenOrder")) {
            return codes(objects(root.optJSONArray("tokens")).mapNotNull { e ->
                val raw = e.optJSONArray("secret") ?: return@mapNotNull null
                val bytes = ByteArray(raw.length()) { raw.optInt(it).toByte() }
                secretOf(
                    secret = Base32.encode(bytes),
                    type = e.optString("type", "TOTP"),
                    algorithm = e.optString("algo", "SHA1"),
                    digits = e.optInt("digits", 6),
                    period = e.optInt("period", 30),
                    issuer = e.optString("issuerExt").ifBlank { e.optString("issuerInt") },
                    account = e.optString("label"),
                )
            })
        }
        // LastPass Authenticator: { accounts: [{ issuerName, userName, secret, digits, timeStep, algorithm }] }
        val accounts = objects(root.optJSONArray("accounts"))
        if (accounts.isNotEmpty() && accounts.any { it.has("secret") }) {
            return codes(accounts.mapNotNull { a ->
                secretOf(
                    secret = a.optString("secret"),
                    type = "TOTP",
                    algorithm = a.optString("algorithm", "SHA1"),
                    digits = a.optInt("digits", 6),
                    period = a.optInt("timeStep", 30),
                    issuer = a.optString("issuerName").ifBlank { a.optString("originalIssuerName") },
                    account = a.optString("userName").ifBlank { a.optString("originalUserName") },
                )
            })
        }
        // Bitwarden (Authenticator) style: { items: [{ name, login: { username, totp } }] }
        val items = objects(root.optJSONArray("items"))
        if (items.any { it.optJSONObject("login")?.optString("totp").orEmpty().isNotBlank() }) {
            return codes(items.mapNotNull { i ->
                val login = i.optJSONObject("login") ?: return@mapNotNull null
                val parsed = Totp.parse(login.optString("totp")) ?: return@mapNotNull null
                OtpSecret(
                    parsed.secret, parsed.algorithm, parsed.digits, parsed.period,
                    issuer = parsed.issuer.ifBlank { i.optString("name") },
                    account = parsed.account.ifBlank { login.optString("username") },
                )
            })
        }
        return null
    }

    private fun secretOf(secret: String, type: String, algorithm: String, digits: Int, period: Int, issuer: String, account: String): OtpSecret? {
        val key = Base32.decode(secret) ?: return null
        val cleanIssuer = issuer.trim()
        val cleanAccount = account.trim().let { a -> if (cleanIssuer.isNotEmpty() && a.startsWith("$cleanIssuer:")) a.substringAfter(':').trim() else a }
        return when (type.trim().uppercase()) {
            "STEAM" -> OtpSecret(key, "STEAM", 5, 30, cleanIssuer.ifBlank { "Steam" }, cleanAccount)
            "TOTP", "" -> {
                val algo = algorithm.trim().uppercase().replace("-", "").ifBlank { "SHA1" }
                if (algo !in setOf("SHA1", "SHA256", "SHA512") || digits !in 6..8 || period !in 1..3600) null
                else OtpSecret(key, algo, digits, period, cleanIssuer, cleanAccount)
            }
            else -> null // HOTP, mOTP, Yandex: not time-based codes PassManager can make.
        }
    }

    private fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }

    private fun collectLinks(value: Any?, out: MutableList<String>, depth: Int) {
        if (depth > 12) return
        when (value) {
            is JSONObject -> value.keys().forEach { collectLinks(value.opt(it), out, depth + 1) }
            is JSONArray -> for (i in 0 until value.length()) collectLinks(value.opt(i), out, depth + 1)
            is String -> if (value.startsWith("otpauth://", true) || value.startsWith("otpauth-migration://", true) || value.startsWith("steam://", true)) out += value.trim()
        }
    }

    const val UNTITLED = "Untitled"

    private val LINK = Regex("(?:otpauth(?:-migration)?|steam)://[^\\s\"'<>,;]+", RegexOption.IGNORE_CASE)
}
