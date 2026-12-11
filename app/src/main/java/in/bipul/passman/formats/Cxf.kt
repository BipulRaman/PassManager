package `in`.bipul.passman.formats

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.otp.Base32
import `in`.bipul.passman.otp.OtpSecret
import `in`.bipul.passman.otp.Totp
import `in`.bipul.passman.passkey.Base64Url
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.CustomField
import `in`.bipul.passman.vault.Identity
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.LoginKind
import `in`.bipul.passman.vault.Passkey
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Locale

/**
 * The FIDO Alliance Credential Exchange Format (CXF 1.0): how password managers hand passwords,
 * passkeys, 2FA codes, cards, notes and addresses to each other in Android's on-device credential
 * transfer (and Apple's, Bitwarden's, 1Password's…).
 */
object Cxf {
    const val EXPORTER_RP_ID = "passman.bipul.in"
    const val EXPORTER_NAME = "PassManager"

    const val BASIC_AUTH = "basic-auth"
    const val PASSKEY = "passkey"
    const val TOTP = "totp"
    const val NOTE = "note"
    const val CREDIT_CARD = "credit-card"
    const val ADDRESS = "address"
    const val PERSON_NAME = "person-name"
    const val CUSTOM_FIELDS = "custom-fields"
    const val API_KEY = "api-key"
    const val SSH_KEY = "ssh-key"
    const val WIFI = "wifi"
    const val DRIVERS_LICENSE = "drivers-license"
    const val PASSPORT = "passport"
    const val IDENTITY_DOCUMENT = "identity-document"

    /** What PassManager writes when it's copied to another app. */
    val EXPORT_TYPES = setOf(BASIC_AUTH, PASSKEY, TOTP, NOTE, CREDIT_CARD, ADDRESS, PERSON_NAME, CUSTOM_FIELDS)

    /** What PassManager takes in (API keys, SSH keys, Wi-Fi and documents are kept as fields). */
    val IMPORT_TYPES = EXPORT_TYPES + setOf(API_KEY, SSH_KEY, WIFI, DRIVERS_LICENSE, PASSPORT, IDENTITY_DOCUMENT)

    /** A finished export: the CXF JSON, and what went into it. */
    class Export(
        val json: String,
        /** Passwords (username and password). */
        val logins: Int,
        val passkeys: Int,
        val codes: Int,
        val cards: Int,
        val notes: Int,
        val identities: Int,
        /** Passkeys left out: CXF only carries passkeys whose signature counter is zero. */
        val skippedPasskeys: Int,
        /** Entries written, whatever they hold. */
        val items: Int,
    )

