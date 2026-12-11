package `in`.bipul.passman.formats

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.CustomField
import `in`.bipul.passman.vault.Identity
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.NewerVaultException
import `in`.bipul.passman.vault.NotVaultException
import `in`.bipul.passman.vault.OldPassword
import `in`.bipul.passman.vault.Passkey
import `in`.bipul.passman.vault.VaultFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.nio.ByteBuffer
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.UUID

/** Where an import came from, as detected from the file's contents (its name doesn't matter). */
enum class ImportSource {
    PASSMANAGER, BITWARDEN, CHROME, FIREFOX, APPLE, ONEPASSWORD, LASTPASS, KEEPASS, KEEPASSXC, DASHLANE, PROTON, OTHER_CSV, AUTHENTICATOR,

    /** Android's on-device credential transfer from another password manager (FIDO CXF). */
    CREDENTIAL_EXCHANGE,
}

sealed interface ImportResult {
    data class Items(val source: ImportSource, val items: List<Item>) : ImportResult

    /** A PassManager backup or export: it opens with the master password of the vault it came from. */
    data class Encrypted(val file: VaultFile) : ImportResult

    /** A PassManager file from a newer version of the app. */
    data object Newer : ImportResult

    /** An encrypted Bitwarden export: it has to be exported again as unencrypted JSON or CSV. */
    data object EncryptedBitwarden : ImportResult

    /** A password-protected authenticator backup (Aegis, 2FAS…): it has to be exported again unencrypted. */
    data object EncryptedAuthenticator : ImportResult

    data object Unknown : ImportResult
}

/** Reads other password managers' exports, authenticator apps' exports, and PassManager's own. */
object Importer {

    /**
     * The items in an export file. [exported] is when the file was made (its date), used for items
     * the source doesn't date itself; 0 when unknown, so an incremental import can't take an old file
     * for a newer one.
     */
    fun read(bytes: ByteArray, exported: Long = 0L): ImportResult {
        val now = exported
        val text = TextDecoding.decode(bytes).trim()
        if (text.startsWith("{")) return readJson(bytes, text, now)
        if (text.startsWith("[")) return authenticator(text, now)
        val rows = Csv.parse(text)
        if (rows.size < 2) return authenticator(text, now)
        val header = rows[0].map { it.trim().lowercase() }
        val data = rows.drop(1)
        fun has(vararg names: String) = names.all { it in header }
        val (source, items) = when {
            has("login_uri", "login_username", "login_password") -> ImportSource.BITWARDEN to data.mapNotNull { bitwardenRow(header, it, now) }
            has("url", "username", "password", "extra", "name", "grouping") -> ImportSource.LASTPASS to data.mapNotNull { lastPassRow(header, it, now) }
            has("url", "username", "password", "httprealm") -> ImportSource.FIREFOX to data.mapNotNull { row ->
                // Firefox keeps its own account's sign-in among the passwords.
                if (row.getOrNull(header.indexOf("url")).orEmpty().startsWith("chrome://")) null else genericRow(header, row, now)
            }
            has("account", "login name", "password", "web site") -> ImportSource.KEEPASS to data.mapNotNull { genericRow(header, it, now) }
            has("group", "title", "username", "password", "url", "notes") -> ImportSource.KEEPASSXC to data.mapNotNull { genericRow(header, it, now) }
            has("title", "url", "username", "password", "otpauth", "archived") -> ImportSource.ONEPASSWORD to data.mapNotNull { genericRow(header, it, now) }
            has("title", "url", "username", "password", "notes", "otpauth") -> ImportSource.APPLE to data.mapNotNull { genericRow(header, it, now) }
            has("username", "username2", "title", "password") -> ImportSource.DASHLANE to data.mapNotNull { genericRow(header, it, now) }
            has("type", "name", "url", "email", "username", "password", "vault") -> ImportSource.PROTON to data.mapNotNull { protonRow(header, it, now) }
            has("name", "url", "username", "password") && header.size <= 6 -> ImportSource.CHROME to data.mapNotNull { genericRow(header, it, now) }
            column(header, PASSWORD) >= 0 || column(header, URL) >= 0 || column(header, TOTP) >= 0 -> ImportSource.OTHER_CSV to data.mapNotNull { genericRow(header, it, now) }
            else -> return authenticator(text, now)
        }
        return ImportResult.Items(source, items)
    }

