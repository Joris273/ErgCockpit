package de.ergcockpit.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.device.hasBluetoothPermission
import de.ergcockpit.device.hasLocalNetworkPermission
import de.ergcockpit.device.localNetworkPermissions
import de.ergcockpit.ride.RideController
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

enum class Screen(val label: String, val icon: ImageVector) {
    DASHBOARD("Übersicht", Icons.Rounded.Home),
    COCKPIT("Cockpit", Icons.Rounded.Speed),
    SENSORS("Sensoren", Icons.Rounded.Sensors),
    HISTORY("Analyse", Icons.Rounded.Timeline),
    SETTINGS("Einstellungen", Icons.Rounded.Settings),
}

/**
 * Rahmen der App: Navigationsleiste links und Inhalt rechts, in schmalen Fenstern (Hochformat, Splitscreen)
 * Navigationsleiste unten. Das Cockpit nutzt das ganze Fenster und blendet die Systemleisten aus.
 *
 * @param externalMessages Hinweise von außerhalb der Oberfläche (z. B. Ergebnis der Strava-Anmeldung)
 */
@Composable
fun AppRoot(externalMessages: Flow<String>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller: RideController = koinInject()
    val devices: DeviceManager = koinInject()

    var screen by rememberSaveable { mutableStateOf(Screen.DASHBOARD) }
    var sessionId by rememberSaveable { mutableStateOf<Long?>(null) }
    val snackbar = remember { SnackbarHostState() }
    val notify: (String) -> Unit = remember {
        { message ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(message)
            }
        }
    }

    LaunchedEffect(Unit) { controller.messages.collect { notify(it) } }
    LaunchedEffect(externalMessages) { externalMessages.collect { notify(it) } }

    // Nach dem Ende einer Fahrt direkt in deren Analyse wechseln
    // und dort einmal nach der Anstrengung (RPE) fragen
    var askRpeFor by rememberSaveable { mutableStateOf<Long?>(null) }
    val finished by controller.lastFinished.collectAsStateWithLifecycle()
    LaunchedEffect(finished) {
        finished?.let {
            sessionId = it
            askRpeFor = it
            screen = Screen.HISTORY
            controller.consumeFinished()
        }
    }
    val loaded by controller.workout.collectAsStateWithLifecycle()
    LaunchedEffect(loaded == null) { if (loaded == null && screen == Screen.COCKPIT) screen = Screen.DASHBOARD }

    // Berechtigungen einmal beim Start anfragen
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { devices.connectAll() }
    LaunchedEffect(Unit) {
        val needed = ArrayList<String>()
        if (!hasBluetoothPermission(context)) {
            needed += Manifest.permission.BLUETOOTH_SCAN
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        // DIRCON im WLAN (ab Android 17 eigene Berechtigung, gleiche Gruppe wie Bluetooth)
        if (!hasLocalNetworkPermission(context)) needed += localNetworkPermissions()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) permissions.launch(needed.toTypedArray())
    }

    // Vollbild im Cockpit
    val immersive = screen == Screen.COCKPIT
    DisposableEffect(immersive) {
        val window = (context as? Activity)?.window
        val insets = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        if (immersive) {
            insets?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets?.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets?.show(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {}
    }

    BackHandler(enabled = screen != Screen.DASHBOARD) { screen = Screen.DASHBOARD }

    BoxWithConstraints(Modifier.fillMaxSize().background(Palette.Background)) {
        val layout = WindowLayout(maxWidth, maxHeight)
        CompositionLocalProvider(LocalWindowLayout provides layout) {
            val content: @Composable () -> Unit = {
                when (screen) {
                    Screen.DASHBOARD -> DashboardScreen(
                        notify,
                        openCockpit = { screen = Screen.COCKPIT },
                        openSession = {
                            sessionId = it
                            screen = Screen.HISTORY
                        },
                    )
                    Screen.SENSORS -> SensorsScreen(notify)
                    Screen.HISTORY -> HistoryScreen(
                        sessionId,
                        { sessionId = it },
                        notify,
                        askRpeFor = askRpeFor,
                        onRpeAsked = { askRpeFor = null },
                    )
                    Screen.SETTINGS -> SettingsScreen(notify)
                    Screen.COCKPIT -> Unit
                }
            }
            when {
                screen == Screen.COCKPIT -> CockpitScreen(onMenu = { screen = Screen.DASHBOARD })

                // schmal: Navigation unten, damit die ganze Breite für den Inhalt bleibt
                layout.narrow -> Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) { content() }
                    // Navigation auf dem Grund statt auf einer eigenen Fläche; der gewählte Eintrag ist grün getönt
                    // wie eine aktive Taste im Cockpit
                    NavigationBar(containerColor = Palette.Background, windowInsets = WindowInsets(0, 0, 0, 0)) {
                        for (item in Screen.entries) {
                            NavigationBarItem(
                                selected = screen == item,
                                onClick = { screen = item },
                                icon = { Icon(item.icon, contentDescription = null) },
                                label = { Text(item.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    indicatorColor = Palette.tinted(Palette.Accent, 0.26f), selectedIconColor = Palette.Accent, selectedTextColor = Palette.Text,
                                    unselectedIconColor = Palette.TextDim, unselectedTextColor = Palette.TextDim,
                                ),
                            )
                        }
                    }
                }

                else -> Row(Modifier.fillMaxSize().safeDrawingPadding()) {
                    NavigationRail(containerColor = Palette.Background) {
                        for (item in Screen.entries) {
                            NavigationRailItem(
                                selected = screen == item,
                                onClick = { screen = item },
                                icon = { Icon(item.icon, contentDescription = null) },
                                // kleiner Stil wie in der unteren Leiste: „Einstellungen“ stieß sonst an beide Ränder der Schiene
                                label = { Text(item.label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationRailItemDefaults.colors(
                                    indicatorColor = Palette.tinted(Palette.Accent, 0.26f), selectedIconColor = Palette.Accent, selectedTextColor = Palette.Text,
                                    unselectedIconColor = Palette.TextDim, unselectedTextColor = Palette.TextDim,
                                ),
                            )
                        }
                    }
                    Box(Modifier.weight(1f).fillMaxSize()) { content() }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (layout.narrow && screen != Screen.COCKPIT) 92.dp else 12.dp))
    }
}
