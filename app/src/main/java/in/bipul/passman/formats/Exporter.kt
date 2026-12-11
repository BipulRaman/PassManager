package `in`.bipul.passman.formats

import `in`.bipul.passman.autofill.Domains
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType

/** Plain (unencrypted) exports. The encrypted export is the vault file itself. */
object Exporter {
    /**
     * Logins as CSV in Google Password Manager's and Chrome's columns (name, url, username, password,
     * note), which nearly every password manager imports, plus each login's 2FA key (totp). Secure
     * notes, cards and identities aren't included: CSV can't carry them.
     */
    fun csv(items: List<Item>): String {
        val rows = mutableListOf(listOf("name", "url", "username", "password", "note", "totp"))
        items.filter { it.type == ItemType.LOGIN && !it.inTrash }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
            .forEach { item ->
                val url = item.login.uris.firstOrNull { Domains.hostOf(it) != null }?.let(::withScheme)
                    ?: item.login.uris.firstOrNull().orEmpty()
                rows += listOf(item.name, url, item.login.username, item.login.password, item.notes, item.login.totp)
            }
        return Csv.write(rows)
    }

    /** Importers want a full URL: github.com → https://github.com. */
    private fun withScheme(uri: String): String = if (uri.contains("://")) uri else "https://$uri"

    fun csvCount(items: List<Item>): Int = items.count { it.type == ItemType.LOGIN && !it.inTrash }
}