    /** An authenticator app's export (or any list of otpauth:// links): one login per 2FA code. */
    private fun authenticator(text: String, now: Long): ImportResult = when (val result = TotpImport.readFile(text)) {
        is TotpImport.FileResult.Codes -> ImportResult.Items(ImportSource.AUTHENTICATOR, result.secrets.map { TotpImport.itemFor(it, now = now) })
        TotpImport.FileResult.Encrypted -> ImportResult.EncryptedAuthenticator
        TotpImport.FileResult.None -> ImportResult.Unknown
    }

    private fun readJson(bytes: ByteArray, text: String, now: Long): ImportResult {
        try {
            return ImportResult.Encrypted(VaultFile.parse(bytes))
        } catch (e: NewerVaultException) {
            return ImportResult.Newer
        } catch (e: NotVaultException) {
            // Something else: Bitwarden?
        }
        val o = try {
            JSONObject(text)
        } catch (e: JSONException) {
            return ImportResult.Unknown
        }
        if (o.optBoolean("encrypted")) return ImportResult.EncryptedBitwarden
        val items = o.optJSONArray("items") ?: return authenticator(text, now)
        return ImportResult.Items(ImportSource.BITWARDEN, Bitwarden.read(o, items, now))
    }

    // Column names, as the various managers spell them.
    private val NAME = listOf("name", "title", "account", "item name", "entry", "item")
    private val URL = listOf("url", "login_uri", "website", "web site", "login url", "uri", "urls", "hostname", "origin", "site")
    private val USERNAME = listOf("username", "login_username", "user name", "login name", "login", "user", "userid", "user id", "email", "e-mail", "email address")
    private val PASSWORD = listOf("password", "login_password", "pass", "passwd")
    private val NOTES = listOf("notes", "note", "comments", "comment", "extra", "description")
    private val TOTP = listOf("totp", "login_totp", "otpauth", "otpurl", "otp url", "otpsecret", "otp secret", "otp", "2fa", "one-time password", "authenticator")
    private val FOLDER = listOf("folder", "group", "grouping", "category", "vault", "collection")
    private val FAVORITE = listOf("favorite", "fav", "favourite", "starred")
    private val MODIFIED = listOf("timepasswordchanged", "last modified", "lastmodified", "modified", "modifytime", "modified_at", "last_modified", "revisiondate", "updated", "updated_at")
    private val CREATED = listOf("timecreated", "created", "createtime", "creationdate", "created_at", "creation date")

    private fun column(header: List<String>, names: List<String>): Int {
        for (n in names) {
            val i = header.indexOf(n)
            if (i >= 0) return i
        }
        return -1
    }

    private fun List<String>.at(i: Int): String = if (i < 0) "" else getOrNull(i)?.trim().orEmpty()

    /** A login (or, without a password, website or username, a secure note) from any password CSV. */
    private fun genericRow(header: List<String>, row: List<String>, now: Long): Item? {
        val urlColumn = column(header, URL)
        val userColumn = column(header, USERNAME)
        val emailColumn = header.indexOf("email").takeIf { it >= 0 && it != userColumn }
        var username = row.at(userColumn)
        val email = emailColumn?.let { row.at(it) }.orEmpty()
        val fields = mutableListOf<CustomField>()
        if (username.isEmpty()) username = email else if (email.isNotEmpty() && email != username) fields += CustomField("Email", email)
        val password = row.at(column(header, PASSWORD))
        val uris = splitUris(row.at(urlColumn))
        val notes = row.at(column(header, NOTES))
        val totp = row.at(column(header, TOTP))
        var name = row.at(column(header, NAME))
        if (name.isEmpty() && uris.isEmpty() && username.isEmpty() && password.isEmpty() && notes.isEmpty() && totp.isEmpty()) return null
        if (name.isEmpty()) name = nameFor(uris, username, totp)
        val folder = cleanFolder(row.at(column(header, FOLDER)))
        val favorite = row.at(column(header, FAVORITE)).lowercase() in setOf("1", "true", "yes", "y")
        val note = password.isEmpty() && uris.isEmpty() && username.isEmpty() && totp.isEmpty()
        // When the source says when the row last changed (Firefox, KeePassXC, Proton…), that beats the file's date.
        val changed = dateOf(row.at(column(header, MODIFIED))) ?: now
        val made = dateOf(row.at(column(header, CREATED))) ?: changed
        return Item(
            type = if (note) ItemType.NOTE else ItemType.LOGIN,
            name = name,
            folder = folder,
            notes = notes,
            favorite = favorite,
            fields = fields,
            login = Login(username = username, password = password, uris = uris, totp = totp),
            created = made,
            updated = changed,
        )
    }

