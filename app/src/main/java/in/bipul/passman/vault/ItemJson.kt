package `in`.bipul.passman.vault

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The vault's decrypted contents: every item, the sites and apps the user never wants to save logins for,
 * and the order the user put the 2FA codes in (item ids; codes not listed follow, A–Z).
 *
 * [generation] counts the vault's saves (syncing carries the highest on), so a backup file older than
 * the one a phone last synced shows up; [writer] and [written] say which phone saved it last, and when.
 * [keyCheck] names the master password setup it was saved under ([VaultFile.keyCheck]);
 * [passwordVersion] counts master password changes and resets (a phone taking another's carries its
 * count on), so a reset password is only followed when it's newer than this phone's.
 */
data class VaultContents(
    val items: List<Item> = emptyList(),
    val neverSave: Set<String> = emptySet(),
    val totpOrder: List<String> = emptyList(),
    val generation: Long = 0,
    val writer: String = "",
    val written: Long = 0,
    val keyCheck: String = "",
    val passwordVersion: Long = 0,
)

/** How the vault's contents are written as JSON before they're encrypted. Empty values are left out. */
object ItemJson {
    private const val FORMAT = 1

    fun write(contents: VaultContents): String = JSONObject()
        .put("format", FORMAT)
        .put("items", JSONArray().apply { contents.items.forEach { put(write(it)) } })
        .put("neverSave", JSONArray().apply { contents.neverSave.sorted().forEach { put(it) } })
        .apply { if (contents.totpOrder.isNotEmpty()) put("totpOrder", JSONArray(contents.totpOrder)) }
        .apply { if (contents.generation > 0) put("generation", contents.generation) }
        .apply { if (contents.writer.isNotEmpty()) put("writer", contents.writer) }
        .apply { if (contents.written > 0) put("written", contents.written) }
        .apply { if (contents.keyCheck.isNotEmpty()) put("keyCheck", contents.keyCheck) }
        .apply { if (contents.passwordVersion > 0) put("passwordVersion", contents.passwordVersion) }
        .toString()

    /** @throws JSONException if [text] isn't the vault's JSON. */
    fun read(text: String): VaultContents {
        val o = JSONObject(text)
        val items = o.optJSONArray("items") ?: JSONArray()
        val never = o.optJSONArray("neverSave") ?: JSONArray()
        val order = o.optJSONArray("totpOrder") ?: JSONArray()
        return VaultContents(
            items = (0 until items.length()).mapNotNull { items.optJSONObject(it)?.let(::readItem) },
            neverSave = (0 until never.length()).mapNotNull { never.optString(it).takeIf(String::isNotBlank) }.toSet(),
            totpOrder = (0 until order.length()).mapNotNull { order.optString(it).takeIf(String::isNotBlank) },
            generation = o.optLong("generation", 0).coerceAtLeast(0),
            writer = o.optString("writer").take(80),
            written = o.optLong("written", 0).coerceAtLeast(0),
            keyCheck = o.optString("keyCheck").take(64),
            passwordVersion = o.optLong("passwordVersion", 0).coerceAtLeast(0),
        )
    }

    fun write(item: Item): JSONObject {
        val o = JSONObject()
            .put("id", item.id)
            .put("type", item.type.key)
            .put("name", item.name)
            .putText("folder", item.folder)
            .putText("notes", item.notes)
            .put("created", item.created)
            .put("updated", item.updated)
        if (item.favorite) o.put("favorite", true)
        if (item.deleted != 0L) o.put("deleted", item.deleted)
        if (item.fields.isNotEmpty()) {
            o.put("fields", JSONArray().apply {
                item.fields.forEach { f -> put(JSONObject().put("name", f.name).put("value", f.value).put("hidden", f.hidden)) }
            })
        }
        when (item.type) {
            ItemType.LOGIN -> o.put("login", write(item.login))
            ItemType.CARD -> o.put("card", write(item.card))
            ItemType.IDENTITY -> o.put("identity", write(item.identity))
            ItemType.NOTE -> Unit
        }
        return o
    }

    /** Null for an entry this version can't read (an unknown type), so one odd item can't lock the user out. */
    fun readItem(o: JSONObject): Item? {
        val type = ItemType.of(o.optString("type")) ?: return null
        val fields = o.optJSONArray("fields")
        return Item(
            id = o.optString("id").ifBlank { Item.newId() },
            type = type,
            name = o.optString("name"),
            folder = o.optString("folder"),
            notes = o.optString("notes"),
            favorite = o.optBoolean("favorite"),
            fields = if (fields == null) emptyList() else (0 until fields.length()).mapNotNull { i ->
                fields.optJSONObject(i)?.let { CustomField(it.optString("name"), it.optString("value"), it.optBoolean("hidden")) }
            },
            login = o.optJSONObject("login")?.let(::readLogin) ?: Login(),
            card = o.optJSONObject("card")?.let(::readCard) ?: Card(),
            identity = o.optJSONObject("identity")?.let(::readIdentity) ?: Identity(),
            created = o.optLong("created"),
            updated = o.optLong("updated"),
            deleted = o.optLong("deleted"),
        )
    }

