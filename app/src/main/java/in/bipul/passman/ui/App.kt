package `in`.bipul.passman.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import `in`.bipul.passman.PassManagerApp
import `in`.bipul.passman.data.Preferences
import `in`.bipul.passman.ui.generator.GeneratorScreen
import `in`.bipul.passman.ui.health.HealthScreen
import `in`.bipul.passman.ui.lock.SetupScreen
import `in`.bipul.passman.ui.lock.UnlockScreen
import `in`.bipul.passman.ui.lock.UnreadableScreen
import `in`.bipul.passman.ui.settings.AboutScreen
import `in`.bipul.passman.ui.settings.BackupScreen
import `in`.bipul.passman.ui.settings.ChangePasswordScreen
import `in`.bipul.passman.ui.settings.PasskeysScreen
import `in`.bipul.passman.ui.settings.ResetPasswordScreen
import `in`.bipul.passman.ui.settings.SyncReviewScreen
import `in`.bipul.passman.ui.settings.TrashScreen
import `in`.bipul.passman.ui.theme.LocalDarkTheme
import `in`.bipul.passman.ui.theme.PassTheme
import `in`.bipul.passman.ui.vault.EditScreen
import `in`.bipul.passman.ui.vault.HomeScreen
import `in`.bipul.passman.ui.vault.ItemScreen
import `in`.bipul.passman.vault.VaultState

private enum class Phase { LOADING, SETUP, UNREADABLE, LOCKED, OPEN }

@Composable
fun PassManagerUi(app: PassManagerApp, onDarkTheme: (Boolean) -> Unit, onSecure: (Boolean) -> Unit) {
    val state by app.vault.states.collectAsState()
    val prefs by app.settings.values.collectAsState()
    LaunchedEffect(prefs.allowScreenshots) { onSecure(!prefs.allowScreenshots) }
    PassTheme(prefs) {
        val dark = LocalDarkTheme.current
        LaunchedEffect(dark) { onDarkTheme(dark) }
        LifecycleResumeEffect(Unit) {
            app.backup.check()
            onPauseOrDispose { }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val phase = when (state) {
                VaultState.Loading -> Phase.LOADING
                VaultState.None -> Phase.SETUP
                is VaultState.Unreadable -> Phase.UNREADABLE
                VaultState.Locked -> Phase.LOCKED
                is VaultState.Open -> Phase.OPEN
            }
            Crossfade(targetState = phase, animationSpec = tween(250), label = "phase") { p ->
                when (p) {
                    Phase.LOADING -> Box(Modifier.fillMaxSize())
                    Phase.SETUP -> SetupScreen()
                    Phase.UNREADABLE -> UnreadableScreen(newer = (state as? VaultState.Unreadable)?.newer == true)
                    Phase.LOCKED -> UnlockScreen(allowReset = true, onUnlocked = { withPassword -> app.unlocked(withPassword) })
                    Phase.OPEN -> (state as? VaultState.Open)?.let { OpenVault(app, it, prefs) } ?: Box(Modifier.fillMaxSize())
                }
            }
        }
    }
}

@Composable
private fun OpenVault(app: PassManagerApp, state: VaultState.Open, prefs: Preferences) {
    val nav = remember { Navigator() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val appState = remember { AppState(app, nav, snackbar, scope, context) }
    val holder = rememberSaveableStateHolder()
    BackHandler(enabled = nav.stack.size > 1) { nav.pop() }
    CompositionLocalProvider(LocalAppState provides appState) {
        AnimatedContent(
            targetState = nav.current,
            contentKey = { it.key },
            transitionSpec = {
                val forward = nav.forward
                (fadeIn(tween(220, delayMillis = 40)) + slideInHorizontally(tween(280)) { if (forward) it / 6 else -it / 6 }) togetherWith
                    (fadeOut(tween(160)) + slideOutHorizontally(tween(280)) { if (forward) -it / 6 else it / 6 })
            },
            label = "screen",
        ) { screen ->
            holder.SaveableStateProvider(screen.key) {
                when (screen) {
                    Screen.Home -> HomeScreen(state, prefs)
                    is Screen.Details -> ItemScreen(state.find(screen.id))
                    is Screen.Edit -> EditScreen(screen, state)
                    Screen.Trash -> TrashScreen(state)
                    Screen.Backup -> BackupScreen()
                    Screen.ChangePassword -> ChangePasswordScreen()
                    Screen.ResetPassword -> ResetPasswordScreen()
                    Screen.About -> AboutScreen()
                    Screen.Health -> HealthScreen(state)
                    Screen.Generator -> GeneratorScreen()
                    Screen.Passkeys -> PasskeysScreen(state)
                    Screen.SyncReview -> SyncReviewScreen()
                }
            }
        }
    }
}