    /** A date as CSV exports write it: Unix seconds or milliseconds, or ISO 8601 (with or without a zone, then UTC). */
    private fun dateOf(value: String): Long? {
        val v = value.trim()
        if (v.isEmpty()) return null
        v.toLongOrNull()?.let { n -> return if (n <= 0) null else if (n >= 100_000_000_000L) n else n * 1000 }
        return try {
            Instant.parse(v).toEpochMilli()
        } catch (e: DateTimeParseException) {
            try {
                OffsetDateTime.parse(v).toInstant().toEpochMilli()
            } catch (e: DateTimeParseException) {
                try {
                    LocalDateTime.parse(v.replace(' ', 'T')).toInstant(ZoneOffset.UTC).toEpochMilli()
                } catch (e: DateTimeParseException) {
                    null
                }
            }
        }
    }

    private fun bitwardenRow(header: List<String>, row: List<String>, now: Long): Item? {
        val type = row.at(header.indexOf("type")).lowercase()
        val base = genericRow(header, row, now) ?: return null
        val fields = row.at(header.indexOf("fields")).lines().mapNotNull { line ->
            val name = line.substringBefore(':', "").trim()
            if (name.isEmpty()) null else CustomField(name, line.substringAfter(':').trim())
        }
        return base.copy(type = if (type == "note") ItemType.NOTE else ItemType.LOGIN, fields = base.fields + fields)
    }

    private fun protonRow(header: List<String>, row: List<String>, now: Long): Item? {
        val base = genericRow(header, row, now) ?: return null
        return if (row.at(header.indexOf("type")).equals("note", ignoreCase = true)) base.copy(type = ItemType.NOTE) else base
    }

    /** LastPass keeps secure notes as logins for http://sn, with a card's or address's fields in their text. */
    private fun lastPassRow(header: List<String>, row: List<String>, now: Long): Item? {
        val base = genericRow(header, row, now) ?: return null
        if (row.at(header.indexOf("url")) != "http://sn") return base
        val text = row.at(header.indexOf("extra"))
        val values = text.lines().mapNotNull { line ->
            val key = line.substringBefore(':', "")
            if (key.isEmpty()) null else key.trim() to line.substringAfter(':').trim()
        }.toMap()
        val common = base.copy(login = Login(), notes = values["Notes"] ?: text)
        return when (values["NoteType"]) {
            "Credit Card" -> {
                val (month, year) = lastPassExpiry(values["Expiration Date"].orEmpty())
                common.copy(
                    type = ItemType.CARD,
                    notes = values["Notes"].orEmpty(),
                    card = Card(
                        holder = values["Name on Card"].orEmpty(),
                        brand = values["Type"].orEmpty(),
                        number = values["Number"].orEmpty(),
                        code = values["Security Code"].orEmpty(),
                        expMonth = month,
                        expYear = year,
                    ),
                )
            }
            "Address" -> common.copy(
                type = ItemType.IDENTITY,
                notes = values["Notes"].orEmpty(),
                identity = Identity(
                    title = values["Title"].orEmpty(),
                    firstName = values["First Name"].orEmpty(),
                    middleName = values["Middle Name"].orEmpty(),
                    lastName = values["Last Name"].orEmpty(),
                    username = values["Username"].orEmpty(),
                    company = values["Company"].orEmpty(),
                    address1 = values["Address 1"].orEmpty(),
                    address2 = listOf(values["Address 2"], values["Address 3"]).filterNot { it.isNullOrBlank() }.joinToString(", "),
                    city = values["City / Town"].orEmpty(),
                    state = values["State"].orEmpty(),
                    postalCode = values["Zip / Postal Code"].orEmpty(),
                    country = values["Country"].orEmpty(),
                    email = values["Email Address"].orEmpty(),
                    phone = values["Phone"]?.takeIf { it.isNotBlank() } ?: values["Mobile Phone"].orEmpty(),
                ),
            )
            else -> common.copy(type = ItemType.NOTE, notes = text)
        }
    }

