package app.zipt.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.zipt.core.ThemeMode
import app.zipt.ui.components.ZiptLogo
import app.zipt.ui.screens.AboutScreen
import app.zipt.ui.screens.ArchiveScreen
import app.zipt.ui.screens.CompressScreen
import app.zipt.ui.screens.CrashDialog
import app.zipt.ui.screens.HomeScreen
import app.zipt.ui.screens.JobDialog
import app.zipt.ui.screens.OpeningDialog
import app.zipt.ui.screens.PasswordDialog
import app.zipt.ui.screens.ResultDialog
import app.zipt.ui.screens.SettingsScreen
import app.zipt.ui.theme.ZiptTheme

private class Destination(val screen: Screen, val label: String, val icon: ImageVector)

private val destinations = listOf(
    Destination(Screen.HOME, "Início", Icons.Rounded.Home),
    Destination(Screen.COMPRESS, "Compactar", Icons.Rounded.Archive),
    Destination(Screen.SETTINGS, "Ajustes", Icons.Rounded.Settings),
    Destination(Screen.ABOUT, "Sobre", Icons.Rounded.Info),
)

@Composable
fun ZiptApp(state: AppState) {
    val settings by state.settingsStore.settings.collectAsState()
    val dark = when (settings.theme) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    ZiptTheme(dark) {
        BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
            val compact = maxWidth < 640.dp
            val wide = maxWidth >= 1000.dp
            Scaffold(
                containerColor = MaterialTheme.colorScheme.background,
                contentWindowInsets = WindowInsets.safeDrawing,
                snackbarHost = { SnackbarHost(state.snackbar) },
                bottomBar = {
                    if (compact && state.archive == null) {
                        NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                            destinations.forEach { d ->
                                NavigationBarItem(
                                    selected = state.screen == d.screen,
                                    onClick = { state.screen = d.screen },
                                    icon = { Icon(d.icon, null) },
                                    label = { Text(d.label) },
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                Row(Modifier.fillMaxSize().padding(padding)) {
                    if (!compact) {
                        NavigationRail(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            header = {
                                Spacer(Modifier.height(12.dp))
                                ZiptLogo(state.logo, 52.dp)
                                Spacer(Modifier.height(16.dp))
                            },
                        ) {
                            destinations.forEach { d ->
                                NavigationRailItem(
                                    selected = state.archive == null && state.screen == d.screen,
                                    onClick = {
                                        state.closeArchive()
                                        state.screen = d.screen
                                    },
                                    icon = { Icon(d.icon, null) },
                                    label = { Text(d.label) },
                                )
                            }
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        val key = if (state.archive != null) "archive" else state.screen.name
                        AnimatedContent(
                            targetState = key,
                            transitionSpec = { (slideInHorizontally { it / 8 } + fadeIn()) togetherWith fadeOut() },
                            label = "screen",
                        ) { k ->
                            when (k) {
                                "archive" -> state.archive?.let { ArchiveScreen(state, it, compact, wide) } ?: Column {}
                                Screen.COMPRESS.name -> CompressScreen(state, compact, wide)
                                Screen.SETTINGS.name -> SettingsScreen(state)
                                Screen.ABOUT.name -> AboutScreen(state)
                                else -> HomeScreen(state, compact, wide)
                            }
                        }
                    }
                }
            }
            state.job?.let { JobDialog(state, it) }
            if (state.opening) OpeningDialog()
            state.result?.let { ResultDialog(state, it) }
            state.passwordPrompt?.let { PasswordDialog(state, it) }
            state.crashReport?.let { CrashDialog(state, it) }
        }
    }
}
