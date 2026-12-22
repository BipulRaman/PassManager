package `in`.bipul.passman.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
import `in`.bipul.passman.formats.ImportMerge
import `in`.bipul.passman.vault.Item
import `in`.bipul.passman.vault.UnlockResult
import `in`.bipul.passman.vault.Vault
import `in`.bipul.passman.vault.VaultContents
import `in`.bipul.passman.vault.VaultFile
import `in`.bipul.passman.vault.VaultLockedException
import `in`.bipul.passman.vault.VaultState
import `in`.bipul.passman.vault.VaultSync
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

enum class BackupProblem {
    /** The file couldn't be opened or written: its app is offline, or the permission is gone. */
    UNREACHABLE,

    /** The file holds something else, which is never overwritten. */
    NOT_A_BACKUP,

    /** The file is another vault's backup, which is never overwritten (this phone can join that vault). */
    OTHER_VAULT,

    /** The file changed outside this phone since it last synced: nothing is written until the user reviews it. */
    CHANGED,

    /** This vault's backup was changed outside this phone and no longer opens: damaged, or tampered with. */
    DAMAGED,

    /** A newer version of PassManager wrote the file; it's never overwritten by this one. */
    NEWER_APP,

    /**
     * The file was saved with a new master password (set on another phone): it opens only with that
     * password, and nothing is written over it until the user enters it (or keeps this phone's vault).
     */
    NEW_PASSWORD,

    /**
     * This phone has a new master password, but the other phone saved changes to the file before it
     * knew: they open only with the previous password, which the user enters to review them.
     */
    OLD_PASSWORD,
}

data class BackupState(
    /** The backup file (content://…); empty while automatic backup is off. */
    val uri: String = "",
    val name: String = "",
    /** The app the file is in ("Drive", "OneDrive"); empty for the phone's own storage. */
    val app: String = "",
    val lastSaved: Long = 0,
    val problem: BackupProblem? = null,
    val failedAt: Long = 0,
    /** When the last sync (or joining another vault) was applied; it can be undone while this is set. */
    val undoAt: Long = 0,
    /** When a changed or damaged backup file was replaced with this phone's vault; a copy of it is kept. */
    val replacedAt: Long = 0,
    /**
     * The phone whose reset master password this phone took while syncing (or "" for an unnamed one),
     * shown until the user has seen it; null when there's nothing to tell.
     */
    val passwordFrom: String? = null,
) {
    val on: Boolean get() = uri.isNotEmpty()
}

/**
 * What changed in the backup file outside this phone, for the user to review before anything is
 * synced. [keyChanged]: the file opens with a different master password (changed on the other phone).
 * [followsPassword]: the other phone reset the master password (keeping the vault key), which syncing
 * takes without asking. [writer] and [written] say which phone saved the file last, and when.
 */
class SyncReview internal constructor(
    val analysis: VaultSync.Analysis,
    val keyChanged: Boolean,
    val writer: String,
    val written: Long,
    internal val hash: String,
    internal val remote: Vault.FileCheck.Opened,
    internal val base: VaultContents?,
    /** The other phone's new vault key (its master password change gave the vault a new one), already proven. */
    internal val newVaultKey: ByteArray? = null,
    val followsPassword: Boolean = false,
) {
    /** The master password was already typed to open the file: nothing more to ask before syncing. */
    val passwordGiven: Boolean get() = newVaultKey != null
}

enum class SyncResult { DONE, WRONG_PASSWORD, FILE_CHANGED, FAILED }