    /** The active [items] as a CXF document holding only the credential [types] asked for (all of them if empty). */
    fun write(items: List<Item>, types: Set<String> = emptySet(), now: Long = System.currentTimeMillis()): Export {
        val wanted = types.ifEmpty { EXPORT_TYPES }
        val out = JSONArray()
        val folders = LinkedHashMap<String, MutableList<String>>()
        var logins = 0
        var passkeys = 0
        var codes = 0
        var cards = 0
        var notes = 0
        var identities = 0
        var skipped = 0
        var entries = 0
        for (item in items.filter { !it.inTrash }) {
            val credentials = JSONArray()
            fun add(type: String, credential: JSONObject): Boolean {
                if (type !in wanted) return false
                credentials.put(credential.put("type", type))
                return true
            }
            val extra = item.fields.toMutableList()
            var itemPasskeys = 0
            var itemCodes = 0
            var itemPassword = false
            when (item.type) {
                ItemType.LOGIN -> {
                    val l = item.login
                    if (item.kind == LoginKind.PASSWORD && (l.username.isNotBlank() || l.password.isNotEmpty())) {
                        itemPassword = add(BASIC_AUTH, JSONObject().apply {
                            if (l.username.isNotBlank()) put("username", field("string", l.username))
                            if (l.password.isNotEmpty()) put("password", field("concealed-string", l.password))
                        }) && l.password.isNotEmpty()
                    }
                    for (p in l.passkeys) {
                        if (PASSKEY !in wanted) break
                        if (p.signCount != 0L) {
                            skipped++
                            continue
                        }
                        if (add(PASSKEY, passkey(p))) itemPasskeys++
                    }
                    val otp = Totp.parse(l.totp)
                    when {
                        otp == null -> Unit
                        otp.algorithm == "STEAM" -> extra += CustomField("Steam Guard", l.totp.trim(), hidden = true)
                        add(TOTP, totp(otp, item)) -> itemCodes++
                    }
                }
                ItemType.CARD -> add(CREDIT_CARD, card(item.card))
                ItemType.IDENTITY -> {
                    val i = item.identity
                    val name = JSONObject().apply {
                        text("title", i.title)
                        text("given", i.firstName)
                        text("given2", i.middleName)
                        text("surname", i.lastName)
                    }
                    if (name.length() > 0) add(PERSON_NAME, name)
                    val address = JSONObject().apply {
                        text("streetAddress", listOf(i.address1, i.address2).filter { it.isNotBlank() }.joinToString("\n"))
                        text("postalCode", i.postalCode)
                        text("city", i.city)
                        if (i.state.isNotBlank()) put("territory", field(if (SUBDIVISION.matches(i.state.trim())) "subdivision-code" else "string", i.state.trim()))
                        if (i.country.isNotBlank()) put("country", field(if (COUNTRY.matches(i.country.trim())) "country-code" else "string", i.country.trim()))
                        text("tel", i.phone)
                    }
                    if (address.length() > 0) add(ADDRESS, address)
                    extra += listOf(
                        CustomField("Email", i.email),
                        CustomField("Company", i.company),
                        CustomField("Username", i.username),
                        CustomField("Passport number", i.passport, hidden = true),
                        CustomField("Licence number", i.license, hidden = true),
                        CustomField("National ID", i.nationalId, hidden = true),
                    ).filter { it.value.isNotBlank() }
                }
                ItemType.NOTE -> Unit
            }
            if (item.notes.isNotBlank()) add(NOTE, JSONObject().put("content", field("string", item.notes)))
            if (extra.isNotEmpty()) {
                add(CUSTOM_FIELDS, JSONObject().put("fields", JSONArray(extra.map { f ->
                    val type = when {
                        f.hidden -> "concealed-string"
                        f.name.equals("Email", ignoreCase = true) && '@' in f.value -> "email"
                        else -> "string"
                    }
                    field(type, f.value).put("label", f.name)
                })))
            }
            if (credentials.length() == 0) continue

            val id = b64(item.id.toByteArray())
            out.put(JSONObject().apply {
                put("id", id)
                if (item.created > 0) put("creationAt", item.created / 1000)
                if (item.updated > 0) put("modifiedAt", item.updated / 1000)
                put("title", item.name)
                if (item.favorite) put("favorite", true)
                if (item.type == ItemType.LOGIN) scope(item.login.uris)?.let { put("scope", it) }
                put("credentials", credentials)
            })
            if (item.folder.isNotBlank()) folders.getOrPut(item.folder.trim()) { mutableListOf() } += id
            entries++
            passkeys += itemPasskeys
            codes += itemCodes
            when (item.type) {
                ItemType.LOGIN -> if (itemPassword) logins++
                ItemType.CARD -> cards++
                ItemType.NOTE -> notes++
                ItemType.IDENTITY -> identities++
            }
        }
        val collections = JSONArray(folders.map { (title, ids) ->
            JSONObject()
                .put("id", b64(sha256("folder:$title").copyOf(16)))
                .put("title", title)
                .put("items", JSONArray(ids.map { JSONObject().put("item", it) }))
        })
        val account = JSONObject()
            .put("id", b64(sha256("PassManager vault").copyOf(16)))
            .put("username", "")
            .put("email", "")
            .put("collections", collections)
            .put("items", out)
        val header = JSONObject()
            .put("version", JSONObject().put("major", 1).put("minor", 0))
            .put("exporterRpId", EXPORTER_RP_ID)
            .put("exporterDisplayName", EXPORTER_NAME)
            .put("timestamp", now / 1000)
            .put("accounts", JSONArray().put(account))
        return Export(header.toString(), logins, passkeys, codes, cards, notes, identities, skipped, entries)
    }

    /** The items in a CXF document (from Google Password Manager, Bitwarden, 1Password, Apple Passwords…); [now] dates undated items (0: unknown). */
    fun read(json: String, now: Long = 0L): List<Item> {
        val header = findHeader(JSONObject(json), 0) ?: return emptyList()
        val accounts = header.optJSONArray("accounts")?.let(::objects) ?: listOf(header)
        val out = mutableListOf<Item>()
        for (account in accounts) {
            val folderOf = HashMap<String, String>()
            collectFolders(account.optJSONArray("collections"), "", folderOf, 0)
            for (o in objects(account.optJSONArray("items"))) out += readItem(o, folderOf[o.optString("id")].orEmpty(), now)
        }
        return out
    }

