package `in`.bipul.passman.ui

import `in`.bipul.passman.ui.vault.Filter
import `in`.bipul.passman.ui.vault.TotpEntry
import `in`.bipul.passman.ui.vault.cardBrand
import `in`.bipul.passman.ui.vault.lastDigits
import `in`.bipul.passman.ui.vault.misplacedKey
import `in`.bipul.passman.ui.vault.misplacedTotp
import `in`.bipul.passman.ui.vault.search
import `in`.bipul.passman.ui.vault.separateTotp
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
    fun `search filters by type, passkeys, totp, folder, favorites, and accent-insensitive multi-word queries`() {
        val pk = Passkey(credentialId = "c1", rpId = "passkeys.example", rpName = "Passkey Demo", userHandle = "u1", userName = "dev@example.com", privateKey = "k")
        val items = listOf(
            Item(id = "1", type = ItemType.LOGIN, name = "Caf\u00e9 Portal", folder = "Work", favorite = true, login = Login("alice", "pw", listOf("https://cafe.example"), totp = "JBSWY3DPEHPK3PXP")),
            Item(id = "2", type = ItemType.CARD, name = "Travel Visa", folder = "Finance", card = Card("Alice", "4111 1111 1111 9876")),
            Item(id = "3", type = ItemType.NOTE, name = "Recovery", folder = "Work", notes = "backup codes"),
            Item(id = "4", type = ItemType.LOGIN, name = "Demo", login = Login("", "", passkeys = listOf(pk))),
            Item(id = "5", type = ItemType.LOGIN, name = "Broken 2FA", login = Login("bob", "pw", totp = "not-a-valid-key!")),
        )
        assertEquals(listOf("1"), search(items, "cafe alice", Filter.ALL, "").map { it.id })
        assertEquals(listOf("2"), search(items, "9876", Filter.CARDS, "").map { it.id })
        assertEquals(listOf("1", "3"), search(items, "", Filter.ALL, "work").map { it.id })
        assertEquals(listOf("1"), search(items, "", Filter.FAVORITES, "").map { it.id })
        assertEquals(listOf("4"), search(items, "", Filter.PASSKEYS, "").map { it.id })
        assertEquals(listOf("4"), search(items, "passkeys.example", Filter.ALL, "").map { it.id })
        assertEquals(listOf("1"), search(items, "", Filter.TOTP, "").map { it.id })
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

    @Test
    fun `misplaced 2FA codes are found and moved to logins named after their service`() {
        val items = listOf(
            Item(id = "a", type = ItemType.LOGIN, name = "amazon.in", login = Login("me@example.com", "pw", listOf("https://amazon.in"), totp = "otpauth://totp/GitHub:me%40example.com?secret=JBSWY3DPEHPK3PXP&issuer=GitHub")),
            Item(id = "b", type = ItemType.LOGIN, name = "Google", login = Login("me@example.com", "pw", listOf("https://accounts.google.com"), totp = "otpauth://totp/Google:me?secret=GEZDGNBVGY3TQOJQ&issuer=Google")),
            Item(id = "c", type = ItemType.LOGIN, name = "Bank", login = Login("me", "pw", totp = "JBSWY3DPEHPK3PXQ")),
        )
        val entries = totpEntries(items)
        val misplaced = misplacedTotp(entries)
        assertEquals(listOf("a"), misplaced.map { it.item.id })
        assertEquals(emptyList<TotpEntry>(), misplacedTotp(entries, kept = setOf(misplacedKey(misplaced.single()))))

        val (original, own) = separateTotp(misplaced.single(), "Untitled")
        assertEquals("", original.login.totp)
        assertEquals("pw", original.login.password)
        assertEquals("GitHub", own.name)
        assertEquals("me@example.com", own.login.username)
        assertEquals(items[0].login.totp, own.login.totp)
    }
}
