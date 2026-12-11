package `in`.bipul.passman.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.edit
import androidx.core.net.toUri
import `in`.bipul.passman.vault.NewerVaultException
import `in`.bipul.passman.vault.Vault
import `in`.bipul.passman.vault.VaultFile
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
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

enum class BackupProblem {
    /** The file couldn't be opened or written: its app is offline, or the permission is gone. */
    UNREACHABLE,

    /** The file holds something else, which is never overwritten. */
    NOT_A_BACKUP,

    /** The file is another vault's backup, which is never overwritten. */
    OTHER_VAULT,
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
) {
    val on: Boolean get() = uri.isNotEmpty()
}

/**
 * Automatic backup: the encrypted vault file, copied into one file the user picked (in Google Drive,
 * OneDrive or on the phone) a few seconds after every change. The file's own app (Drive, OneDrive)
 * uploads it, so PassManager itself never goes online. The copy opens with the master password, on
 * this phone or a new one (Restore from backup).
 */
class AutoBackup(
    private val context: Context,
    private val vault: Vault,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val resolver: ContentResolver get() = context.contentResolver
    private val mutex = Mutex()
    private val state = MutableStateFlow(read())
    val states: StateFlow<BackupState> = state.asStateFlow()
    val current: BackupState get() = state.value
    private var started = false

    /** From now on, backs up a few seconds after every change to the vault. */
    @OptIn(FlowPreview::class)
    fun start() {
        if (started) return
        started = true
        scope.launch {
            vault.saves.drop(1).debounce(DELAY).collect { backUp() }
        }
    }

    /** Back in the app: tries again if the last backup failed. */
    fun retryIfFailed() {
        val s = state.value
        if (s.on && s.problem == BackupProblem.UNREACHABLE) scope.launch { backUp() }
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
        save(BackupState(uri = uri.toString(), name = displayName(uri), app = appName(uri)))
        scope.launch { backUp() }
        return true
    }

    fun turnOff() {
        val uri = state.value.uri
        save(BackupState())
        if (uri.isNotEmpty()) release(uri)
    }

    /** Backs up now; false if it failed. */
    suspend fun backUp(): Boolean = mutex.withLock {
        val s = state.value
        if (!s.on) return@withLock false
        val bytes = vault.fileBytes() ?: return@withLock false
        withContext(Dispatchers.IO) {
            val uri = s.uri.toUri()
            try {
                val existing = read(uri)
                if (existing.isNotEmpty()) {
                    val file = try {
                        VaultFile.parse(existing)
                    } catch (e: NewerVaultException) {
                        return@withContext failed(s, BackupProblem.NOT_A_BACKUP)
                    } catch (e: IOException) {
                        return@withContext failed(s, BackupProblem.NOT_A_BACKUP)
                    }
                    if (file.vaultId != vault.vaultId) return@withContext failed(s, BackupProblem.OTHER_VAULT)
                }
                if (!existing.contentEquals(bytes)) overwrite(uri).use { it.write(bytes) }
                if (state.value.uri == s.uri) save(state.value.copy(lastSaved = clock(), problem = null, failedAt = 0))
                true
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
    }

    private fun failed(s: BackupState, problem: BackupProblem): Boolean {
        if (state.value.uri == s.uri) save(state.value.copy(problem = problem, failedAt = clock()))
        return false
    }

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
    )

    private fun save(s: BackupState) {
        prefs.edit {
            putString(URI, s.uri)
            putString(NAME, s.name)
            putString(APP, s.app)
            putLong(LAST_SAVED, s.lastSaved)
            putString(PROBLEM, s.problem?.name)
            putLong(FAILED_AT, s.failedAt)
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
    }
}