/**
 * Automatic backup, and syncing phones through it: the encrypted vault file, copied into one file the
 * user picked (in Google Drive, OneDrive or on the phone) a few seconds after every change. The file's
 * own app (Drive, OneDrive) uploads it and brings other phones' copies down, so PassManager itself
 * never goes online.
 *
 * Guardrails, so a backup is never lost or silently overwritten:
 * - The SHA-256 of the file this phone last wrote or synced is kept, with a copy of that file (the base).
 *   The file is only written over when it's still exactly that file (or empty, or identical).
 * - A file changed elsewhere is opened with the vault key (AES-GCM: damage or tampering won't open)
 *   and compared three ways (base, this phone, file). Only this phone's own changes are written without
 *   asking; anything from the other phone waits for the user's review ([reviews]).
 * - Applying a sync keeps a copy of this phone's vault first (Undo last sync); replacing a changed or
 *   damaged file keeps a copy of it. A new master password from the other phone is only taken once
 *   the user types it and it opens to this same vault key, except a reset one (the vault key stayed,
 *   just opened the file, and names that password inside, which only the vault key can do): that's
 *   taken from a file newer than the last synced one, when the password is newer than this phone's
 *   (counted inside, so an older password put back is never followed) and this phone's own is still
 *   the one it last synced.
 * - Every write is read back and compared; the file is checked again right before a sync is written.
 * - Never overwritten: other files, other vaults' backups, files from newer app versions, and (while
 *   the vault is locked, so nothing can be compared) a file changed elsewhere.
 */
