package `in`.bipul.passman.backup

import android.content.Context
import android.net.Uri
import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Login
import `in`.bipul.passman.vault.UnlockResult
import `in`.bipul.passman.vault.Vault
import `in`.bipul.passman.vault.VaultSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
class AutoBackupTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val context = RuntimeEnvironment.getApplication()
    private val fastKdf = KdfParams(128, 1, 1)

    private fun registerFile(name: String, initial: ByteArray? = null): Pair<Uri, File> {
        val uri = Uri.parse("content://backup.test/$name")
        val file = File(temp.root, name)
        if (initial != null) file.writeBytes(initial)
        shadowOf(context.contentResolver).registerOutputStreamSupplier(uri) { FileOutputStream(file) }
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            if (file.exists()) FileInputStream(file) else ByteArrayInputStream(ByteArray(0))
        }
        return uri to file
    }

    @Test
    fun `writes vault backup, skips unchanged writes, and protects foreign or other-vault files`() = runBlocking {
        val vault = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined)
        vault.create("master-pass")
        vault.save(Item(type = ItemType.NOTE, name = "Note", notes = "secret"))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val prefs = context.getSharedPreferences("auto-backup-test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
            var now = 1_700_000_000_000L
            val backup = AutoBackup(context, vault, prefs, scope, clock = { now })

            // Empty new file succeeds
            val (goodUri, goodFile) = registerFile("passmanager-backup.json")
            assertTrue(backup.turnOn(goodUri))
            assertTrue(backup.backUp())
            assertNull(backup.current.problem)
            assertEquals(now, backup.current.lastSaved)
            assertArrayEquals(vault.fileBytes()!!, goodFile.readBytes())

            // Update vault and back up again: overwrites own vault backup cleanly
            now += 5_000L
            vault.save(Item(type = ItemType.NOTE, name = "Second", notes = "updated"))
            assertTrue(backup.backUp())
            assertNull(backup.current.problem)
            assertArrayEquals(vault.fileBytes()!!, goodFile.readBytes())

            // Non-vault file is NEVER overwritten
            val foreignContent = "important document".toByteArray()
            val (foreignUri, foreignFile) = registerFile("notes.txt", foreignContent)
            assertTrue(backup.turnOn(foreignUri))
            assertFalse(backup.backUp())
            assertEquals(BackupProblem.NOT_A_BACKUP, backup.current.problem)
            assertArrayEquals(foreignContent, foreignFile.readBytes())

            // Another vault's backup is NEVER overwritten
            val otherVault = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined)
            otherVault.create("other-pass")
            val otherBytes = otherVault.fileBytes()!!
            val (otherUri, otherFile) = registerFile("other-vault.json", otherBytes)
            assertTrue(backup.turnOn(otherUri))
            assertFalse(backup.backUp())
            assertEquals(BackupProblem.OTHER_VAULT, backup.current.problem)
            assertArrayEquals(otherBytes, otherFile.readBytes())

            // Turn off clears state
            backup.turnOff()
            assertFalse(backup.current.on)
            assertFalse(backup.backUp())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `two phones sync through one file, only after review, with every guardrail`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (uri, shared) = registerFile("shared-backup.json")
            fun phone(name: String, vault: Vault) = AutoBackup(
                context,
                vault,
                context.getSharedPreferences("sync-$name", Context.MODE_PRIVATE).also { it.edit().clear().commit() },
                scope,
                syncDir = temp.newFolder("sync-$name"),
            )

            // Phone A backs up; phone B is set up from that backup and uses the same file.
            val vaultA = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone A")
            vaultA.create("master-pass")
            vaultA.save(Item(id = "shared", type = ItemType.LOGIN, name = "Shared", login = Login("me", "one")))
            val a = phone("a", vaultA)
            assertTrue(a.turnOn(uri))
            assertTrue(a.backUp())
            val vaultB = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone B")
            assertEquals(UnlockResult.OK, vaultB.restoreBackup(shared.readBytes(), "master-pass"))
            val b = phone("b", vaultB)
            assertTrue(b.turnOn(uri))
            assertTrue(b.backUp())

            // B adds an entry: the file is still the one B last synced, so B writes it.
            vaultB.save(Item(id = "from-b", type = ItemType.NOTE, name = "From B", notes = "hello"))
            assertTrue(b.backUp())

            // A changed something too: A finds B's change, and writes nothing until it's reviewed.
            vaultA.save(vaultA.contents!!.items.first { it.id == "shared" }.let { it.copy(login = it.login.copy(password = "two")) })
            val fileBeforeReview = shared.readBytes()
            assertFalse(a.backUp())
            assertEquals(BackupProblem.CHANGED, a.current.problem)
            assertArrayEquals(fileBeforeReview, shared.readBytes())
            val review = a.reviews.value!!
            assertEquals("Phone B", review.writer)
            assertEquals(listOf("from-b" to VaultSync.ChangeType.ADDED), review.analysis.incoming.map { it.id to it.type })
            assertEquals(listOf("shared" to VaultSync.ChangeType.EDITED), review.analysis.outgoing.map { it.id to it.type })
            assertEquals(SyncResult.DONE, a.applySync(emptyMap(), adoptKey = false, password = null))
            assertNull(a.current.problem)
            assertTrue(a.current.undoAt > 0)
            assertEquals(setOf("shared", "from-b"), vaultA.contents!!.items.map { it.id }.toSet())

            // B gets A's change the same way; then both agree and back up without asking.
            assertFalse(b.backUp())
            assertEquals(listOf("shared"), b.reviews.value!!.analysis.incoming.map { it.id })
            assertEquals(SyncResult.DONE, b.applySync(emptyMap(), adoptKey = false, password = null))
            assertEquals("two", vaultB.contents!!.items.first { it.id == "shared" }.login.password)
            assertTrue(a.backUp())
            assertNull(a.current.problem)
            // In step, neither phone rewrites the file any more.
            val settled = shared.readBytes()
            assertTrue(b.backUp())
            assertTrue(a.backUp())
            assertArrayEquals(settled, shared.readBytes())

            // B changes the master password, which gives the vault a new key: A can't open the file until
            // the new password is typed, and writes nothing over it meanwhile.
            val keyBefore = vaultA.vaultKey()!!
            assertTrue(vaultB.changePassword("master-pass", "new-master"))
            assertTrue(b.backUp())
            val rotated = shared.readBytes()
            assertFalse(a.backUp())
            assertEquals(BackupProblem.NEW_PASSWORD, a.current.problem)
            assertNull(a.reviews.value)
            assertEquals(UnlockResult.WRONG_PASSWORD, a.openChanged("guess"))
            assertEquals(UnlockResult.OK, a.openChanged("new-master"))
            assertTrue(a.reviews.value!!.keyChanged && a.reviews.value!!.passwordGiven)
            assertArrayEquals(rotated, shared.readBytes())
            assertEquals(SyncResult.DONE, a.applySync(emptyMap(), adoptKey = true, password = null))
            assertFalse(vaultA.vaultKey()!!.contentEquals(keyBefore))
            vaultA.lock()
            assertEquals(UnlockResult.WRONG_PASSWORD, vaultA.unlock("master-pass"))
            assertEquals(UnlockResult.WRONG_PASSWORD, vaultA.unlockWithKey(keyBefore))
            assertEquals(UnlockResult.OK, vaultA.unlock("new-master"))

            // While locked, a file changed elsewhere is never written over.
            vaultB.save(Item(id = "later", type = ItemType.NOTE, name = "Later"))
            assertTrue(b.backUp())
            vaultA.lock()
            val lockedFile = shared.readBytes()
            assertFalse(a.backUp())
            assertEquals(BackupProblem.CHANGED, a.current.problem)
            assertArrayEquals(lockedFile, shared.readBytes())
            assertEquals(UnlockResult.OK, vaultA.unlock("new-master"))

            // A damaged file is reported, never merged; replacing it keeps a copy.
            shared.writeBytes("{\"app\":\"PassManager\",\"format\":1,\"vault\":\"x\"}".toByteArray())
            assertFalse(a.backUp())
            assertEquals(BackupProblem.DAMAGED, a.current.problem)
            assertTrue(a.keepThisPhone())
            assertArrayEquals(vaultA.fileBytes()!!, shared.readBytes())
            assertTrue(a.current.replacedAt > 0)

            // Undo puts A back as it was before its last sync (before B's new master password): that
            // earlier vault had the old key, so it takes the old master password.
            assertTrue(a.undoNeedsPassword())
            assertEquals(UnlockResult.WRONG_PASSWORD, a.undoLastSync(null))
            assertEquals(UnlockResult.OK, a.undoLastSync("master-pass"))
            vaultA.lock()
            assertEquals(UnlockResult.OK, vaultA.unlock("master-pass"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a master password changed here before syncing the other phone's changes keeps the new password`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (uri, shared) = registerFile("own-change-backup.json")
            fun phone(name: String, vault: Vault) = AutoBackup(
                context,
                vault,
                context.getSharedPreferences("own-$name", Context.MODE_PRIVATE).also { it.edit().clear().commit() },
                scope,
                syncDir = temp.newFolder("own-$name"),
            )
            val vaultA = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone A")
            vaultA.create("old-pass")
            val a = phone("a", vaultA)
            assertTrue(a.turnOn(uri))
            assertTrue(a.backUp())
            val vaultB = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone B")
            assertEquals(UnlockResult.OK, vaultB.restoreBackup(shared.readBytes(), "old-pass"))
            val b = phone("b", vaultB)
            assertTrue(b.turnOn(uri))

            // B saves a change; A changes its master password before it has seen it.
            vaultB.save(Item(id = "from-b", type = ItemType.NOTE, name = "From B"))
            assertTrue(b.backUp())
            val fromB = shared.readBytes()
            assertTrue(vaultA.changePassword("old-pass", "new-pass"))
            assertFalse(a.backUp())
            assertEquals(BackupProblem.OLD_PASSWORD, a.current.problem)
            assertArrayEquals(fromB, shared.readBytes())

            // The previous password opens B's changes; syncing keeps A's new password, never the old one.
            assertEquals(UnlockResult.WRONG_PASSWORD, a.openChanged("new-pass"))
            assertEquals(UnlockResult.OK, a.openChanged("old-pass"))
            val review = a.reviews.value!!
            assertFalse(review.keyChanged)
            assertEquals(listOf("from-b"), review.analysis.incoming.map { it.id })
            assertEquals(SyncResult.DONE, a.applySync(emptyMap(), adoptKey = true, password = null))
            vaultA.lock()
            assertEquals(UnlockResult.WRONG_PASSWORD, vaultA.unlock("old-pass"))
            assertEquals(UnlockResult.OK, vaultA.unlock("new-pass"))
            assertTrue(vaultA.contents!!.items.any { it.id == "from-b" })

            // B then sees A's new password, and takes it once typed.
            assertFalse(b.backUp())
            assertEquals(BackupProblem.NEW_PASSWORD, b.current.problem)
            assertEquals(UnlockResult.OK, b.openChanged("new-pass"))
            assertEquals(SyncResult.DONE, b.applySync(emptyMap(), adoptKey = true, password = null))
            vaultB.lock()
            assertEquals(UnlockResult.OK, vaultB.unlock("new-pass"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a master password reset on one phone is taken by the other when it syncs, without typing it`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (uri, shared) = registerFile("reset-backup.json")
            fun phone(name: String, vault: Vault) = AutoBackup(
                context,
                vault,
                context.getSharedPreferences("reset-$name", Context.MODE_PRIVATE).also { it.edit().clear().commit() },
                scope,
                syncDir = temp.newFolder("reset-$name"),
            )
            val vaultA = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone A")
            vaultA.create("old-pass")
            vaultA.save(Item(id = "shared", type = ItemType.NOTE, name = "Shared"))
            val a = phone("a", vaultA)
            assertTrue(a.turnOn(uri))
            assertTrue(a.backUp())
            val beforeReset = shared.readBytes()
            val vaultB = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone B")
            assertEquals(UnlockResult.OK, vaultB.restoreBackup(beforeReset, "old-pass"))
            val b = phone("b", vaultB)
            assertTrue(b.turnOn(uri))
            assertTrue(b.backUp())
            val fingerprintB = vaultB.vaultKey()!!

            // A resets its forgotten password with its fingerprint; B takes the new one on its next sync, unasked.
            assertTrue(vaultA.resetPassword(vaultA.vaultKey()!!, "reset-pass"))
            assertTrue(a.backUp())
            assertTrue(b.backUp())
            assertNull(b.current.problem)
            assertNull(b.reviews.value)
            assertEquals("Phone A", b.current.passwordFrom)
            vaultB.lock()
            assertEquals(UnlockResult.WRONG_PASSWORD, vaultB.unlock("old-pass"))
            assertEquals(UnlockResult.OK, vaultB.unlock("reset-pass"))
            vaultB.lock()
            assertEquals(UnlockResult.OK, vaultB.unlockWithKey(fingerprintB))
            b.passwordNoticeSeen()
            assertNull(b.current.passwordFrom)
            // In step: neither phone rewrites the file.
            val settled = shared.readBytes()
            assertTrue(a.backUp())
            assertTrue(b.backUp())
            assertArrayEquals(settled, shared.readBytes())

            // An older copy put back (sealed with the old password) never switches B back to it unasked.
            shared.writeBytes(beforeReset)
            assertFalse(b.backUp())
            val rollback = b.reviews.value!!
            assertTrue(rollback.analysis.rollback && rollback.keyChanged && !rollback.followsPassword)
            shared.writeBytes(settled)
            assertTrue(b.backUp())

            // A resets again and renames an entry: B reviews the rename, and the new password comes with it.
            assertTrue(vaultA.resetPassword(vaultA.vaultKey()!!, "second-reset"))
            vaultA.save(vaultA.contents!!.items.first { it.id == "shared" }.copy(name = "Renamed"))
            assertTrue(a.backUp())
            assertFalse(b.backUp())
            val review = b.reviews.value!!
            assertTrue(review.followsPassword && !review.keyChanged)
            assertEquals(listOf("shared"), review.analysis.incoming.map { it.id })
            assertEquals(SyncResult.DONE, b.applySync(emptyMap(), adoptKey = false, password = null))
            vaultB.lock()
            assertEquals(UnlockResult.WRONG_PASSWORD, vaultB.unlock("reset-pass"))
            assertEquals(UnlockResult.OK, vaultB.unlock("second-reset"))
            assertEquals("Renamed", vaultB.contents!!.items.first { it.id == "shared" }.name)

            // A newer file whose master password was swapped by someone without the vault key isn't taken unasked.
            assertTrue(b.backUp())
            assertTrue(vaultA.resetPassword(vaultA.vaultKey()!!, "third-reset"))
            assertTrue(a.backUp())
            val forged = JSONObject(String(shared.readBytes(), Charsets.UTF_8))
                .put("key", java.util.Base64.getEncoder().encodeToString(ByteArray(60) { 1 }))
            shared.writeBytes(forged.toString(2).toByteArray(Charsets.UTF_8))
            assertFalse(b.backUp())
            val forgedReview = b.reviews.value!!
            assertTrue(forgedReview.keyChanged && !forgedReview.followsPassword)
            vaultB.lock()
            assertEquals(UnlockResult.OK, vaultB.unlock("second-reset"))

            // Keeping B's vault puts B's older password back in the file, at a newer save: A never follows it.
            assertTrue(b.keepThisPhone())
            assertFalse(a.backUp())
            val older = a.reviews.value!!
            assertTrue(older.keyChanged && !older.followsPassword)
            vaultA.lock()
            assertEquals(UnlockResult.OK, vaultA.unlock("third-reset"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `undo lasts only until the vault changes, and a file the other phone repaired isn't replaced as damaged`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (uri, shared) = registerFile("repaired-backup.json")
            fun phone(name: String, vault: Vault) = AutoBackup(
                context,
                vault,
                context.getSharedPreferences("repair-$name", Context.MODE_PRIVATE).also { it.edit().clear().commit() },
                scope,
                syncDir = temp.newFolder("repair-$name"),
            )
            val vaultA = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone A")
            vaultA.create("master-pass")
            val a = phone("a", vaultA)
            assertTrue(a.turnOn(uri))
            assertTrue(a.backUp())
            val vaultB = Vault(temp.newFolder(), fastKdf, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined, device = "Phone B")
            assertEquals(UnlockResult.OK, vaultB.restoreBackup(shared.readBytes(), "master-pass"))
            val b = phone("b", vaultB)
            assertTrue(b.turnOn(uri))
            vaultB.save(Item(id = "from-b", type = ItemType.NOTE, name = "From B"))
            assertTrue(b.backUp())
            assertFalse(a.backUp())
            assertEquals(SyncResult.DONE, a.applySync(emptyMap(), adoptKey = false, password = null))
            assertTrue(a.current.undoAt > 0)

            // A edits after the sync: undoing would lose that, so it's no longer offered.
            vaultA.save(Item(id = "from-a", type = ItemType.NOTE, name = "From A"))
            assertTrue(a.backUp())
            assertEquals(0L, a.current.undoAt)
            assertEquals(UnlockResult.NOT_VAULT, a.undoLastSync(null))

            // The file gets damaged; B replaces it first. A's late "replace" must not overwrite B's good file.
            shared.writeBytes("junk".toByteArray())
            assertFalse(a.backUp())
            assertEquals(BackupProblem.DAMAGED, a.current.problem)
            assertFalse(b.backUp())
            assertTrue(b.keepThisPhone())
            val repaired = shared.readBytes()
            assertFalse(a.keepThisPhone())
            assertArrayEquals(repaired, shared.readBytes())
            assertEquals(BackupProblem.CHANGED, a.current.problem)
        } finally {
            scope.cancel()
        }
    }
}
