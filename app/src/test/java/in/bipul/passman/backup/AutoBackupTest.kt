package `in`.bipul.passman.backup

import android.content.Context
import android.net.Uri
import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.ItemType
import `in`.bipul.passman.vault.Vault
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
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
}
