package `in`.bipul.passman.vault

import `in`.bipul.passman.crypto.KdfParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class VaultTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val fastKdf = KdfParams(memoryKiB = 128, iterations = 1, parallelism = 1)

    private fun newVault(dir: File = temp.newFolder(), clock: () -> Long = { 1_000_000L }) =
        Vault(dir, kdf = fastKdf, clock = clock, io = Dispatchers.Unconfined, cpu = Dispatchers.Unconfined)

    @Test
    fun `VaultFile validates format, algorithm, and KDF bounds`() {
        runBlocking {
            val vault = newVault()
            vault.create("master-password")
            val bytes = vault.fileBytes()!!
            val parsed = VaultFile.parse(bytes)
            assertEquals(vault.vaultId, parsed.vaultId)
            assertTrue(VaultFile.isVault(bytes))

            assertThrows(NotVaultException::class.java) { VaultFile.parse("not json".toByteArray()) }
            assertThrows(NotVaultException::class.java) { VaultFile.parse("""{"app":"Other","format":1}""".toByteArray()) }

            val json = JSONObject(String(bytes, Charsets.UTF_8))
            val newer = JSONObject(json.toString()).put("format", 2)
            assertThrows(NewerVaultException::class.java) { VaultFile.parse(newer.toString().toByteArray()) }

            val missingFormat = JSONObject(json.toString()).apply { remove("format") }
            assertThrows(NotVaultException::class.java) { VaultFile.parse(missingFormat.toString().toByteArray()) }

            val unknownAlgo = JSONObject(json.toString()).apply { getJSONObject("kdf").put("algorithm", "scrypt") }
            assertThrows(NewerVaultException::class.java) { VaultFile.parse(unknownAlgo.toString().toByteArray()) }

            val hostileMem = JSONObject(json.toString()).apply { getJSONObject("kdf").put("memoryKiB", KdfParams.MAX_MEMORY_KIB + 1) }
            assertThrows(NotVaultException::class.java) { VaultFile.parse(hostileMem.toString().toByteArray()) }
        }
    }

    @Test
    fun `ItemJson round-trips all item types, custom fields, history, trash and neverSave`() {
        val contents = VaultContents(
            items = listOf(
                Item(
                    id = "1",
                    type = ItemType.LOGIN,
                    name = "GitHub",
                    folder = "Work",
                    notes = "Primary account",
                    favorite = true,
                    fields = listOf(CustomField("Recovery", "abcd-1234", hidden = true)),
                    login = Login(
                        username = "alice",
                        password = "secret",
                        uris = listOf("https://github.com", "androidapp://com.github.android"),
                        totp = "JBSWY3DPEHPK3PXP",
                        history = listOf(OldPassword("old", 500L)),
                        passkeys = listOf(
                            Passkey(
                                credentialId = "cred-id-123",
                                rpId = "github.com",
                                rpName = "GitHub",
                                userHandle = "dXNlci0x",
                                userName = "alice",
                                userDisplayName = "Alice Smith",
                                privateKey = "cGtjczgtZGVy",
                                created = 150L,
                                lastUsed = 190L,
                                signCount = 3L,
                            ),
                        ),
                    ),
                    created = 100L,
                    updated = 200L,
                ),
                Item(id = "2", type = ItemType.NOTE, name = "Wi-Fi", notes = "Guest: 1234", created = 10L, updated = 20L),
                Item(
                    id = "3",
                    type = ItemType.CARD,
                    name = "Visa",
                    card = Card("Alice", "4111111111111111", "Visa", "12", "2029", "123", "4567"),
                    created = 10L,
                    updated = 20L,
                ),
                Item(
                    id = "4",
                    type = ItemType.IDENTITY,
                    name = "Personal",
                    identity = Identity("Ms", "Alice", "M", "Smith", "Acme", "a@b.c", "+1555", "1 Main", "Apt 2", "Metropolis", "NY", "10001", "US", "asmith", "P123", "L456", "N789"),
                    deleted = 999L,
                    created = 10L,
                    updated = 20L,
                ),
            ),
            neverSave = setOf("https://example.com", "androidapp://com.example.app"),
        )
        val roundTripped = ItemJson.read(ItemJson.write(contents))
        assertEquals(contents, roundTripped)
    }

    @Test
    fun `create, lock, unlock, wrong password, biometric key and password change work`() = runBlocking {
        val dir = temp.newFolder()
        val vault = newVault(dir)
        vault.load()
        assertEquals(VaultState.None, vault.current)

        vault.create("first-master")
        assertTrue(vault.isUnlocked)
        val savedKey = vault.vaultKey()!!
        val login = Item(type = ItemType.LOGIN, name = "Example", login = Login(username = "u", password = "p"))
        vault.save(login)

        vault.lock()
        assertFalse(vault.isUnlocked)
        assertEquals(VaultState.Locked, vault.current)
        assertNull(vault.vaultKey())

        // Re-open in a fresh Vault instance on the same directory
        val reloaded = newVault(dir)
        reloaded.load()
        assertEquals(VaultState.Locked, reloaded.current)
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlock("wrong"))
        assertEquals(UnlockResult.OK, reloaded.unlock("first-master"))
        assertEquals(1, (reloaded.current as VaultState.Open).active.size)

        // Unlock with saved vault key (biometric path)
        reloaded.lock()
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlockWithKey(ByteArray(32) { 9 }))
        assertEquals(UnlockResult.OK, reloaded.unlockWithKey(savedKey))

        // Change master password
        assertFalse(reloaded.changePassword("wrong", "second-master"))
        assertTrue(reloaded.changePassword("first-master", "second-master"))
        assertTrue(reloaded.checkPassword("second-master"))
        assertFalse(reloaded.checkPassword("first-master"))

        reloaded.lock()
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlock("first-master"))
        assertEquals(UnlockResult.OK, reloaded.unlock("second-master"))
        assertEquals(1, (reloaded.current as VaultState.Open).active.size)
        // A new master password comes with a new vault key: the old one (as kept for fingerprint unlock) opens nothing now.
        assertFalse(reloaded.vaultKey()!!.contentEquals(savedKey))
        reloaded.lock()
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlockWithKey(savedKey))
    }

    @Test
    fun `a forgotten master password is reset with the fingerprint copy of the vault key, which keeps working`() = runBlocking {
        val dir = temp.newFolder()
        val vault = newVault(dir)
        vault.create("forgotten-master")
        vault.save(Item(id = "kept", type = ItemType.NOTE, name = "Kept"))
        val fingerprintKey = vault.vaultKey()!!
        val generation = vault.contents!!.generation
        vault.lock()

        // From the lock screen: a key that isn't this vault's resets nothing; the right one sets the password and unlocks.
        assertFalse(vault.resetPassword(ByteArray(32) { 7 }, "new-master"))
        assertFalse(vault.isUnlocked)
        assertTrue(vault.resetPassword(fingerprintKey, "new-master"))
        assertTrue(vault.isUnlocked)
        assertEquals(listOf("kept"), vault.contents!!.items.map { it.id })
        assertTrue(vault.contents!!.generation > generation)
        assertTrue(vault.vaultKey()!!.contentEquals(fingerprintKey))

        val reloaded = newVault(dir)
        reloaded.load()
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlock("forgotten-master"))
        assertEquals(UnlockResult.OK, reloaded.unlock("new-master"))
        reloaded.lock()
        assertEquals(UnlockResult.OK, reloaded.unlockWithKey(fingerprintKey))

        // While unlocked (Settings): the vault stays open with the same key.
        assertTrue(reloaded.resetPassword(fingerprintKey, "third-master"))
        assertTrue(reloaded.isUnlocked)
        reloaded.lock()
        assertEquals(UnlockResult.WRONG_PASSWORD, reloaded.unlock("new-master"))
        assertEquals(UnlockResult.OK, reloaded.unlock("third-master"))
    }

    @Test
    fun `a synced master password is taken only while this vault's own is unchanged and around its current key`() = runBlocking {
        val vault = newVault()
        vault.create("first")
        val first = VaultFile.parse(vault.fileBytes()!!)
        assertTrue(vault.resetPassword(vault.vaultKey()!!, "second"))
        assertEquals(1L, vault.contents!!.passwordVersion)
        val second = VaultFile.parse(vault.fileBytes()!!)

        // Expecting the first password, but it's the second now: nothing is taken.
        assertFalse(vault.applySync(first, expect = first) { it })
        assertTrue(VaultFile.parse(vault.fileBytes()!!).sameKeyAs(second))

        // A file sealing a vault key this vault no longer has (its password was changed since): nothing is taken.
        assertTrue(vault.changePassword("second", "third"))
        assertEquals(2L, vault.contents!!.passwordVersion)
        assertFalse(vault.applySync(second) { it })
        vault.lock()
        assertEquals(UnlockResult.OK, vault.unlock("third"))
    }

    @Test
    fun `a login combining a password, 2FA code and passkey is always stored as separate entries`() = runBlocking {
        val vault = newVault()
        vault.create("master-pass")
        val pk = Passkey(credentialId = "Y3JlZC0x", rpId = "github.com", userHandle = "dTE", userName = "alice", privateKey = "a2V5")
        vault.save(Item(id = "gh", type = ItemType.LOGIN, name = "GitHub", notes = "n", login = Login("alice", "pw", listOf("https://github.com"), totp = "JBSWY3DPEHPK3PXP", passkeys = listOf(pk))))
        val items = (vault.current as VaultState.Open).contents.items
        assertEquals(listOf(LoginKind.PASSWORD, LoginKind.TOTP, LoginKind.PASSKEY), items.map { it.kind })
        val password = items.single { it.id == "gh" }
        assertEquals("pw", password.login.password)
        assertTrue(password.login.totp.isEmpty() && password.login.passkeys.isEmpty())
        assertEquals("n", password.notes)
        assertTrue(items.all { it.login.uris == listOf("https://github.com") })
        // Saving again changes nothing more: separate entries stay as they are.
        vault.separateCredentials()
        assertEquals(items, (vault.current as VaultState.Open).contents.items)
    }

    @Test
    fun `the 2FA order is saved with the vault and forgets deleted entries`() = runBlocking {
        val dir = temp.newFolder()
        val vault = newVault(dir)
        vault.create("master-pass")
        for (id in listOf("a", "b", "c")) vault.save(Item(id = id, type = ItemType.LOGIN, name = id, login = Login(totp = "JBSWY3DPEHPK3PXP")))
        vault.setTotpOrder(listOf("c", "a", "b"))
        vault.deleteForever(setOf("a"))
        vault.lock()
        val reloaded = newVault(dir)
        reloaded.load()
        assertEquals(UnlockResult.OK, reloaded.unlock("master-pass"))
        assertEquals(listOf("c", "b"), (reloaded.current as VaultState.Open).contents.totpOrder)
    }

    @Test
    fun `password history, trash, restore, purge and neverSave work`() = runBlocking {
        var now = 10_000L
        val vault = newVault(clock = { now })
        vault.create("master-pass")

        val item = Item(id = "login-1", type = ItemType.LOGIN, name = "Site", login = Login(username = "u", password = "p0"))
        vault.save(item)
        for (i in 1..7) {
            now += 1000L
            vault.save(item.copy(login = item.login.copy(password = "p$i")))
        }
        val updated = (vault.current as VaultState.Open).find("login-1")!!
        assertEquals("p7", updated.login.password)
        assertEquals(Login.HISTORY_SIZE, updated.login.history.size)
        assertEquals(listOf("p6", "p5", "p4", "p3", "p2"), updated.login.history.map { it.password })

        vault.setFavorite("login-1", true)
        assertTrue((vault.current as VaultState.Open).find("login-1")!!.favorite)

        // Trash & restore
        now = 100_000L
        vault.trash(setOf("login-1"))
        assertEquals(0, (vault.current as VaultState.Open).active.size)
        assertEquals(1, (vault.current as VaultState.Open).trash.size)

        vault.restore(setOf("login-1"))
        assertEquals(1, (vault.current as VaultState.Open).active.size)

        // Trash & purge after 30 days
        vault.trash(setOf("login-1"))
        now += 29L * 24 * 60 * 60 * 1000
        vault.purgeTrash()
        assertEquals(1, (vault.current as VaultState.Open).trash.size)
        now += 2L * 24 * 60 * 60 * 1000
        vault.purgeTrash()
        assertEquals(0, (vault.current as VaultState.Open).trash.size)

        // Never-save
        vault.setNeverSave("https://bank.example", true)
        assertTrue("https://bank.example" in (vault.current as VaultState.Open).contents.neverSave)
        vault.setNeverSave("https://bank.example", false)
        assertFalse("https://bank.example" in (vault.current as VaultState.Open).contents.neverSave)
    }

    @Test
    fun `restoreBackup, openBackup, add merge and erase work`() = runBlocking {
        val v1 = newVault(clock = { 1000L })
        v1.create("vault-one-pass")
        v1.save(Item(id = "shared", type = ItemType.NOTE, name = "Old Title", notes = "v1"))
        val backupBytes = v1.fileBytes()!!
        val originalId = v1.vaultId

        // Restore onto a second vault
        val v2 = newVault(clock = { 2000L })
        assertEquals(UnlockResult.NOT_VAULT, v2.restoreBackup("junk".toByteArray(), "x"))
        assertEquals(UnlockResult.WRONG_PASSWORD, v2.restoreBackup(backupBytes, "wrong"))
        assertEquals(UnlockResult.OK, v2.restoreBackup(backupBytes, "vault-one-pass"))
        assertEquals(originalId, v2.vaultId)
        assertEquals("Old Title", (v2.current as VaultState.Open).find("shared")?.name)

        // openBackup opens a same-vault backup without asking for the password again
        val opened = v2.openBackup(VaultFile.parse(backupBytes), password = null)
        assertNotNull(opened)
        assertEquals(1, opened!!.items.size)

        // add() merges by id: newer wins, older ignored
        v2.add(listOf(Item(id = "shared", type = ItemType.NOTE, name = "Older", notes = "stale", updated = 500L)))
        assertEquals("Old Title", (v2.current as VaultState.Open).find("shared")?.name)
        v2.add(listOf(Item(id = "shared", type = ItemType.NOTE, name = "Newer", notes = "fresh", updated = 5000L)))
        assertEquals("Newer", (v2.current as VaultState.Open).find("shared")?.name)

        // applyImport() stores merged entries as planned (history and dates included) and adds new ones in one write.
        v2.save(Item(id = "login", type = ItemType.LOGIN, name = "Site", login = Login("me", "old")))
        val merged = (v2.current as VaultState.Open).find("login")!!.let {
            it.copy(login = it.login.copy(password = "new", history = listOf(OldPassword("old", 1500L))), updated = 3000L)
        }
        v2.applyImport(added = listOf(Item(type = ItemType.NOTE, name = "Brand new", notes = "n")), updated = listOf(merged))
        val after = (v2.current as VaultState.Open)
        val login = after.find("login")!!
        assertEquals("new", login.login.password)
        assertEquals(listOf("old"), login.login.history.map { it.password })
        assertEquals(2000L, login.created)
        assertEquals(3000L, login.updated)
        assertEquals(2000L, after.contents.items.single { it.name == "Brand new" }.created)

        // Erase removes the vault
        v2.erase()
        assertEquals(VaultState.None, v2.current)
        assertNull(v2.fileBytes())
    }
}
