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

data class Login(
    val username: String = "",
    val password: String = "",
    /** Websites (https://github.com, github.com…) and apps (androidapp://com.github.android). */
    val uris: List<String> = emptyList(),
    /** The 2FA secret: an otpauth:// URI, or a bare Base32 key. */
    val totp: String = "",
    val history: List<OldPassword> = emptyList(),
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

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}