    private fun findHeader(o: JSONObject, depth: Int): JSONObject? {
        if (o.has("accounts") || o.has("items")) return o
        if (depth > 3) return null
        for (key in o.keys()) {
            val child = o.opt(key)
            val found = when (child) {
                is JSONObject -> findHeader(child, depth + 1)
                is String -> if (child.trimStart().startsWith("{")) runCatching { findHeader(JSONObject(child), depth + 1) }.getOrNull() else null
                else -> null
            }
            if (found != null) return found
        }
        return null
    }

    private fun collectFolders(collections: JSONArray?, parent: String, into: MutableMap<String, String>, depth: Int) {
        if (collections == null || depth > 8) return
        for (c in objects(collections)) {
            val title = c.optString("title").trim()
            val path = listOf(parent, title).filter { it.isNotEmpty() }.joinToString("/")
            for (link in objects(c.optJSONArray("items"))) into.putIfAbsent(link.optString("item"), path)
            collectFolders(c.optJSONArray("subCollections"), path, into, depth + 1)
        }
    }

    private fun readItem(o: JSONObject, folder: String, now: Long): List<Item> {
        val title = o.optString("title").trim()
        val created = o.optLong("creationAt", 0L).takeIf { it > 0 }?.times(1000) ?: now
        val updated = o.optLong("modifiedAt", 0L).takeIf { it > 0 }?.times(1000) ?: created
        val scope = o.optJSONObject("scope")
        val uris = (strings(scope?.optJSONArray("urls")) +
            objects(scope?.optJSONArray("androidApps")).map { it.optString("bundleId").trim() }.filter { it.isNotEmpty() }.map { Domains.appUri(it) })
            .filter { it.isNotBlank() }.distinct()

        val basics = mutableListOf<Pair<String, String>>()
        val passkeys = mutableListOf<Passkey>()
        // Each 2FA code: (its otpauth:// setup, its account).
        val codes = mutableListOf<Pair<String, String>>()
        val notes = mutableListOf<String>()
        val fields = mutableListOf<CustomField>()
        var card: Card? = null
        var identity: Identity? = null
        for (c in objects(o.optJSONArray("credentials"))) {
            when (c.optString("type")) {
                BASIC_AUTH -> basics += value(c, "username") to value(c, "password")
                PASSKEY -> passkey(c, title, created)?.let(passkeys::add)
                TOTP -> totp(c, title)?.let { codes += it to c.optString("username").trim() }
                NOTE -> value(c, "content").takeIf { it.isNotBlank() }?.let(notes::add)
                CREDIT_CARD -> {
                    val (month, year) = yearMonth(value(c, "expiryDate"))
                    card = Card(
                        holder = value(c, "fullName"),
                        number = value(c, "number"),
                        brand = value(c, "cardType"),
                        expMonth = month,
                        expYear = year,
                        code = value(c, "verificationNumber"),
                        pin = value(c, "pin"),
                    )
                }
                PERSON_NAME -> identity = (identity ?: Identity()).copy(
                    title = value(c, "title"),
                    firstName = value(c, "given").ifBlank { value(c, "givenInformal") },
                    middleName = value(c, "given2"),
                    lastName = listOf(value(c, "surnamePrefix"), value(c, "surname"), value(c, "surname2")).filter { it.isNotBlank() }.joinToString(" "),
                )
                ADDRESS -> {
                    val lines = value(c, "streetAddress").lines().map { it.trim() }.filter { it.isNotEmpty() }
                    identity = (identity ?: Identity()).copy(
                        address1 = lines.firstOrNull().orEmpty(),
                        address2 = lines.drop(1).joinToString(", "),
                        city = value(c, "city"),
                        state = value(c, "territory"),
                        postalCode = value(c, "postalCode"),
                        country = value(c, "country"),
                        phone = value(c, "tel"),
                    )
                }
                CUSTOM_FIELDS -> {
                    val section = c.optString("label").trim()
                    for (f in objects(c.optJSONArray("fields"))) {
                        val v = f.optString("value")
                        if (v.isEmpty()) continue
                        fields += CustomField(f.optString("label").trim().ifEmpty { section.ifEmpty { "Field" } }, v, hidden = f.optString("fieldType") == "concealed-string")
                    }
                }
                else -> fields += otherFields(c)
            }
        }

        val results = mutableListOf<Item>()
        val base = Item(type = ItemType.NOTE, name = title, folder = folder, favorite = o.optBoolean("favorite"), created = created, updated = updated)
        // One item's password, 2FA code and passkeys arrive together here; the vault keeps each as its own entry (Item.separated).
        if (basics.isNotEmpty() || passkeys.isNotEmpty() || codes.isNotEmpty()) {
            val (username, password) = basics.firstOrNull() ?: ("" to "")
            val (totp, account) = codes.firstOrNull() ?: ("" to "")
            val loginUris = uris.ifEmpty { passkeys.map { "https://" + it.rpId }.distinct() }
            val user = username.ifBlank { passkeys.firstOrNull()?.userName.orEmpty() }.ifBlank { account }
            results += base.copy(
                type = ItemType.LOGIN,
                name = title.ifBlank { Importer.nameFor(loginUris, user, totp) },
                login = Login(username = user, password = password, uris = loginUris, totp = totp, passkeys = passkeys),
            )
            for ((u, p) in basics.drop(1)) {
                results += base.copy(id = Item.newId(), type = ItemType.LOGIN, name = title.ifBlank { Importer.nameFor(uris, u) }, login = Login(username = u, password = p, uris = uris))
            }
            for ((code, a) in codes.drop(1)) {
                results += base.copy(id = Item.newId(), type = ItemType.LOGIN, name = title.ifBlank { Importer.nameFor(uris, a, code) }, login = Login(username = a.ifBlank { username }, uris = uris, totp = code))
            }
        }
        card?.let { c ->
            val digits = c.number.filter(Char::isDigit)
            results += base.copy(id = Item.newId(), type = ItemType.CARD, name = title.ifBlank { listOf(c.brand, digits.takeLast(4)).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Card" } }, card = c)
        }
        identity?.let { i -> results += base.copy(id = Item.newId(), type = ItemType.IDENTITY, name = title.ifBlank { i.fullName.ifBlank { "Identity" } }, identity = i) }
        if (results.isEmpty() && (notes.isNotEmpty() || fields.isNotEmpty())) results += base.copy(name = title.ifBlank { "Untitled" })
        if (results.isEmpty()) return emptyList()
        // Notes and extra fields go with the item's main entry.
        results[0] = results[0].copy(notes = notes.joinToString("\n\n"), fields = fields)
        return results
    }

    private fun passkey(p: Passkey): JSONObject = JSONObject()
        .put("credentialId", Base64Url.normalize(p.credentialId))
        .put("rpId", p.rpId)
        .put("username", p.userName)
        .put("userDisplayName", p.userDisplayName)
        .put("userHandle", if (p.userHandle.isBlank()) "" else Base64Url.normalize(p.userHandle))
        .put("key", Base64Url.normalize(p.privateKey))

    private fun passkey(c: JSONObject, title: String, created: Long): Passkey? {
        val rpId = c.optString("rpId").trim().lowercase()
        if (rpId.isEmpty()) return null
        return try {
            val credentialId = Base64Url.normalize(c.optString("credentialId"))
            val key = Base64Url.decode(c.optString("key"))
            if (credentialId.isEmpty() || !isP256(key)) return null
            val handle = c.optString("userHandle")
            Passkey(
                credentialId = credentialId,
                rpId = rpId,
                rpName = title,
                userHandle = if (handle.isBlank()) "" else Base64Url.normalize(handle),
                userName = c.optString("username"),
                userDisplayName = c.optString("userDisplayName"),
                privateKey = Base64Url.encode(key),
                created = created,
                // CXF: imported passkeys start (and stay) at a zero signature counter.
                signCount = 0L,
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** PassManager signs ES256 only: the key must be an EC P-256 private key in PKCS#8. */
    private fun isP256(pkcs8: ByteArray): Boolean = try {
        val key = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8)) as? ECPrivateKey
        key != null && key.params.order == P256_ORDER
    } catch (e: GeneralSecurityException) {
        false
    }

    private fun totp(otp: OtpSecret, item: Item): JSONObject = JSONObject()
        .put("secret", Base32.encode(otp.secret))
        .put("period", otp.period)
        .put("digits", otp.digits)
        .put("username", otp.account.ifBlank { item.login.username })
        .put("algorithm", otp.algorithm.lowercase())
        .put("issuer", otp.issuer.ifBlank { item.name })

    private fun totp(c: JSONObject, title: String): String? {
        val secret = Base32.decode(c.optString("secret")) ?: return null
        val algorithm = c.optString("algorithm", "sha1").uppercase().replace("-", "").ifBlank { "SHA1" }
        if (algorithm !in setOf("SHA1", "SHA256", "SHA512")) return null
        val digits = c.optInt("digits", 6)
        val period = c.optInt("period", 30)
        if (digits !in 6..8 || period !in 1..3600) return null
        return Totp.uri(OtpSecret(secret, algorithm, digits, period, c.optString("issuer").trim().ifBlank { title }, c.optString("username").trim()))
    }

    private fun card(c: Card): JSONObject = JSONObject().apply {
        if (c.number.isNotBlank()) put("number", field("concealed-string", c.number.filter { !it.isWhitespace() }))
        text("fullName", c.holder)
        text("cardType", c.brand)
        if (c.code.isNotBlank()) put("verificationNumber", field("concealed-string", c.code))
        if (c.pin.isNotBlank()) put("pin", field("concealed-string", c.pin))
        val month = c.expMonth.toIntOrNull()
        val year = c.expYear.toIntOrNull()?.let { if (it < 100) 2000 + it else it }
        if (month != null && month in 1..12 && year != null) put("expiryDate", field("year-month", String.format(Locale.ROOT, "%04d-%02d", year, month)))
    }

    private fun scope(uris: List<String>): JSONObject? {
        val urls = uris.filter { Domains.appOf(it) == null && it.isNotBlank() }.map { if ("://" in it) it.trim() else "https://" + it.trim() }
        val apps = uris.mapNotNull { Domains.appOf(it) }
        if (urls.isEmpty() && apps.isEmpty()) return null
        return JSONObject()
            .put("urls", JSONArray(urls))
            .put("androidApps", JSONArray(apps.map { JSONObject().put("bundleId", it) }))
    }

    /** Credential types PassManager has no place for (API keys, SSH keys, Wi-Fi, documents): kept as fields. */
    private fun otherFields(c: JSONObject): List<CustomField> {
        val out = mutableListOf<CustomField>()
        for (key in c.keys()) {
            if (key == "type" || key == "id" || key == "extensions") continue
            when (val v = c.opt(key)) {
                is JSONObject -> v.optString("value").takeIf { it.isNotEmpty() }?.let {
                    out += CustomField(v.optString("label").trim().ifEmpty { label(key) }, it, hidden = v.optString("fieldType") == "concealed-string")
                }
                is String -> if (v.isNotBlank()) out += CustomField(label(key), v, hidden = key.lowercase() in SECRET_KEYS)
                is Number, is Boolean -> out += CustomField(label(key), v.toString())
            }
        }
        return out
    }

    /** "verificationNumber" -> "Verification number". */
    private fun label(key: String): String =
        key.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().replaceFirstChar { it.uppercase() }

    private fun JSONObject.text(name: String, v: String) {
        if (v.isNotBlank()) put(name, field("string", v.trim()))
    }

    private fun field(type: String, v: String): JSONObject = JSONObject().put("fieldType", type).put("value", v)

    /** The value of the EditableField [name] (or a plain string, as some exporters write). */
    private fun value(c: JSONObject, name: String): String = when (val v = c.opt(name)) {
        is JSONObject -> v.optString("value")
        is String -> v
        is Number -> v.toString()
        else -> ""
    }.trim()

    private fun yearMonth(v: String): Pair<String, String> {
        val m = Regex("^(\\d{4})-(\\d{1,2})").find(v.trim()) ?: return "" to ""
        val month = m.groupValues[2].toInt()
        return (if (month in 1..12) month.toString() else "") to m.groupValues[1]
    }

    private fun objects(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optString(it).trim().takeIf { s -> s.isNotEmpty() } }

    private fun b64(bytes: ByteArray): String = Base64Url.encode(bytes)

    private fun sha256(text: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())

    private val P256_ORDER = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    /** Plain-string members of unknown credential types that hold secrets (SSH keys' privateKey…). */
    private val SECRET_KEYS = setOf("privatekey", "key", "secret", "password", "passphrase", "pin", "number", "verificationnumber")
    private val COUNTRY = Regex("^[A-Za-z]{2}$")
    private val SUBDIVISION = Regex("^[A-Za-z]{2}-[A-Za-z0-9]{1,3}$")
}
