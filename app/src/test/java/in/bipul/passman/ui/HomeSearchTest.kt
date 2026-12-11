package `in`.bipul.passman.ui

import `in`.bipul.passman.ui.vault.Filter
import `in`.bipul.passman.ui.vault.cardBrand
import `in`.bipul.passman.ui.vault.lastDigits
import `in`.bipul.passman.ui.vault.search
import `in`.bipul.passman.vault.Card
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeSearchTest {

    @Test
    fun `search filters by type, folder, favorites, and accent-insensitive multi-word queries`() {
        val items = listOf(
            Item(id = "1", type = ItemType.LOGIN, name = "Caf\u00e9 Portal", folder = "Work", favorite = true, login = Login("alice", "pw", listOf("https://cafe.example"))),
            Item(id = "2", type = ItemType.CARD, name = "Travel Visa", folder = "Finance", card = Card("Alice", "4111 1111 1111 9876")),
            Item(id = "3", type = ItemType.NOTE, name = "Recovery", folder = "Work", notes = "backup codes"),
        )
        assertEquals(listOf("1"), search(items, "cafe alice", Filter.ALL, "").map { it.id })
        assertEquals(listOf("2"), search(items, "9876", Filter.CARDS, "").map { it.id })
        assertEquals(listOf("1", "3"), search(items, "", Filter.ALL, "work").map { it.id })
        assertEquals(listOf("1"), search(items, "", Filter.FAVORITES, "").map { it.id })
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
