package `in`.bipul.passman.vault

import java.util.UUID

enum class ItemType(val key: String) {
    LOGIN("login"),
    NOTE("note"),
    CARD("card"),
    IDENTITY("identity"),
    ;

    companion object {
        fun of(key: String?): ItemType? = entries.firstOrNull { it.key == key }
    }
}

/** An extra name/value pair on an item (from an import, or added by hand); hidden ones show as dots. */
data class CustomField(val name: String, val value: String, val hidden: Boolean = false)

/** A password a login had before, kept so a change that didn't take on the website can be undone. */
data class OldPassword(val password: String, val replaced: Long)

/** A WebAuthn / FIDO2 passkey stored in the encrypted vault (EC P-256 / ES256). */
data class Passkey(
    /** Credential ID, base64url (no padding). */
    val credentialId: String,
    /** Relying party ID, e.g. "github.com". */
    val rpId: String,
    /** Relying party display name, e.g. "GitHub". */
    val rpName: String = "",
    /** WebAuthn user.id, base64url (no padding). */
    val userHandle: String,
    /** Account identifier shown in the passkey picker (email or username). */
    val userName: String = "",
    /** Human-readable display name for the account. */
    val userDisplayName: String = "",
    /** PKCS#8-encoded EC P-256 private key, base64url (no padding). */
    val privateKey: String,
    val created: Long = 0,
    val lastUsed: Long = 0,
    val signCount: Long = 0,
)

data class Login(
    val username: String = "",
    val password: String = "",
    /** Websites (https://github.com, github.com…) and apps (androidapp://com.github.android). */
    val uris: List<String> = emptyList(),
    /** The 2FA secret: an otpauth:// URI, or a bare Base32 key. */
    val totp: String = "",
    val history: List<OldPassword> = emptyList(),
    val passkeys: List<Passkey> = emptyList(),
) {
    companion object {
        const val APP_SCHEME = "androidapp://"
        const val HISTORY_SIZE = 5
    }
}

data class Card(
    val holder: String = "",
    val number: String = "",
    val brand: String = "",
    /** "1"–"12", or empty. */
    val expMonth: String = "",
    /** Four digits, or empty. */
    val expYear: String = "",
    val code: String = "",
    val pin: String = "",
)

data class Identity(
    val title: String = "",
    val firstName: String = "",
    val middleName: String = "",
    val lastName: String = "",
    val company: String = "",
    val email: String = "",
    val phone: String = "",
    val address1: String = "",
    val address2: String = "",
    val city: String = "",
    val state: String = "",
    val postalCode: String = "",
    val country: String = "",
    val username: String = "",
    val passport: String = "",
    val license: String = "",
    val nationalId: String = "",
) {
    val fullName: String get() = listOf(title, firstName, middleName, lastName).filter { it.isNotBlank() }.joinToString(" ")
}

/**
 * One thing kept in the vault. Every item has the parts of all types, but only the part for its
 * [type] is used and stored ([login], [card] or [identity]); a secure note is just [notes].
 *
 * A login holds one kind of credential ([kind]): a password, a 2FA code, or a passkey. They're never
 * combined in one entry, even for the same account ([separated]).
 */
data class Item(
    val id: String = newId(),
    val type: ItemType,
    val name: String,
    val folder: String = "",
    val notes: String = "",
    val favorite: Boolean = false,
    val fields: List<CustomField> = emptyList(),
    val login: Login = Login(),
    val card: Card = Card(),
    val identity: Identity = Identity(),
    val created: Long = 0,
    val updated: Long = 0,
    /** When it went to the Trash; 0 while it's in the vault. */
    val deleted: Long = 0,
) {
    val inTrash: Boolean get() = deleted != 0L

    /** The same item with only its own type's part, as it's stored. */
    fun normalized(): Item = when (type) {
        ItemType.LOGIN -> copy(card = Card(), identity = Identity())
        ItemType.NOTE -> copy(login = Login(), card = Card(), identity = Identity())
        ItemType.CARD -> copy(login = Login(), identity = Identity())
        ItemType.IDENTITY -> copy(login = Login(), card = Card())
    }

    /** True when the user would see no difference (ignores timestamps). */
    fun sameContent(other: Item): Boolean =
        normalized().copy(id = "", created = 0, updated = 0, deleted = 0) == other.normalized().copy(id = "", created = 0, updated = 0, deleted = 0)

    /** The credential a login holds (for other types: [LoginKind.PASSWORD], unused). */
    val kind: LoginKind
        get() = when {
            type != ItemType.LOGIN -> LoginKind.PASSWORD
            login.passkeys.isNotEmpty() -> LoginKind.PASSKEY
            login.totp.isNotBlank() && login.password.isEmpty() -> LoginKind.TOTP
            else -> LoginKind.PASSWORD
        }

    /**
     * This item as separate entries, one credential each: a login holding a password, a 2FA code
     * and passkeys becomes a password login, a 2FA code, and one entry per passkey, all with the
     * same websites and account. The first keeps this item's ID, notes, custom fields and star.
     * Anything else (and a login with one credential) comes back as it is.
     */
    fun separated(): List<Item> {
        if (type != ItemType.LOGIN) return listOf(this)
        val l = login
        val hasPassword = l.password.isNotEmpty() || l.history.isNotEmpty()
        val hasTotp = l.totp.isNotBlank()
        if ((if (hasPassword) 1 else 0) + (if (hasTotp) 1 else 0) + l.passkeys.size <= 1) return listOf(this)
        val parts = mutableListOf<Item>()
        fun part(name: String, login: Login) = Item(
            type = ItemType.LOGIN,
            name = name,
            folder = folder,
            login = login,
            created = created,
            updated = updated,
            deleted = deleted,
        )
        if (hasPassword) parts += part(name, l.copy(totp = "", passkeys = emptyList()))
        if (hasTotp) parts += part(name, Login(username = l.username, uris = l.uris, totp = l.totp))
        for (p in l.passkeys) {
            parts += part(
                p.rpName.ifBlank { name },
                Login(username = p.userName.ifBlank { l.username }, uris = l.uris.ifEmpty { listOf("https://" + p.rpId) }, passkeys = listOf(p)),
            )
        }
        parts[0] = parts[0].copy(id = id, notes = notes, fields = fields, favorite = favorite)
        return parts
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}

/** What a login holds: PassManager keeps passwords, 2FA codes and passkeys in separate entries. */
enum class LoginKind { PASSWORD, TOTP, PASSKEY }
