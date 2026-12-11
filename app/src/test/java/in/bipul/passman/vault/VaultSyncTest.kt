package `in`.bipul.passman.vault

import `in`.bipul.passman.vault.VaultSync.ChangeType
import `in`.bipul.passman.vault.VaultSync.Field
import `in`.bipul.passman.vault.VaultSync.Side
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VaultSyncTest {

    private fun login(id: String, name: String = id, password: String = "pw-$id", updated: Long = 1, notes: String = "", deleted: Long = 0) =
        Item(id = id, type = ItemType.LOGIN, name = name, notes = notes, login = Login("user", password), updated = updated, deleted = deleted)

    @Test
    fun `three-way sync tells the other phone's changes from this phone's and from conflicts`() {
        val base = VaultContents(listOf(login("a"), login("b"), login("c"), login("d")), generation = 5)
        val local = VaultContents(
            listOf(login("a", password = "new-here", updated = 10), login("b"), login("c", deleted = 9, updated = 9), login("d"), login("e")),
            generation = 8,
        )
        val remote = VaultContents(
            listOf(login("a", name = "A renamed", updated = 20), login("b", notes = "from there", updated = 7), login("c"), login("f")),
            generation = 7,
        )
        val analysis = VaultSync.analyze(base, local, remote)
        assertEquals(
            listOf("b" to ChangeType.EDITED, "d" to ChangeType.DELETED, "f" to ChangeType.ADDED),
            analysis.incoming.map { it.id to it.type },
        )
        assertEquals(setOf(Field.NOTES), analysis.incoming.first { it.id == "b" }.fields)
        assertEquals(listOf("c" to ChangeType.TRASHED, "e" to ChangeType.ADDED), analysis.outgoing.map { it.id to it.type })
        assertEquals(listOf("a"), analysis.conflicts.map { it.id })
        assertEquals(Side.OTHER, analysis.conflicts.single().suggested)
        assertTrue(analysis.needsReview)
        assertFalse(analysis.rollback)

        val keptMine = VaultSync.merge(base, local, remote, mapOf("a" to Side.THIS_PHONE))
        assertEquals(listOf("a", "b", "c", "e", "f"), keptMine.items.map { it.id })
        assertEquals("new-here", keptMine.items.first { it.id == "a" }.login.password)
        assertEquals("from there", keptMine.items.first { it.id == "b" }.notes)
        assertTrue(keptMine.items.first { it.id == "c" }.inTrash)
        assertEquals(8, keptMine.generation)
        assertEquals("A renamed", VaultSync.merge(base, local, remote).items.first { it.id == "a" }.name)
    }

    @Test
    fun `without a base nothing is deleted, and the same new entry on both phones isn't doubled`() {
        val local = VaultContents(listOf(login("x"), login("y", password = "old", updated = 1), login("mine-split", name = "Code", password = "same")))
        val remote = VaultContents(listOf(login("y", password = "newer", updated = 5), login("z"), login("their-split", name = "Code", password = "same")))
        val analysis = VaultSync.analyze(null, local, remote)
        assertEquals(listOf("z"), analysis.incoming.map { it.id })
        assertEquals(listOf("x"), analysis.outgoing.map { it.id })
        assertEquals(listOf("y"), analysis.conflicts.map { it.id })
        assertFalse(analysis.hasBase)
        val merged = VaultSync.merge(null, local, remote)
        assertEquals(listOf("x", "y", "mine-split", "z"), merged.items.map { it.id })
        assertEquals("newer", merged.items.first { it.id == "y" }.login.password)
    }

    @Test
    fun `older copies, mass removals, 2FA order and never-save changes are flagged`() {
        val items = (1..10).map { login("i$it") }
        val base = VaultContents(items, neverSave = setOf("old.example"), totpOrder = listOf("i1", "i2"), generation = 10)
        val local = base.copy(neverSave = setOf("old.example", "new.example"))
        val remote = base.copy(items = items.drop(5), neverSave = emptySet(), totpOrder = listOf("i2", "i1"), generation = 12)
        val analysis = VaultSync.analyze(base, local, remote)
        assertEquals(5, analysis.removals)
        assertTrue(analysis.massRemoval)
        assertTrue(analysis.orderChanged)
        assertTrue(analysis.neverSaveChanged)
        val merged = VaultSync.merge(base, local, remote)
        assertEquals(listOf("i2", "i1"), merged.totpOrder)
        assertEquals(setOf("new.example"), merged.neverSave)

        assertTrue(VaultSync.analyze(base, local, base.copy(generation = 9)).rollback)
        assertFalse(VaultSync.analyze(base, local, local).needsReview)
    }
}
