package `in`.bipul.passman.vault

import `in`.bipul.passman.crypto.Aead
import `in`.bipul.passman.crypto.BadKeyException
import `in`.bipul.passman.crypto.Bytes
import `in`.bipul.passman.crypto.KdfParams
import `in`.bipul.passman.crypto.MasterKey
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

sealed interface VaultState {
    data object Loading : VaultState

    /** No vault on this phone yet: create one, or restore a backup. */
    data object None : VaultState

    data object Locked : VaultState

    /** The vault file is damaged, or from a newer version of the app ([newer]). */
    data class Unreadable(val newer: Boolean) : VaultState

    data class Open(val contents: VaultContents, val revision: Int) : VaultState {
        val active: List<Item> by lazy { contents.items.filter { !it.inTrash } }
        val trash: List<Item> by lazy { contents.items.filter { it.inTrash }.sortedByDescending { it.deleted } }
        val folders: List<String> by lazy { active.map { it.folder.trim() }.filter { it.isNotEmpty() }.distinct().sortedWith(String.CASE_INSENSITIVE_ORDER) }

        fun find(id: String): Item? = contents.items.firstOrNull { it.id == id }
    }
}

enum class UnlockResult { OK, WRONG_PASSWORD, DAMAGED, NEWER_VERSION, NOT_VAULT }

class VaultLockedException : IllegalStateException("The vault is locked")

/**
 * The vault on this phone: one encrypted file ([VaultFile]) in the app's private storage, written
 * atomically after every change, and, while unlocked, its decrypted items in memory. Locking wipes
 * the vault key; the items are dropped with it.
 */
