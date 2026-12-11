package `in`.bipul.passman.ui

import `in`.bipul.passman.ui.vault.Filter
import `in`.bipul.passman.ui.vault.cardBrand
import `in`.bipul.passman.ui.vault.inVaultTab
import `in`.bipul.passman.ui.vault.lastDigits
import `in`.bipul.passman.ui.vault.noteFolders
import `in`.bipul.passman.ui.vault.search
import `in`.bipul.passman.ui.vault.totpEntries
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.Passkey
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSearchTest {

    @Test
    fun `search shows one type at a time, never mixing passwords, passkeys, 2FA codes, notes, identities and cards`() {
        val pk = Passkey(credentialId = "c1", rpId = "passkeys.example", rpName = "Passkey Demo", userHandle = "u1", userName = "dev@example.com", privateKey = "k")
        val items = listOf(
            Item(id = "1", type = ItemType.LOGIN, name = "Caf\u00e9 Portal", folder = "Work", favorite = true, login = Login("alice", "pw", listOf("https://cafe.example"))),
            Item(id = "2", type = ItemType.CARD, name = "Travel Visa", folder = "Finance", card = Card("Alice", "4111 1111 1111 9876")),
            Item(id = "3", type = ItemType.NOTE, name = "Recovery", folder = "Work", notes = "backup codes"),
            Item(id = "4", type = ItemType.LOGIN, name = "Demo", login = Login("", "", passkeys = listOf(pk))),
            Item(id = "5", type = ItemType.LOGIN, name = "Broken 2FA", login = Login("bob", totp = "not-a-valid-key!")),
            Item(id = "6", type = ItemType.LOGIN, name = "Caf\u00e9 Portal", login = Login("alice", uris = listOf("https://cafe.example"), totp = "JBSWY3DPEHPK3PXP")),
            Item(id = "7", type = ItemType.IDENTITY, name = "Me", folder = "Work"),
        )
        // The same account's password and 2FA code never share a list.
        assertEquals(listOf("1"), search(items, "cafe alice", Filter.LOGINS, "").map { it.id })
        assertEquals(listOf("1"), search(items, "", Filter.LOGINS, "").map { it.id })
        assertEquals(listOf("4"), search(items, "", Filter.PASSKEYS, "").map { it.id })
        assertEquals(listOf("4"), search(items, "passkeys.example", Filter.PASSKEYS, "").map { it.id })
        assertEquals(listOf("7", "3"), search(items, "", Filter.NOTES, "work").map { it.id })
        assertEquals(listOf("3"), search(items, "backup", Filter.NOTES, "").map { it.id })
        assertEquals(listOf("2"), search(items, "9876", Filter.CARDS, "").map { it.id })
        assertEquals(emptyList<String>(), search(items, "9876", Filter.LOGINS, "").map { it.id })
        // The Vault tab holds passwords and passkeys; 2FA codes, cards and notes have their own tabs.
        assertEquals(listOf("1", "4"), items.filter(::inVaultTab).map { it.id })
        assertEquals(listOf(Filter.NOTES), Filter.entries.filter { f -> search(items, "", f, "").any { it.id == "7" } })
    }

    @Test
    fun `notes are grouped by folder ignoring case, A-Z, with notes without a folder last`() {
        val notes = listOf(
            Item(id = "1", type = ItemType.NOTE, name = "Wi-Fi", folder = "home"),
            Item(id = "2", type = ItemType.NOTE, name = "Loose"),
            Item(id = "3", type = ItemType.NOTE, name = "Alarm", folder = "Home "),
            Item(id = "4", type = ItemType.NOTE, name = "Codes", folder = "Banking"),
        )
        val folders = noteFolders(notes)
        assertEquals(listOf("banking", "home", ""), folders.map { it.key })
        assertEquals(listOf("1", "3"), folders[1].notes.map { it.id })
    }

    @Test
    fun `totpEntries lists valid active 2FA items sorted A-Z and supports search`() {
        val items = listOf(
            Item(id = "2", type = ItemType.LOGIN, name = "GitHub", login = Login("alice", "pw", totp = "otpauth://totp/GitHub:alice?secret=JBSWY3DPEHPK3PXP&issuer=GitHub")),
            Item(id = "1", type = ItemType.LOGIN, name = "AWS", folder = "Cloud", login = Login("ops", "pw", totp = "JBSWY3DPEHPK3PXP")),
            Item(id = "3", type = ItemType.LOGIN, name = "Trashed", deleted = 10L, login = Login("x", "pw", totp = "JBSWY3DPEHPK3PXP")),
            Item(id = "4", type = ItemType.LOGIN, name = "Invalid", login = Login("x", "pw", totp = "bad!")),
        )
        assertEquals(listOf("1", "2"), totpEntries(items).map { it.item.id })
        assertEquals(listOf("1"), totpEntries(items, "cloud").map { it.item.id })
        assertEquals(listOf("2"), totpEntries(items, "alice").map { it.item.id })
        // The user's order comes first; codes it doesn't list (added later) follow A–Z.
        val more = items + Item(id = "5", type = ItemType.LOGIN, name = "Bank", login = Login("x", totp = "JBSWY3DPEHPK3PXP"))
        assertEquals(listOf("2", "1", "5"), totpEntries(more, order = listOf("2", "1")).map { it.item.id })
        assertEquals(listOf("5"), totpEntries(more, "bank", order = listOf("2", "1")).map { it.item.id })
    }

    @Test
    fun `cardBrand and lastDigits recognize card networks`() {
        assertEquals("Visa", cardBrand("4111 1111 1111 1234"))
        assertEquals("Mastercard", cardBrand("5425 2334 3010 9903"))
        assertEquals("Mastercard", cardBrand("2221 0000 0000 0009"))
        assertEquals("American Express", cardBrand("3782 822463 10005"))
        assertEquals("RuPay", cardBrand("6070 9311 1111 1111"))
        assertEquals("•••• 1234", lastDigits("4111-1111-1111-1234"))
        assertEquals("", lastDigits("123"))
    }
}