    private fun write(l: Login): JSONObject {
        val o = JSONObject().putText("username", l.username).putText("password", l.password).putText("totp", l.totp)
        if (l.uris.isNotEmpty()) o.put("uris", JSONArray(l.uris))
        if (l.history.isNotEmpty()) {
            o.put("history", JSONArray().apply {
                l.history.forEach { put(JSONObject().put("password", it.password).put("replaced", it.replaced)) }
            })
        }
        if (l.passkeys.isNotEmpty()) {
            o.put("passkeys", JSONArray().apply {
                l.passkeys.forEach { p ->
                    put(
                        JSONObject()
                            .put("credentialId", p.credentialId)
                            .put("rpId", p.rpId)
                            .putText("rpName", p.rpName)
                            .put("userHandle", p.userHandle)
                            .putText("userName", p.userName)
                            .putText("userDisplayName", p.userDisplayName)
                            .put("privateKey", p.privateKey)
                            .put("created", p.created)
                            .apply {
                                if (p.lastUsed != 0L) put("lastUsed", p.lastUsed)
                                if (p.signCount != 0L) put("signCount", p.signCount)
                            },
                    )
                }
            })
        }
        return o
    }

    private fun readLogin(o: JSONObject): Login {
        val uris = o.optJSONArray("uris")
        val history = o.optJSONArray("history")
        val passkeys = o.optJSONArray("passkeys")
        return Login(
            username = o.optString("username"),
            password = o.optString("password"),
            uris = if (uris == null) emptyList() else (0 until uris.length()).map { uris.optString(it) }.filter { it.isNotBlank() },
            totp = o.optString("totp"),
            history = if (history == null) emptyList() else (0 until history.length()).mapNotNull { i ->
                history.optJSONObject(i)?.let { OldPassword(it.optString("password"), it.optLong("replaced")) }
            },
            passkeys = if (passkeys == null) emptyList() else (0 until passkeys.length()).mapNotNull { i ->
                passkeys.optJSONObject(i)?.let(::readPasskey)
            },
        )
    }

    private fun readPasskey(o: JSONObject): Passkey? {
        val credentialId = o.optString("credentialId")
        val rpId = o.optString("rpId")
        val privateKey = o.optString("privateKey")
        if (credentialId.isBlank() || rpId.isBlank() || privateKey.isBlank()) return null
        return Passkey(
            credentialId = credentialId,
            rpId = rpId,
            rpName = o.optString("rpName"),
            userHandle = o.optString("userHandle"),
            userName = o.optString("userName"),
            userDisplayName = o.optString("userDisplayName"),
            privateKey = privateKey,
            created = o.optLong("created"),
            lastUsed = o.optLong("lastUsed"),
            signCount = o.optLong("signCount"),
        )
    }

    private fun write(c: Card): JSONObject = JSONObject()
        .putText("holder", c.holder).putText("number", c.number).putText("brand", c.brand)
        .putText("expMonth", c.expMonth).putText("expYear", c.expYear).putText("code", c.code).putText("pin", c.pin)

    private fun readCard(o: JSONObject) = Card(
        holder = o.optString("holder"),
        number = o.optString("number"),
        brand = o.optString("brand"),
        expMonth = o.optString("expMonth"),
        expYear = o.optString("expYear"),
        code = o.optString("code"),
        pin = o.optString("pin"),
    )

    private fun write(i: Identity): JSONObject = JSONObject()
        .putText("title", i.title).putText("firstName", i.firstName).putText("middleName", i.middleName)
        .putText("lastName", i.lastName).putText("company", i.company).putText("email", i.email).putText("phone", i.phone)
        .putText("address1", i.address1).putText("address2", i.address2).putText("city", i.city).putText("state", i.state)
        .putText("postalCode", i.postalCode).putText("country", i.country).putText("username", i.username)
        .putText("passport", i.passport).putText("license", i.license).putText("nationalId", i.nationalId)

    private fun readIdentity(o: JSONObject) = Identity(
        title = o.optString("title"),
        firstName = o.optString("firstName"),
        middleName = o.optString("middleName"),
        lastName = o.optString("lastName"),
        company = o.optString("company"),
        email = o.optString("email"),
        phone = o.optString("phone"),
        address1 = o.optString("address1"),
        address2 = o.optString("address2"),
        city = o.optString("city"),
        state = o.optString("state"),
        postalCode = o.optString("postalCode"),
        country = o.optString("country"),
        username = o.optString("username"),
        passport = o.optString("passport"),
        license = o.optString("license"),
        nationalId = o.optString("nationalId"),
    )

    private fun JSONObject.putText(name: String, value: String): JSONObject = if (value.isEmpty()) this else put(name, value)
}