    /** "January,2027" → ("1", "2027"). */
    private fun lastPassExpiry(value: String): Pair<String, String> {
        val month = value.substringBefore(',').trim()
        val year = value.substringAfter(',', "").trim()
        val number = MONTHS.indexOfFirst { month.startsWith(it, ignoreCase = true) && month.isNotEmpty() } + 1
        return (if (number > 0) number.toString() else month.filter(Char::isDigit)) to year
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

    /** One or more websites in one cell (Bitwarden separates them with commas, others with new lines). */
    fun splitUris(value: String): List<String> =
        value.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() && it != "http://sn" }.distinct()

    /** A name for an unnamed login: its website or app, else the service its 2FA code is for, else its username. */
    fun nameFor(uris: List<String>, username: String, totp: String = ""): String {
        val host = uris.firstNotNullOfOrNull { Domains.hostOf(it) }?.removePrefix("www.")
        val app = uris.firstNotNullOfOrNull { Domains.appOf(it) }
        return host ?: app ?: TotpImport.issuerOf(totp).ifEmpty { null } ?: username.ifEmpty { "Untitled" }
    }

    /** KeePassXC exports groups as paths from its root ("Root/Email"). */
    private fun cleanFolder(value: String): String {
        val path = value.trim().trim('/')
        return if (path.equals("Root", true)) "" else if (path.startsWith("Root/", true)) path.substring(5) else path
    }

