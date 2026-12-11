package `in`.bipul.passman.health

import `in`.bipul.passman.generator.StrengthMeter
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthTest {

    private val meter = StrengthMeter(setOf("password", "123456", "qwerty"))

    @Test
    fun `detects weak, reused and unsecured logins while ignoring trash, notes and local http`() {
        val strong1 = "k9#mP2!vX7@qR4\$nL8&z"
        val strong2 = "t4%wB9^cF2*jH6!dN3#y"
        val reusedStrong = "x7!pM4@vK9#rQ2\$wB5^z"

        val items = listOf(
            Item(id = "ok", type = ItemType.LOGIN, name = "Good", login = Login("u", strong1, listOf("https://good.example"))),
            Item(id = "local", type = ItemType.LOGIN, name = "Router", login = Login("admin", strong2, listOf("http://192.168.1.1", "http://localhost:8080", "http://nas.local"))),
            Item(id = "weak", type = ItemType.LOGIN, name = "Weak", login = Login("u", "password", listOf("https://weak.example"))),
            Item(id = "reuse1", type = ItemType.LOGIN, name = "Alpha", login = Login("u", reusedStrong, listOf("https://a.example"))),
            Item(id = "reuse2", type = ItemType.LOGIN, name = "Beta", login = Login("u", reusedStrong, listOf("https://b.example"))),
            Item(id = "http", type = ItemType.LOGIN, name = "Plain", login = Login("u", "z8#qW3!mT6@nK2\$pL9^v", listOf("http://plain.example/login"))),
            Item(id = "trash", type = ItemType.LOGIN, name = "Trashed", login = Login("u", "password", listOf("http://plain.example")), deleted = 100L),
            Item(id = "note", type = ItemType.NOTE, name = "Note", notes = "hello"),
            Item(id = "nopass", type = ItemType.LOGIN, name = "SSO", login = Login("u", "", listOf("http://plain.example"))),
        )

        val report = HealthReport.of(items, meter)
        assertEquals(6, report.logins)
        assertEquals(listOf("weak"), report.weak.map { it.item.id })
        assertEquals(1, report.reused.size)
        assertEquals(listOf("reuse1", "reuse2"), report.reused[0].map { it.id })
        assertEquals(listOf("http"), report.unsecured.map { it.id })
        assertEquals(setOf("weak", "reuse1", "reuse2", "http"), report.atRisk)
        // 2 healthy out of 6 -> 33%
        assertEquals(33, report.score)
    }

    @Test
    fun `isUnsecured distinguishes public HTTP from local and HTTPS`() {
        assertTrue(HealthReport.isUnsecured("http://example.com/login"))
        assertFalse(HealthReport.isUnsecured("https://example.com/login"))
        assertFalse(HealthReport.isUnsecured("http://localhost:3000"))
        assertFalse(HealthReport.isUnsecured("http://127.0.0.1"))
        assertFalse(HealthReport.isUnsecured("http://192.168.0.1"))
        assertFalse(HealthReport.isUnsecured("http://10.0.0.1"))
        assertFalse(HealthReport.isUnsecured("http://printer.local"))
        assertFalse(HealthReport.isUnsecured("androidapp://com.example.app"))
    }
}