class AutoBackup(
    private val context: Context,
    private val vault: Vault,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** This phone's private sync files (kept out of Android's backups). */
    private val syncDir: File = File(context.noBackupFilesDir, "sync"),
) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val mutex = Mutex()
    private val state = MutableStateFlow(read())
    val states: StateFlow<BackupState> = state.asStateFlow()
    val current: BackupState get() = state.value
    private val review = MutableStateFlow<SyncReview?>(null)

    /** Changes from another phone waiting for the user (only while unlocked). */
    val reviews: StateFlow<SyncReview?> = review.asStateFlow()
    private var started = false
    private var lastCheck = 0L

    private val baseFile get() = File(syncDir, "base.json")
    private val snapshotFile get() = File(syncDir, "before-sync.json")
    private val replacedFile get() = File(syncDir, "replaced-backup.json")

    /** From now on, backs up a few seconds after every change to the vault. */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        scope.launch {
            vault.saves.drop(1).debounce(DELAY).collect { backUp() }
        }
        // What's waiting for review holds decrypted entries: dropped as soon as the vault locks.
        scope.launch {
            vault.states.collect { if (it !is VaultState.Open) dropReview() }
        }
    }

    /** Back in the app, or just unlocked: looks at the file again (changes from another phone, a failed backup). */
    fun check(force: Boolean = false) {
        val s = state.value
        if (!s.on) return
        val now = clock()
        if (!force && now - lastCheck < CHECK_EVERY && s.problem == null) return
        lastCheck = now
        scope.launch { backUp() }
    }

    /** Backs up to [uri] from now on (a file just created, or picked). False if the app can't keep writing to it. */
    fun turnOn(uri: Uri): Boolean {
        try {
            resolver.takePersistableUriPermission(uri, READ_WRITE)
        } catch (e: SecurityException) {
            return false
        }
        val previous = state.value.uri
        if (previous.isNotEmpty() && previous != uri.toString()) release(previous)
        if (previous != uri.toString()) forgetBase()
        save(state.value.copy(uri = uri.toString(), name = displayName(uri), app = appName(uri), lastSaved = 0, problem = null, failedAt = 0))
        scope.launch { backUp() }
        return true
    }

    fun turnOff() {
        val uri = state.value.uri
        forgetBase()
        save(state.value.copy(uri = "", name = "", app = "", lastSaved = 0, problem = null, failedAt = 0))
        if (uri.isNotEmpty()) release(uri)
    }

    /** Backs up now (or finds changes to review); false if nothing was written. */
    suspend fun backUp(): Boolean = mutex.withLock { sync() }

    private suspend fun sync(): Boolean {
        val s = state.value
        if (!s.on) return false
        val local = vault.fileBytes() ?: return false
        dropStaleUndo(local)
        return guarded(s) { uri ->
            val existing = read(uri)
            val lastHash = prefs.getString(LAST_HASH, null)
            when {
                existing.isEmpty() -> publish(s, uri, local)
                existing.contentEquals(local) -> {
                    remember(local)
                    succeeded(s)
                }
                lastHash != null && sha256(existing) == lastHash ->
                    // Still the file this phone last wrote, and still this vault's (it may have just left a joined one).
                    if (parseOrNull(existing)?.vaultId == vault.vaultId) publish(s, uri, local) else failed(s, BackupProblem.OTHER_VAULT)
                else -> changedElsewhere(s, uri, existing, local, lastHash != null)
            }
        }
    }

    /** The file isn't the one this phone last wrote: work out what changed, and write only if nothing needs the user. */
    private suspend fun changedElsewhere(s: BackupState, uri: Uri, existing: ByteArray, local: ByteArray, hadBase: Boolean): Boolean {
        // Locked: nothing can be compared, so nothing is written; it's looked at again after unlocking.
        if (!vault.isUnlocked) return failed(s, BackupProblem.CHANGED)
        val check = try {
            vault.inspect(existing)
        } catch (e: VaultLockedException) {
            return failed(s, BackupProblem.CHANGED)
        }
        return when (check) {
            Vault.FileCheck.NotVault -> failed(s, if (hadBase) BackupProblem.DAMAGED else BackupProblem.NOT_A_BACKUP)
            Vault.FileCheck.Newer -> failed(s, BackupProblem.NEWER_APP)
            Vault.FileCheck.OtherVault -> failed(s, BackupProblem.OTHER_VAULT)
            Vault.FileCheck.Damaged -> failed(s, BackupProblem.DAMAGED)
            Vault.FileCheck.NewPassword -> {
                dropReview()
                // Still sealed as when this phone last synced: the new password is this phone's own.
                val lastHeader = readBase()?.let(::parseOrNull)
                val ownChange = lastHeader != null && parseOrNull(existing)?.sameKeyAs(lastHeader) == true
                failed(s, if (ownChange) BackupProblem.OLD_PASSWORD else BackupProblem.NEW_PASSWORD)
            }
            is Vault.FileCheck.Opened -> {
                val mine = vault.contents ?: return failed(s, BackupProblem.CHANGED)
                val baseBytes = readBase()
                val base = baseBytes?.let { (vault.inspect(it) as? Vault.FileCheck.Opened)?.contents }
                val baseFile = baseBytes?.let(::parseOrNull)
                val localFile = parseOrNull(local) ?: return failed(s, BackupProblem.UNREACHABLE)
                val analysis = VaultSync.analyze(base, mine, check.contents)
                val keyChanged = !check.file.sameKeyAs(localFile) && (baseFile == null || !check.file.sameKeyAs(baseFile))
                // A master password reset on the other phone (the vault key stayed: it just opened the file, and
                // names that password inside), newer than this phone's, saved since this phone last synced, while
                // this phone still has the password it synced: taken as it is.
                val followsPassword = keyChanged && check.contents.keyCheck == check.file.keyCheck() &&
                    check.contents.passwordVersion > mine.passwordVersion &&
                    base != null && baseFile != null && localFile.sameKeyAs(baseFile) && check.contents.generation > base.generation
                if (!analysis.needsReview && (!keyChanged || followsPassword)) {
                    dropReview()
                    if (followsPassword) {
                        val followed = try {
                            vault.applySync(check.file, expect = baseFile) { it.copy(passwordVersion = maxOf(it.passwordVersion, check.contents.passwordVersion)) }
                        } catch (e: VaultLockedException) {
                            false
                        }
                        // Locked, or this phone's own master password changed meanwhile: the next sync looks again.
                        if (!followed) return failed(s, BackupProblem.CHANGED)
                        save(state.value.copy(passwordFrom = check.contents.writer))
                    }
                    if (vault.adoptIfSame(existing)) {
                        // Already in step (the other phone saved the same vault): nothing to write, so phones settle.
                        remember(existing)
                        succeeded(s)
                    } else {
                        // Only this phone's own changes: the file gets them, saved as the newest version.
                        vault.raiseGeneration(check.contents.generation)
                        publish(s, uri, vault.fileBytes() ?: return false)
                    }
                } else {
                    dropReview()
                    review.value = SyncReview(
                        analysis,
                        keyChanged && !followsPassword,
                        check.contents.writer,
                        check.contents.written,
                        sha256(existing),
                        check,
                        base,
                        followsPassword = followsPassword,
                    )
                    failed(s, BackupProblem.CHANGED)
                }
            }
        }
    }

    /**
     * Applies the reviewed changes: [choices] settles entries changed on both phones; [adoptKey] takes the
     * other phone's new master password, which [password] must open to this same vault (a reset one,
     * [SyncReview.followsPassword], is always taken).
     */
    suspend fun applySync(choices: Map<String, VaultSync.Side>, adoptKey: Boolean, password: String?): SyncResult = mutex.withLock {
        val pending = review.value ?: return@withLock SyncResult.FAILED
        val s = state.value
        if (!s.on) return@withLock SyncResult.FAILED
        var result = SyncResult.FAILED
        guarded(s) { uri ->
            val existing = read(uri)
            if (sha256(existing) != pending.hash) {
                // Changed again since the review: look again rather than apply what the user didn't see.
                dropReview()
                sync()
                result = SyncResult.FILE_CHANGED
                return@guarded false
            }
            val takeKey = pending.keyChanged && adoptKey
            val before = vault.fileBytes() ?: return@guarded false
            val beforeHeader = parseOrNull(before)
            // A new vault key was already proven with the password that opened the file.
            if (takeKey && pending.newVaultKey == null && (password.isNullOrEmpty() || !vault.keyMatches(pending.remote.file, password))) {
                result = SyncResult.WRONG_PASSWORD
                return@guarded false
            }
            // A reset password from the other phone, unless this phone set one of its own since the review.
            val syncedHeader = readBase()?.let(::parseOrNull)
            val followPassword = pending.followsPassword && syncedHeader != null && beforeHeader?.sameKeyAs(syncedHeader) == true
            val adopt = takeKey || followPassword
            // A copy of the key: locking meanwhile wipes the review's own, never the one being used.
            val newKey = if (takeKey) pending.newVaultKey?.copyOf() else null
            val applied = try {
                // Merged with the vault as it is when saving, so nothing saved meanwhile is lost.
                vault.applySync(if (adopt) pending.remote.file else null, newKey, expect = if (adopt) beforeHeader else null) { current ->
                    val merged = VaultSync.merge(pending.base, current, pending.remote.contents, choices)
                    if (adopt) merged.copy(passwordVersion = maxOf(merged.passwordVersion, pending.remote.contents.passwordVersion)) else merged
                }
            } finally {
                newKey?.fill(0)
            }
            if (!applied) {
                // This phone's master password changed meanwhile: look again rather than mix the two.
                dropReview()
                sync()
                result = SyncResult.FILE_CHANGED
                return@guarded false
            }
            dropReview()
            val adopted = vault.adoptIfSame(existing)
            // Kept whatever happens to the file next: this phone's vault has already changed.
            keepSnapshot(before)
            val ok = if (adopted) {
                // Took everything from the file and added nothing: the file already is the result.
                remember(existing)
                succeeded(s)
            } else {
                publish(s, uri, vault.fileBytes() ?: return@guarded false)
            }
            if (ok) result = SyncResult.DONE
            ok
        }
        result
    }

    /** Replaces a changed or damaged backup file with this phone's vault, keeping a copy of the file first. */
    suspend fun keepThisPhone(): Boolean = mutex.withLock {
        val s = state.value
        if (!s.on || s.problem !in REPLACEABLE) return@withLock false
        val pending = review.value
        guarded(s) { uri ->
            val existing = read(uri)
            if (pending != null && sha256(existing) != pending.hash) {
                dropReview()
                return@guarded sync()
            }
            if (pending == null) {
                // Replacing a damaged file: only if it still doesn't open (the other phone may have fixed it since).
                val stillDamaged = existing.isEmpty() || when (vault.inspect(existing)) {
                    Vault.FileCheck.NotVault, Vault.FileCheck.Damaged, Vault.FileCheck.NewPassword -> true
                    else -> false
                }
                if (!stillDamaged) return@guarded sync()
            }
            keepReplaced(existing)
            // Saved as the newest version, so the other phone doesn't take it for an old copy.
            pending?.let { vault.raiseGeneration(it.remote.contents.generation) }
            dropReview()
            publish(s, uri, vault.fileBytes() ?: return@guarded false)
        }
    }

    /**
     * Joins the vault whose backup is the chosen file (made on another phone), which [password] opens:
     * this phone's entries are added to it, and a copy of this phone's own vault is kept (Undo).
     * Fingerprint unlock must be set up again afterwards: the vault key is that vault's.
     */
    suspend fun join(password: String): UnlockResult = mutex.withLock {
        val s = state.value
        if (!s.on) return@withLock UnlockResult.NOT_VAULT
        val mine = vault.contents ?: return@withLock UnlockResult.DAMAGED
        val before = vault.fileBytes() ?: return@withLock UnlockResult.DAMAGED
        val existing = try {
            withContext(Dispatchers.IO) { read(s.uri.toUri()) }
        } catch (e: IOException) {
            failed(s, BackupProblem.UNREACHABLE)
            return@withLock UnlockResult.NOT_VAULT
        } catch (e: SecurityException) {
            failed(s, BackupProblem.UNREACHABLE)
            return@withLock UnlockResult.NOT_VAULT
        }
        // This phone's own vault is kept before anything replaces it (it opens with its old master password).
        val pendingSnapshot = File(syncDir, "before-join.json")
        try {
            writeAtomically(pendingSnapshot, before)
        } catch (e: IOException) {
            return@withLock UnlockResult.DAMAGED
        }
        val result = vault.restoreBackup(existing, password)
        if (result != UnlockResult.OK) {
            pendingSnapshot.delete()
            return@withLock result
        }
        if (!pendingSnapshot.renameTo(snapshotFile)) {
            snapshotFile.delete()
            pendingSnapshot.renameTo(snapshotFile)
        }
        save(state.value.copy(undoAt = clock()))
        try {
            val joined = vault.contents ?: return@withLock UnlockResult.OK
            val plan = ImportMerge.plan(mine.items, joined.items)
            if (plan.changes > 0) vault.applyImport(plan.added, plan.updated)
            for (target in mine.neverSave - joined.neverSave) vault.setNeverSave(target, true)
            // The file as joined is where syncing starts from: what this phone added goes out as its own changes.
            remember(existing)
            bindUndo()
            sync()
        } catch (e: IOException) {
            // Joined; this phone's entries are still in the kept copy (Undo), and the next backup tries again.
        } catch (e: VaultLockedException) {
            // Locked meanwhile: the next unlock carries on.
        }
        UnlockResult.OK
    }

    /**
     * Opens a backup file sealed with another master password, and shows what changed for review like
     * any other change from the other phone: with [BackupProblem.NEW_PASSWORD], [password] is the other
     * phone's new one (which this phone may then adopt); with [BackupProblem.OLD_PASSWORD], it's this
     * phone's previous one, and syncing saves the other phone's changes with this phone's new password.
     */
    suspend fun openChanged(password: String): UnlockResult = mutex.withLock {
        val s = state.value
        if (!s.on || (s.problem != BackupProblem.NEW_PASSWORD && s.problem != BackupProblem.OLD_PASSWORD)) return@withLock UnlockResult.NOT_VAULT
        val previous = s.problem == BackupProblem.OLD_PASSWORD
        var result = UnlockResult.NOT_VAULT
        guarded(s) { uri ->
            val existing = read(uri)
            when (val opened = vault.openWithPassword(existing, password)) {
                Vault.OtherOpen.WrongPassword -> result = UnlockResult.WRONG_PASSWORD
                Vault.OtherOpen.NotThisVault -> sync()
                Vault.OtherOpen.Damaged -> {
                    failed(s, BackupProblem.DAMAGED)
                    result = UnlockResult.DAMAGED
                }
                is Vault.OtherOpen.Opened -> {
                    val u = opened.unsealed
                    val mine = vault.contents ?: return@guarded false
                    val baseBytes = readBase()
                    // The base copy was saved with this phone's key at the time: its previous one, or the current.
                    val base = baseBytes?.let { b -> vault.openWithKey(b, u.vaultKey) ?: (vault.inspect(b) as? Vault.FileCheck.Opened)?.contents }
                    val sameKey = vault.sameVaultKey(u.vaultKey)
                    // This phone's previous key is never adopted: its new password stays.
                    val newKey = if (sameKey || previous) null else u.vaultKey
                    if (newKey == null) u.vaultKey.fill(0)
                    dropReview()
                    review.value = SyncReview(
                        VaultSync.analyze(base, mine, u.contents),
                        keyChanged = !previous,
                        writer = u.contents.writer,
                        written = u.contents.written,
                        hash = sha256(existing),
                        remote = Vault.FileCheck.Opened(u.file, u.contents),
                        base = base,
                        newVaultKey = newKey,
                    )
                    failed(s, BackupProblem.CHANGED)
                    result = UnlockResult.OK
                }
            }
            false
        }
        result
    }

    /** Drops what's waiting for review, wiping any vault key it held. */
    private fun dropReview() {
        review.value?.newVaultKey?.fill(0)
        review.value = null
    }

    /** Whether undoing needs the master password of this phone's previous vault (after joining another one, or a new master password). */
    fun undoNeedsPassword(): Boolean {
        val snapshot = readOrNull(snapshotFile) ?: return false
        if (parseOrNull(snapshot)?.vaultId != vault.vaultId) return true
        return try {
            vault.inspect(snapshot) !is Vault.FileCheck.Opened
        } catch (e: VaultLockedException) {
            true
        }
    }

    /** Puts this phone's vault back as it was before the last sync (or before joining another vault). */
    suspend fun undoLastSync(password: String?): UnlockResult = mutex.withLock {
        val snapshot = readOrNull(snapshotFile) ?: return@withLock UnlockResult.NOT_VAULT
        // Only while this phone's vault is exactly as the sync left it: later edits (or a new master
        // password) would otherwise be lost without a word.
        if (!undoStillValid(vault.fileBytes())) {
            dropUndo()
            return@withLock UnlockResult.NOT_VAULT
        }
        val newest = vault.contents?.generation ?: 0
        val vaultBefore = vault.vaultId
        val result = when {
            vault.restoreSnapshot(snapshot) -> UnlockResult.OK
            password.isNullOrEmpty() -> UnlockResult.WRONG_PASSWORD
            else -> vault.restoreBackup(snapshot, password)
        }
        if (result != UnlockResult.OK) return@withLock result
        // Back to this phone's own vault (after joining another): the backup file is that other vault's now.
        if (vault.vaultId != vaultBefore) forgetBase()
        // Newer than anything synced so far, so the other phone sees the undo as changes, not as an old copy.
        try {
            vault.raiseGeneration(newest)
        } catch (e: VaultLockedException) {
            // Locked meanwhile: it's raised with the next change.
        }
        dropUndo()
        dropReview()
        sync()
        UnlockResult.OK
    }

    /** The entries in the backup file this phone replaced, if it opens with this vault's key (to import back). */
    fun replacedEntries(): List<Item>? {
        val bytes = readOrNull(replacedFile) ?: return null
        val opened = try {
            vault.inspect(bytes) as? Vault.FileCheck.Opened
        } catch (e: VaultLockedException) {
            null
        }
        return opened?.contents?.items?.filter { !it.inTrash }
    }

    fun discardReplaced() {
        replacedFile.delete()
        save(state.value.copy(replacedAt = 0))
    }

    /** The user has seen that this phone took the other phone's reset master password. */
    fun passwordNoticeSeen() {
        if (state.value.passwordFrom != null) save(state.value.copy(passwordFrom = null))
    }

    /** Runs [block] on the file, turning the ways a document can fail into [BackupProblem.UNREACHABLE]. */
    private suspend fun guarded(s: BackupState, block: suspend (Uri) -> Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            block(s.uri.toUri())
        } catch (e: IOException) {
            failed(s, BackupProblem.UNREACHABLE)
        } catch (e: SecurityException) {
            failed(s, BackupProblem.UNREACHABLE)
        } catch (e: IllegalArgumentException) {
            failed(s, BackupProblem.UNREACHABLE)
        } catch (e: IllegalStateException) {
            failed(s, BackupProblem.UNREACHABLE)
        }
    }

    /** Writes [bytes] to the file, reads them back to be sure, and remembers them as the last synced file. */
    private fun publish(s: BackupState, uri: Uri, bytes: ByteArray): Boolean {
        overwrite(uri).use { it.write(bytes) }
        if (!read(uri).contentEquals(bytes)) throw IOException("The backup file didn't keep what was written")
        remember(bytes)
        return succeeded(s)
    }

    private fun succeeded(s: BackupState): Boolean {
        if (state.value.uri == s.uri) save(state.value.copy(lastSaved = clock(), problem = null, failedAt = 0))
        return true
    }

    private fun failed(s: BackupState, problem: BackupProblem): Boolean {
        if (state.value.uri == s.uri) save(state.value.copy(problem = problem, failedAt = clock()))
        return false
    }

    /** [bytes] are the file as this phone last wrote or synced it: its fingerprint, and a copy to compare with. */
    private fun remember(bytes: ByteArray) {
        writeAtomically(baseFile, bytes)
        prefs.edit { putString(LAST_HASH, sha256(bytes)) }
    }

    private fun forgetBase() {
        baseFile.delete()
        prefs.edit { remove(LAST_HASH) }
        dropReview()
    }

    private fun readBase(): ByteArray? {
        val bytes = readOrNull(baseFile) ?: return null
        // The copy must still be what the fingerprint says, or it isn't trusted as the base.
        return bytes.takeIf { sha256(it) == prefs.getString(LAST_HASH, null) }
    }

    /** Keeps [bytes], this phone's vault before a sync, for Undo; valid while the vault stays as the sync left it. */
    private fun keepSnapshot(bytes: ByteArray?) {
        if (bytes == null) return
        writeAtomically(snapshotFile, bytes)
        save(state.value.copy(undoAt = clock()))
        bindUndo()
    }

    private fun bindUndo() {
        vault.fileBytes()?.let { prefs.edit { putString(UNDO_HASH, sha256(it)) } }
    }

    private fun undoStillValid(local: ByteArray?): Boolean =
        local != null && snapshotFile.exists() && prefs.getString(UNDO_HASH, null) == sha256(local)

    /** Undo is offered only right after a sync: once this phone's vault changes, the copy goes. */
    private fun dropStaleUndo(local: ByteArray) {
        if (state.value.undoAt > 0 && !undoStillValid(local)) dropUndo()
    }

    private fun dropUndo() {
        snapshotFile.delete()
        prefs.edit { remove(UNDO_HASH) }
        if (state.value.undoAt != 0L) save(state.value.copy(undoAt = 0))
    }

    private fun keepReplaced(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        writeAtomically(replacedFile, bytes)
        save(state.value.copy(replacedAt = clock()))
    }

    private fun writeAtomically(target: File, bytes: ByteArray) {
        syncDir.mkdirs()
        val tmp = File(syncDir, target.name + ".tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Couldn't save " + target.name)
        }
    }

    private fun readOrNull(f: File): ByteArray? = try {
        if (f.exists()) f.readBytes() else null
    } catch (e: IOException) {
        null
    }

    private fun parseOrNull(bytes: ByteArray): VaultFile? = try {
        VaultFile.parse(bytes)
    } catch (e: IOException) {
        null
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun read(uri: Uri): ByteArray {
        val input = resolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        return input.use(::readLimited)
    }

    private fun readLimited(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            // A vault is far smaller; anything bigger is something else, and isn't read further.
            if (out.size() > MAX_FILE) return byteArrayOf(0)
        }
        return out.toByteArray()
    }

    /** "wt" empties the old file first; providers that only take "w" replace the whole file with it. */
    private fun overwrite(uri: Uri): OutputStream {
        val truncating = try {
            resolver.openOutputStream(uri, "wt")
        } catch (e: FileNotFoundException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        } catch (e: UnsupportedOperationException) {
            null
        }
        return truncating ?: resolver.openOutputStream(uri, "w") ?: throw FileNotFoundException(uri.toString())
    }

    private fun displayName(uri: Uri): String {
        val name = try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: SecurityException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
        return name?.takeIf { it.isNotBlank() } ?: VaultFile.FILE_NAME
    }

    /** The app the file is in, as Android names it ("Drive"); empty for the phone's own storage. */
    private fun appName(uri: Uri): String {
        val authority = uri.authority ?: return ""
        if (authority in ON_THE_PHONE) return ""
        val pm = context.packageManager
        return try {
            pm.resolveContentProvider(authority, 0)?.applicationInfo?.loadLabel(pm)?.toString().orEmpty()
        } catch (e: RuntimeException) {
            ""
        }
    }

    private fun release(uri: String) {
        try {
            resolver.releasePersistableUriPermission(uri.toUri(), READ_WRITE)
        } catch (e: SecurityException) {
            // Already gone.
        }
    }

    private fun read(): BackupState = BackupState(
        uri = prefs.getString(URI, null).orEmpty(),
        name = prefs.getString(NAME, null).orEmpty(),
        app = prefs.getString(APP, null).orEmpty(),
        lastSaved = prefs.getLong(LAST_SAVED, 0),
        problem = BackupProblem.entries.firstOrNull { it.name == prefs.getString(PROBLEM, null) },
        failedAt = prefs.getLong(FAILED_AT, 0),
        undoAt = prefs.getLong(UNDO_AT, 0),
        replacedAt = prefs.getLong(REPLACED_AT, 0),
        passwordFrom = prefs.getString(PASSWORD_FROM, null),
    )

    private fun save(s: BackupState) {
        prefs.edit {
            putString(URI, s.uri)
            putString(NAME, s.name)
            putString(APP, s.app)
            putLong(LAST_SAVED, s.lastSaved)
            putString(PROBLEM, s.problem?.name)
            putLong(FAILED_AT, s.failedAt)
            putLong(UNDO_AT, s.undoAt)
            putLong(REPLACED_AT, s.replacedAt)
            if (s.passwordFrom == null) remove(PASSWORD_FROM) else putString(PASSWORD_FROM, s.passwordFrom)
        }
        state.value = s
    }

    companion object {
        /** How long to wait after a change for more of them. */
        const val DELAY = 3_000L
        private const val MAX_FILE = 16 * 1024 * 1024
        private const val READ_WRITE = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val ON_THE_PHONE = setOf("com.android.externalstorage.documents", "com.android.providers.downloads.documents")

        private const val URI = "uri"
        private const val NAME = "name"
        private const val APP = "app"
        private const val LAST_SAVED = "last_saved"
        private const val PROBLEM = "problem"
        private const val FAILED_AT = "failed_at"
        private const val UNDO_AT = "undo_at"
        private const val REPLACED_AT = "replaced_at"
        private const val PASSWORD_FROM = "password_from"
        private const val LAST_HASH = "last_hash"
        private const val UNDO_HASH = "undo_hash"

        /** Problems where the backup file may be replaced with this phone's vault (a copy of it is kept). */
        private val REPLACEABLE = setOf(BackupProblem.CHANGED, BackupProblem.DAMAGED, BackupProblem.NEW_PASSWORD, BackupProblem.OLD_PASSWORD)

        /** How often coming back to the app looks at the file again. */
        private const val CHECK_EVERY = 15_000L
    }
}