    /** Bitwarden's unencrypted JSON export: logins, secure notes, cards, identities and SSH keys, with folders and custom fields. */
    private object Bitwarden {
        fun read(root: JSONObject, items: JSONArray, now: Long): List<Item> {
            val folders = root.optJSONArray("folders")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optString("id") to it.optString("name") }
            }.orEmpty()
            return (0 until items.length()).mapNotNull { items.optJSONObject(it) }.mapNotNull { item(it, folders, now) }
        }

        private fun item(o: JSONObject, folders: Map<String, String>, now: Long): Item? {
            if (!o.isNull("deletedDate") && o.optString("deletedDate").isNotEmpty()) return null
            val created = time(o.optString("creationDate")) ?: now
            val updated = time(o.optString("revisionDate")) ?: created
            val fields = o.optJSONArray("fields")?.let { a ->
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map {
                    CustomField(it.optString("name"), if (it.isNull("value")) "" else it.optString("value"), hidden = it.optInt("type") == 1)
                }
            }.orEmpty()
            val base = Item(
                id = Item.newId(),
                type = ItemType.NOTE,
                name = o.optString("name").ifBlank { "Untitled" },
                folder = folders[o.optString("folderId")].orEmpty(),
                notes = text(o, "notes"),
                favorite = o.optBoolean("favorite"),
                fields = fields,
                created = created,
                updated = updated,
            )
            return when (o.optInt("type")) {
                1 -> {
                    val l = o.optJSONObject("login") ?: JSONObject()
                    val uris = l.optJSONArray("uris")?.let { a ->
                        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { u -> text(u, "uri") } }.filter { it.isNotBlank() }
                    }.orEmpty()
                    val history = o.optJSONArray("passwordHistory")?.let { a ->
                        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { OldPassword(text(it, "password"), time(it.optString("lastUsedDate")) ?: updated) }
                    }.orEmpty()
                    val passkeys = l.optJSONArray("fido2Credentials")?.let { a ->
                        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let { p -> passkey(p, created) } }
                    }.orEmpty()
                    base.copy(
                        type = ItemType.LOGIN,
                        login = Login(text(l, "username"), text(l, "password"), uris, text(l, "totp"), history.take(Login.HISTORY_SIZE), passkeys),
                    )
                }
                2 -> base
                3 -> {
                    val c = o.optJSONObject("card") ?: JSONObject()
                    base.copy(
                        type = ItemType.CARD,
                        card = Card(
                            holder = text(c, "cardholderName"),
                            number = text(c, "number"),
                            brand = text(c, "brand"),
                            expMonth = text(c, "expMonth"),
                            expYear = text(c, "expYear"),
                            code = text(c, "code"),
                        ),
                    )
                }
                4 -> {
                    val i = o.optJSONObject("identity") ?: JSONObject()
                    base.copy(
                        type = ItemType.IDENTITY,
                        identity = Identity(
                            title = text(i, "title"),
                            firstName = text(i, "firstName"),
                            middleName = text(i, "middleName"),
                            lastName = text(i, "lastName"),
                            company = text(i, "company"),
                            email = text(i, "email"),
                            phone = text(i, "phone"),
                            address1 = text(i, "address1"),
                            address2 = listOf(text(i, "address2"), text(i, "address3")).filter { it.isNotBlank() }.joinToString(", "),
                            city = text(i, "city"),
                            state = text(i, "state"),
                            postalCode = text(i, "postalCode"),
                            country = text(i, "country"),
                            username = text(i, "username"),
                            passport = text(i, "passportNumber"),
                            license = text(i, "licenseNumber"),
                            nationalId = text(i, "ssn"),
                        ),
                    )
                }
                5 -> {
                    val k = o.optJSONObject("sshKey") ?: JSONObject()
                    base.copy(
                        fields = base.fields + listOf(
                            CustomField("Private key", text(k, "privateKey"), hidden = true),
                            CustomField("Public key", text(k, "publicKey")),
                            CustomField("Fingerprint", text(k, "keyFingerprint")),
                        ).filter { it.value.isNotBlank() },
                    )
                }
                else -> null
            }
        }

        private fun passkey(o: JSONObject, fallbackCreated: Long): Passkey? {
            val rpId = text(o, "rpId")
            val rawCredId = text(o, "credentialId")
            val rawKey = text(o, "keyValue")
            if (rpId.isBlank() || rawCredId.isBlank() || rawKey.isBlank()) return null
            val curve = text(o, "keyCurve")
            if (curve.isNotBlank() && !curve.equals("P-256", ignoreCase = true)) return null
            val credId = normalizeCredentialId(rawCredId) ?: return null
            val privateKey = normalizeBase64Url(rawKey) ?: return null
            val userHandle = normalizeBase64Url(text(o, "userHandle")).orEmpty()
            val counter = text(o, "counter").toLongOrNull() ?: o.optLong("counter", 0L)
            return Passkey(
                credentialId = credId,
                rpId = rpId,
                rpName = text(o, "rpName"),
                userHandle = userHandle,
                userName = text(o, "userName"),
                userDisplayName = text(o, "userDisplayName"),
                privateKey = privateKey,
                created = time(text(o, "creationDate")) ?: fallbackCreated,
                signCount = counter.coerceAtLeast(0L),
            )
        }

        private fun normalizeCredentialId(raw: String): String? {
            val trimmed = raw.trim()
            return try {
                val uuid = UUID.fromString(trimmed)
                val bytes = ByteBuffer.allocate(16).putLong(uuid.mostSignificantBits).putLong(uuid.leastSignificantBits).array()
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            } catch (_: IllegalArgumentException) {
                normalizeBase64Url(trimmed)
            }
        }

        private fun normalizeBase64Url(raw: String): String? {
            val clean = raw.trim().filterNot(Char::isWhitespace)
            if (clean.isEmpty()) return ""
            return try {
                val std = clean.replace('-', '+').replace('_', '/')
                val padded = std + "=".repeat((4 - std.length % 4) % 4)
                val bytes = Base64.getDecoder().decode(padded)
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun text(o: JSONObject, name: String): String = if (o.isNull(name)) "" else o.optString(name)

        private fun time(value: String): Long? = if (value.isBlank() || value == "null") null else try {
            Instant.parse(value).toEpochMilli()
        } catch (e: DateTimeParseException) {
            null
        }
    }
}
