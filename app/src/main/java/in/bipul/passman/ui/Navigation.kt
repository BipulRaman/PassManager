package `in`.bipul.passman.ui

import android.content.Context
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import `in`.bipul.passman.PassManagerApp
import `in`.bipul.passman.R
import `in`.bipul.passman.vault.ItemType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The screens of the unlocked app. Nothing about them is saved with the activity: a locked vault starts over. */
sealed interface Screen {
    val key: String

    data object Home : Screen {
        override val key = "home"
    }

    data class Details(val id: String) : Screen {
        override val key get() = "item/$id"
    }

    /** [id] null: a new item of [type] (in [folder]). */
    data class Edit(val id: String?, val type: ItemType, val folder: String = "") : Screen {
        override val key get() = "edit/${id ?: ("new-" + type.key)}"
    }

    data object Trash : Screen {
        override val key = "trash"
    }

    data object Backup : Screen {
        override val key = "backup"
    }

    data object ChangePassword : Screen {
        override val key = "password"
    }

    /** A forgotten master password, reset with the screen lock and a fingerprint (from Change master password). */
    data object ResetPassword : Screen {
        override val key = "password-reset"
    }

    data object About : Screen {
        override val key = "about"
    }

    data object Health : Screen {
        override val key = "health"
    }

    /** The password and passphrase generator (from + New). */
    data object Generator : Screen {
        override val key = "generator"
    }

    /** Passkeys: the phone's passkey provider, copying to and from other apps, and the vault's passkeys. */
    data object Passkeys : Screen {
        override val key = "passkeys"
    }

    /** The backup file needs the user: changes from another phone to review, damage, another vault's file. */
    data object SyncReview : Screen {
        override val key = "sync-review"
    }
}

/**
 * The bottom bar. Passwords and passkeys (Vault), 2FA codes, cards and notes each have a tab of their
 * own and never share a list.
 */
enum class Tab { VAULT, AUTHENTICATOR, CARDS, NOTES, SETTINGS }

@Stable
class Navigator {
    val stack = mutableStateListOf<Screen>(Screen.Home)

    /** Whether the last move went deeper (slide in from the end) or back. */
    var forward by mutableStateOf(true)
        private set

    var tab by mutableStateOf(Tab.VAULT)

    val current: Screen get() = stack.last()

    fun push(screen: Screen) {
        forward = true
        stack.add(screen)
    }

    fun pop(): Boolean {
        if (stack.size <= 1) return false
        forward = false
        stack.removeAt(stack.lastIndex)
        return true
    }

    /** Swaps the current screen (a new item's editor becomes its page once saved). */
    fun replace(screen: Screen) {
        forward = true
        stack[stack.lastIndex] = screen
    }

    fun home(tab: Tab? = null) {
        forward = false
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        if (tab != null) this.tab = tab
    }
}

/** What every screen needs: the app's services, navigation and messages. */
@Stable
class AppState(
    val app: PassManagerApp,
    val nav: Navigator,
    val snackbar: SnackbarHostState,
    private val scope: CoroutineScope,
    private val context: Context,
) {
    val vault get() = app.vault
    val settings get() = app.settings

    fun launch(block: suspend CoroutineScope.() -> Unit) {
        scope.launch(block = block)
    }

    fun say(message: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(message)
        }
    }

    /** A message with Undo (moving to Trash…). */
    fun undoable(message: String, undo: suspend () -> Unit) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(message, actionLabel = context.getString(R.string.undo), withDismissAction = true, duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) undo()
        }
    }

    /** Copies [value]; [secret] values are hidden from clipboard previews and cleared after a while. */
    fun copy(what: String, value: String, secret: Boolean) {
        if (value.isEmpty()) return
        if (app.clipboard.copy("PassManager", value, secret)) say(context.getString(R.string.copied, what))
    }
}

val LocalAppState = staticCompositionLocalOf<AppState> { error("No AppState") }