class Vault(
    dir: File,
    private val kdf: KdfParams = KdfParams.DEFAULT,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Argon2id runs here: it keeps the CPU busy for a moment, and must never block the main thread. */
    private val cpu: CoroutineDispatcher = Dispatchers.Default,
    /** This phone's name, saved with each change so a synced phone can say where a change came from. */
    private val device: String = "",
) {
    private val storeDir = dir.also { it.mkdirs() }
    private val storeFile = File(storeDir, "vault.json")
    private val mutex = Mutex()
    private val state = MutableStateFlow<VaultState>(VaultState.Loading)
    val states: StateFlow<VaultState> = state.asStateFlow()
    val current: VaultState get() = state.value

    /** Counts the vault file's writes since the app started; automatic backups follow it. */
    private val writes = MutableStateFlow(0)
    val saves: StateFlow<Int> = writes.asStateFlow()

    private val keyLock = Any()

    /** The vault key while unlocked; wiped (zeroed) on [lock]. */
    private var key: ByteArray? = null

    @Volatile
    private var file: VaultFile? = null

    val isUnlocked: Boolean get() = synchronized(keyLock) { key != null }

    val vaultId: String? get() = file?.vaultId

    /** Reads whether there's a vault (not its contents). Safe to call again. */
    suspend fun load() = mutex.withLock {
        if (state.value != VaultState.Loading) return@withLock
        state.value = withContext(io) {
            try {
                if (!storeFile.exists()) throw FileNotFoundException(storeFile.path)
                file = VaultFile.parse(storeFile.readBytes())
                VaultState.Locked
            } catch (e: FileNotFoundException) {
                VaultState.None
            } catch (e: NewerVaultException) {
                VaultState.Unreadable(newer = true)
            } catch (e: IOException) {
                VaultState.Unreadable(newer = false)
            }
        }
    }

    /** A new, empty vault that [password] opens, replacing any on this phone. It's left unlocked. */
    suspend fun create(password: String) = mutex.withLock {
        val vaultId = UUID.randomUUID().toString()
        val vaultKey = Bytes.random(Aead.KEY_BYTES)
        val salt = Bytes.random(MasterKey.SALT_BYTES)
        val master = withContext(cpu) { MasterKey.derive(password, salt, kdf) }
        try {
            val sealedKey = Aead.seal(master, vaultKey, VaultFile.keyContext(vaultId))
            val (sealed, contents) = seal(VaultFile(vaultId, kdf, salt, sealedKey, ByteArray(0)), vaultKey, VaultContents())
            write(sealed)
            setKey(vaultKey)
            state.value = VaultState.Open(contents, 1)
        } finally {
            master.fill(0)
        }
    }

    suspend fun unlock(password: String): UnlockResult = mutex.withLock {
        val f = file ?: return@withLock UnlockResult.DAMAGED
        val vaultKey = try {
            openKey(f, password)
        } catch (e: BadKeyException) {
            return@withLock UnlockResult.WRONG_PASSWORD
        }
        open(f, vaultKey)
    }

    /** Unlocks with the vault key itself (from fingerprint unlock). Wrong key: that copy is stale. */
    suspend fun unlockWithKey(vaultKey: ByteArray): UnlockResult = mutex.withLock {
        val f = file ?: return@withLock UnlockResult.DAMAGED
        open(f, vaultKey.copyOf()).let { if (it == UnlockResult.DAMAGED) UnlockResult.WRONG_PASSWORD else it }
    }

    fun lock() {
        synchronized(keyLock) {
            key?.fill(0)
            key = null
        }
        if (state.value is VaultState.Open) state.value = VaultState.Locked
    }

    /** A copy of the vault key, to keep behind fingerprint unlock; null while locked. */
    fun vaultKey(): ByteArray? = synchronized(keyLock) { key?.copyOf() }

    /** Whether [password] is the master password (asked again before exports and erasing). */
    suspend fun checkPassword(password: String): Boolean = mutex.withLock {
        val f = file ?: return@withLock false
        try {
            openKey(f, password).fill(0)
            true
        } catch (e: BadKeyException) {
            false
        }
    }

    /**
     * Sets a new master password: [current] must open the vault. Everything is encrypted again with a
     * brand-new vault key, so the old password (or any copy of the vault key it unlocked) opens nothing
     * saved from now on, not even future backups. Fingerprint unlock holds the old key and must be set
     * up again. False if [current] is wrong.
     */
    suspend fun changePassword(current: String, new: String): Boolean = mutex.withLock {
        val f = file ?: return@withLock false
        val open = state.value as? VaultState.Open ?: return@withLock false
        try {
            openKey(f, current).fill(0)
        } catch (e: BadKeyException) {
            return@withLock false
        }
        val salt = Bytes.random(MasterKey.SALT_BYTES)
        val master = withContext(cpu) { MasterKey.derive(new, salt, kdf) }
        val newKey = Bytes.random(Aead.KEY_BYTES)
        try {
            val next = open.contents.copy(
                generation = open.contents.generation + 1,
                writer = device,
                written = clock(),
                passwordVersion = open.contents.passwordVersion + 1,
            )
            val sealedKey = Aead.seal(master, newKey, VaultFile.keyContext(f.vaultId))
            val (sealed, contents) = seal(VaultFile(f.vaultId, kdf, salt, sealedKey, ByteArray(0)), newKey, next)
            write(sealed)
            // Locked meanwhile: it stays locked (and opens with the new password).
            if (replaceKeyIfUnlocked(newKey)) state.value = VaultState.Open(contents, open.revision + 1)
            true
        } finally {
            master.fill(0)
            newKey.fill(0)
        }
    }

    /**
     * Sets a new master password for someone who forgot theirs: [vaultKey] (fingerprint unlock's copy,
     * opened once they proved who they are) must open the vault. Unlike [changePassword], the vault key
     * stays and only the master password around it changes, so fingerprint unlock keeps working and
     * other phones syncing this vault take the new password without it being typed there. Backups made
     * before still open with the forgotten password. A locked vault is left unlocked. False if [vaultKey]
     * doesn't open the vault.
     */
    suspend fun resetPassword(vaultKey: ByteArray, new: String): Boolean = mutex.withLock {
        val f = file ?: return@withLock false
        val saved = try {
            decrypt(f, vaultKey)
        } catch (e: BadKeyException) {
            return@withLock false
        } catch (e: JSONException) {
            return@withLock false
        }
        val open = state.value as? VaultState.Open
        val current = open?.contents ?: saved
        val next = current.copy(generation = current.generation + 1, writer = device, written = clock(), passwordVersion = current.passwordVersion + 1)
        val salt = Bytes.random(MasterKey.SALT_BYTES)
        val master = withContext(cpu) { MasterKey.derive(new, salt, kdf) }
        val contents = try {
            val sealedKey = Aead.seal(master, vaultKey, VaultFile.keyContext(f.vaultId))
            val (sealed, named) = seal(VaultFile(f.vaultId, kdf, salt, sealedKey, ByteArray(0)), vaultKey, next)
            write(sealed)
            named
        } finally {
            master.fill(0)
        }
        if (open == null) {
            setKey(vaultKey.copyOf())
            state.value = VaultState.Open(contents, 1)
        } else if (isUnlocked) {
            state.value = VaultState.Open(contents, open.revision + 1)
        }
        true
    }

    /** Adds [item], or saves the changes to it; a replaced password goes into the login's history. */
    suspend fun save(item: Item) = change { contents ->
        val now = clock()
        val old = contents.items.firstOrNull { it.id == item.id }
        var saved = item.normalized().copy(created = old?.created ?: now, updated = now)
        if (old != null && old.type == ItemType.LOGIN) {
            val baseHistory = old.login.history
            val history = if (old.login.password.isNotEmpty() && old.login.password != saved.login.password) {
                (listOf(OldPassword(old.login.password, now)) + baseHistory)
                    .distinctBy { it.password }
                    .filter { it.password != saved.login.password }
                    .take(Login.HISTORY_SIZE)
            } else {
                baseHistory
            }
            saved = saved.copy(login = saved.login.copy(history = history))
        }
        contents.copy(items = if (old == null) contents.items + saved else contents.items.map { if (it.id == item.id) saved else it })
    }

    suspend fun setFavorite(id: String, favorite: Boolean) = change { contents ->
        contents.copy(items = contents.items.map { if (it.id == id && it.favorite != favorite) it.copy(favorite = favorite, updated = clock()) else it })
    }

    suspend fun trash(ids: Set<String>) = change { contents ->
        val now = clock()
        contents.copy(items = contents.items.map { if (it.id in ids && !it.inTrash) it.copy(deleted = now, updated = now) else it })
    }

    suspend fun restore(ids: Set<String>) = change { contents ->
        val now = clock()
        contents.copy(items = contents.items.map { if (it.id in ids && it.inTrash) it.copy(deleted = 0, updated = now) else it })
    }

    suspend fun deleteForever(ids: Set<String>) = change { contents -> contents.copy(items = contents.items.filterNot { it.id in ids }) }

    suspend fun emptyTrash() = change { contents -> contents.copy(items = contents.items.filterNot { it.inTrash }) }

    /** Splits logins that hold more than one credential (from older versions) into separate entries. */
    suspend fun separateCredentials() = change { it }

    /** Items brought in by an import. One with the id of an item here (a PassManager backup) replaces it if it's newer. */
    suspend fun add(items: List<Item>) = change { contents ->
        val now = clock()
        val byId = contents.items.associateBy { it.id }.toMutableMap()
        for (item in items) {
            val existing = byId[item.id]
            val incoming = item.normalized().let { if (it.created == 0L) it.copy(created = now) else it }.let { if (it.updated == 0L) it.copy(updated = now) else it }
            if (existing == null || existing.updated < incoming.updated) byId[item.id] = incoming
        }
        contents.copy(items = byId.values.toList())
    }

    /**
     * An import's outcome in one write: [added] items are new, and each of [updated] (already merged
     * with the entry it updates, history and dates included) replaces the item with its ID.
     */
    suspend fun applyImport(added: List<Item>, updated: List<Item>) = change { contents ->
        val now = clock()
        val changes = updated.associateBy { it.id }
        val kept = contents.items.map { old ->
            changes[old.id]?.normalized()?.copy(created = old.created, updated = changes.getValue(old.id).updated.takeIf { it > 0 } ?: now) ?: old
        }
        val ids = kept.mapTo(HashSet()) { it.id }
        val fresh = added.filter { it.id !in ids }.map { item ->
            item.normalized().let { if (it.created == 0L) it.copy(created = now) else it }.let { if (it.updated == 0L) it.copy(updated = now) else it }
        }
        contents.copy(items = kept + fresh)
    }

    /** Stops (or, with [never] false, resumes) offering to save logins for [target], a website or app. */
    suspend fun setNeverSave(target: String, never: Boolean) = change { contents ->
        contents.copy(neverSave = if (never) contents.neverSave + target else contents.neverSave - target)
    }

    /** The order the user chose for the 2FA tab ([ids] of 2FA entries); empty: A–Z. */
    suspend fun setTotpOrder(ids: List<String>) = change { it.copy(totpOrder = ids) }

    /** Deletes items that have been in the Trash longer than [days] days. */
    suspend fun purgeTrash(days: Int = TRASH_DAYS) = change { contents ->
        val cutoff = clock() - days * DAY
        contents.copy(items = contents.items.filterNot { it.inTrash && it.deleted < cutoff })
    }

    /**
     * Replaces this phone's vault (if any) with the backup in [bytes], which [password] opens; it's
     * left unlocked. Restoring keeps the backup's vault key and id, so it's the same vault.
     */
    suspend fun restoreBackup(bytes: ByteArray, password: String): UnlockResult = mutex.withLock {
        val f = try {
            VaultFile.parse(bytes)
        } catch (e: NewerVaultException) {
            return@withLock UnlockResult.NEWER_VERSION
        } catch (e: IOException) {
            return@withLock UnlockResult.NOT_VAULT
        }
        val vaultKey = try {
            openKey(f, password)
        } catch (e: BadKeyException) {
            return@withLock UnlockResult.WRONG_PASSWORD
        }
        val contents = try {
            decrypt(f, vaultKey)
        } catch (e: BadKeyException) {
            vaultKey.fill(0)
            return@withLock UnlockResult.DAMAGED
        } catch (e: JSONException) {
            vaultKey.fill(0)
            return@withLock UnlockResult.DAMAGED
        }
        write(f)
        setKey(vaultKey)
        state.value = VaultState.Open(contents, 1)
        UnlockResult.OK
    }

    /**
     * Opens the backup [file] for an import: with this vault's own key when it's a backup of this
     * vault, else with [password]. Null if neither opens it.
     */
    suspend fun openBackup(file: VaultFile, password: String?): VaultContents? {
        val own = if (file.vaultId == this.file?.vaultId) vaultKey() else null
        if (own != null) {
            try {
                return decrypt(file, own)
            } catch (e: BadKeyException) {
                // Its key changed since: the password decides.
            } catch (e: JSONException) {
                return null
            } finally {
                own.fill(0)
            }
        }
        if (password == null) return null
        val vaultKey = try {
            openKey(file, password)
        } catch (e: BadKeyException) {
            return null
        }
        return try {
            decrypt(file, vaultKey)
        } catch (e: BadKeyException) {
            null
        } catch (e: JSONException) {
            null
        } finally {
            vaultKey.fill(0)
        }
    }

    /** The vault file as it's stored (encrypted), for backups and exports; null without a vault. */
    fun fileBytes(): ByteArray? = file?.toBytes()

    /** Deletes the vault from this phone. */
    suspend fun erase() = mutex.withLock {
        synchronized(keyLock) {
            key?.fill(0)
            key = null
        }
        withContext(io) {
            storeFile.delete()
            File(storeDir, "vault.json.tmp").delete()
        }
        file = null
        state.value = VaultState.None
    }

    private suspend fun change(transform: (VaultContents) -> VaultContents) {
        update(null, null, null, transform)
    }

    /**
     * Saves [transform]'s result; with [keyFrom], also takes that file's sealed vault key (a new master
     * password), and with [newVaultKey] (the vault key [keyFrom] seals, when it changed too) encrypts
     * with that key from now on. With [expect], only while this vault's master password is still that
     * file's. False, saving nothing, when it isn't, or when [keyFrom] (without [newVaultKey]) doesn't
     * open with this vault's key as it is now (its master password changed meanwhile).
     */
    private suspend fun update(
        keyFrom: VaultFile?,
        newVaultKey: ByteArray?,
        expect: VaultFile?,
        transform: (VaultContents) -> VaultContents,
    ): Boolean = mutex.withLock {
        val open = state.value as? VaultState.Open ?: throw VaultLockedException()
        // Passwords, 2FA codes and passkeys are always kept as separate entries, whatever the change.
        val shaped = transform(open.contents).let { c ->
            val items = c.items.flatMap(Item::separated)
            val ids = items.mapTo(HashSet()) { it.id }
            c.copy(items = items, totpOrder = c.totpOrder.filter { it in ids }.distinct())
        }
        if (shaped == open.contents && keyFrom == null) return@withLock true
        val next = shaped.copy(generation = maxOf(shaped.generation, open.contents.generation) + 1, writer = device, written = clock())
        val f = file ?: throw VaultLockedException()
        if (expect != null && !f.sameKeyAs(expect)) return@withLock false
        val adopting = keyFrom != null && keyFrom.vaultId == f.vaultId
        val vaultKey = (if (adopting && newVaultKey != null) newVaultKey.copyOf() else synchronized(keyLock) { key?.copyOf() })
            ?: throw VaultLockedException()
        val saved = try {
            // Only a master password around this very vault key is taken (never one sealing a key since replaced).
            if (adopting && newVaultKey == null && !opensWith(keyFrom!!, vaultKey)) return@withLock false
            val (sealed, named) = seal(if (adopting) f.withKey(keyFrom!!.kdf, keyFrom.salt, keyFrom.key) else f, vaultKey, next)
            write(sealed)
            // Locked meanwhile: it stays locked (and opens with the adopted password).
            if (adopting && newVaultKey != null) replaceKeyIfUnlocked(vaultKey)
            named
        } finally {
            vaultKey.fill(0)
        }
        // Locked while saving: the change is saved, but the items aren't shown any more.
        if (isUnlocked) state.value = VaultState.Open(saved, open.revision + 1)
        true
    }

    private fun opensWith(f: VaultFile, vaultKey: ByteArray): Boolean = try {
        decrypt(f, vaultKey)
        true
    } catch (e: BadKeyException) {
        false
    } catch (e: JSONException) {
        false
    }

    /** [contents] sealed with [vaultKey] into a file with [header]'s master password, which they name ([VaultFile.keyCheck]). */
    private fun seal(header: VaultFile, vaultKey: ByteArray, contents: VaultContents): Pair<VaultFile, VaultContents> {
        val named = contents.copy(keyCheck = header.keyCheck())
        val data = Aead.seal(vaultKey, ItemJson.write(named).toByteArray(Charsets.UTF_8), VaultFile.dataContext(header.vaultId))
        return header.withData(data) to named
    }

    /** What a backup file is, to this unlocked vault. */
    sealed interface FileCheck {
        /** Not a PassManager vault at all (or damaged beyond reading). */
        data object NotVault : FileCheck

        /** Written by a newer version of the app. */
        data object Newer : FileCheck

        /** Another vault's file. */
        data object OtherVault : FileCheck

        /** This vault's file, but it doesn't open with its key: damaged, or tampered with. */
        data object Damaged : FileCheck

        /**
         * This vault's file, sealed with another master password (changed on another phone, which also
         * gave the vault a new key), so it only opens with that password ([openWithPassword]). It may
         * also be damaged: only the password can tell.
         */
        data object NewPassword : FileCheck

        class Opened(val file: VaultFile, val contents: VaultContents) : FileCheck
    }

    /** Opens [bytes] (a backup of this vault) with this vault's own key. */
    fun inspect(bytes: ByteArray): FileCheck {
        val f = try {
            VaultFile.parse(bytes)
        } catch (e: NewerVaultException) {
            return FileCheck.Newer
        } catch (e: IOException) {
            return FileCheck.NotVault
        }
        if (f.vaultId != file?.vaultId) return FileCheck.OtherVault
        val own = vaultKey() ?: throw VaultLockedException()
        return try {
            FileCheck.Opened(f, decrypt(f, own))
        } catch (e: BadKeyException) {
            val mine = file
            if (mine != null && !f.sameKeyAs(mine)) FileCheck.NewPassword else FileCheck.Damaged
        } catch (e: JSONException) {
            FileCheck.Damaged
        } finally {
            own.fill(0)
        }
    }

    /** This phone's vault as it is now (unlocked), null while locked. */
    val contents: VaultContents? get() = (state.value as? VaultState.Open)?.contents

    /**
     * Applies a sync: [transform] gets this phone's vault as it is right now (so a change saved
     * meanwhile isn't lost). With [keyFrom] (a backup file of this vault whose master password changed
     * on another phone: proven with [keyMatches] or [openWithPassword], or a reset one naming itself
     * inside), takes its master password too, and its [newVaultKey] when the vault key changed with it.
     * With [expect], only while this phone's master password is still that file's. False, changing
     * nothing, when this phone's master password changed meanwhile.
     */
    suspend fun applySync(
        keyFrom: VaultFile? = null,
        newVaultKey: ByteArray? = null,
        expect: VaultFile? = null,
        transform: (VaultContents) -> VaultContents,
    ): Boolean = update(keyFrom, newVaultKey, expect, transform)

    /** Counts saves from at least [generation] on, so other phones don't take this vault for an old copy. */
    suspend fun raiseGeneration(generation: Long) {
        update(null, null, null) { it.copy(generation = maxOf(it.generation, generation)) }
    }

    /** This vault's file sealed with another master password, opened with it. */
    class Unsealed(val file: VaultFile, val vaultKey: ByteArray, val contents: VaultContents)

    sealed interface OtherOpen {
        class Opened(val unsealed: Unsealed) : OtherOpen

        data object WrongPassword : OtherOpen

        /** The password opens it, but what it holds doesn't: damaged, or tampered with. */
        data object Damaged : OtherOpen

        data object NotThisVault : OtherOpen
    }

    /** Opens [bytes] (this vault's file, with a master password set on another phone) with that [password]. */
    suspend fun openWithPassword(bytes: ByteArray, password: String): OtherOpen {
        val f = try {
            VaultFile.parse(bytes)
        } catch (e: IOException) {
            return OtherOpen.NotThisVault
        }
        if (f.vaultId != file?.vaultId) return OtherOpen.NotThisVault
        val key = try {
            openKey(f, password)
        } catch (e: BadKeyException) {
            return OtherOpen.WrongPassword
        }
        return try {
            OtherOpen.Opened(Unsealed(f, key, decrypt(f, key)))
        } catch (e: BadKeyException) {
            key.fill(0)
            OtherOpen.Damaged
        } catch (e: JSONException) {
            key.fill(0)
            OtherOpen.Damaged
        }
    }

    /** Whether [other] is sealed with exactly this vault's key (only the master password around it may differ). */
    fun sameVaultKey(other: ByteArray): Boolean {
        val own = vaultKey() ?: return false
        return try {
            own.contentEquals(other)
        } finally {
            own.fill(0)
        }
    }

    /**
     * Takes [bytes] (this vault's backup, saved by another phone) as this phone's vault file when it holds
     * exactly what this phone holds (entries, lists and master password alike), so phones in step stop
     * rewriting the shared file. False, changing nothing, otherwise.
     */
    suspend fun adoptIfSame(bytes: ByteArray): Boolean = mutex.withLock {
        val open = state.value as? VaultState.Open ?: return@withLock false
        val mine = file ?: return@withLock false
        val theirs = try {
            VaultFile.parse(bytes)
        } catch (e: IOException) {
            return@withLock false
        }
        if (theirs.vaultId != mine.vaultId || !theirs.sameKeyAs(mine)) return@withLock false
        val own = synchronized(keyLock) { key?.copyOf() } ?: return@withLock false
        val contents = try {
            decrypt(theirs, own)
        } catch (e: BadKeyException) {
            return@withLock false
        } catch (e: JSONException) {
            return@withLock false
        } finally {
            own.fill(0)
        }
        if (!VaultSync.sameContents(open.contents, contents)) return@withLock false
        write(theirs)
        if (isUnlocked) state.value = VaultState.Open(contents, open.revision + 1)
        true
    }

    /** Whether [password] opens [other] (this vault's file elsewhere) to this very vault key. */
    suspend fun keyMatches(other: VaultFile, password: String): Boolean {
        if (other.vaultId != file?.vaultId) return false
        val own = vaultKey() ?: return false
        return try {
            val theirs = openKey(other, password)
            try {
                theirs.contentEquals(own)
            } finally {
                theirs.fill(0)
            }
        } catch (e: BadKeyException) {
            false
        } finally {
            own.fill(0)
        }
    }

    /**
     * Puts back [bytes], this vault's file as it was (before a sync), master password included. False if
     * it's another vault's, or doesn't open with this vault's key.
     */
    suspend fun restoreSnapshot(bytes: ByteArray): Boolean = mutex.withLock {
        val open = state.value as? VaultState.Open ?: return@withLock false
        val f = try {
            VaultFile.parse(bytes)
        } catch (e: IOException) {
            return@withLock false
        }
        if (f.vaultId != file?.vaultId) return@withLock false
        val own = synchronized(keyLock) { key?.copyOf() } ?: return@withLock false
        val contents = try {
            decrypt(f, own)
        } catch (e: BadKeyException) {
            return@withLock false
        } catch (e: JSONException) {
            return@withLock false
        } finally {
            own.fill(0)
        }
        write(f)
        state.value = VaultState.Open(contents, open.revision + 1)
        true
    }

    private suspend fun open(f: VaultFile, vaultKey: ByteArray): UnlockResult {
        val contents = try {
            decrypt(f, vaultKey)
        } catch (e: BadKeyException) {
            vaultKey.fill(0)
            return UnlockResult.DAMAGED
        } catch (e: JSONException) {
            vaultKey.fill(0)
            return UnlockResult.DAMAGED
        }
        setKey(vaultKey)
        state.value = VaultState.Open(contents, 1)
        return UnlockResult.OK
    }

    /** Takes a copy of [vaultKey] as the vault key, unless the vault was locked meanwhile; whether it did. */
    private fun replaceKeyIfUnlocked(vaultKey: ByteArray): Boolean = synchronized(keyLock) {
        val current = key ?: return@synchronized false
        current.fill(0)
        key = vaultKey.copyOf()
        true
    }

    /** Opens [bytes] (this vault's file) with [vaultKey]; null if it doesn't. */
    fun openWithKey(bytes: ByteArray, vaultKey: ByteArray): VaultContents? {
        val f = try {
            VaultFile.parse(bytes)
        } catch (e: IOException) {
            return null
        }
        if (f.vaultId != file?.vaultId) return null
        return try {
            decrypt(f, vaultKey)
        } catch (e: BadKeyException) {
            null
        } catch (e: JSONException) {
            null
        }
    }

    private fun setKey(vaultKey: ByteArray) {
        synchronized(keyLock) {
            key?.fill(0)
            key = vaultKey
        }
    }

    /** @throws BadKeyException if [password] is wrong. */
    private suspend fun openKey(f: VaultFile, password: String): ByteArray {
        val master = withContext(cpu) { MasterKey.derive(password, f.salt, f.kdf) }
        try {
            return Aead.open(master, f.key, VaultFile.keyContext(f.vaultId))
        } finally {
            master.fill(0)
        }
    }

    private fun decrypt(f: VaultFile, vaultKey: ByteArray): VaultContents {
        val plain = Aead.open(vaultKey, f.data, VaultFile.dataContext(f.vaultId))
        try {
            return ItemJson.read(String(plain, Charsets.UTF_8))
        } finally {
            plain.fill(0)
        }
    }

    private suspend fun write(f: VaultFile) = withContext(io) {
        val bytes = f.toBytes()
        storeDir.mkdirs()
        val tmp = File(storeDir, "vault.json.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), storeFile.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: IOException) {
            tmp.delete()
            throw e
        }
        file = f
        writes.value++
    }

    companion object {
        const val TRASH_DAYS = 30
        private const val DAY = 24 * 60 * 60 * 1000L
    }
}
