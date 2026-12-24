package de.ergcockpit

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.remote.CloudSync
import de.ergcockpit.ride.RideController
import de.ergcockpit.ui.AppRoot
import de.ergcockpit.ui.ErgCockpitTheme
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {

    private val controller: RideController by inject()
    private val devices: DeviceManager by inject()
    private val cloud: CloudSync by inject()
    private val messages = MutableSharedFlow<String>(replay = 1, extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Dunkle Oberfläche: helle Symbole in Status- und Navigationsleiste
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        if (savedInstanceState == null) handleRedirect(intent)

        // Bildschirm anlassen: während der Fahrt immer, mit geladenem Workout vor dem Start oder in einer Pause
        // höchstens 20 min (Befund N4, screenOnMs)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(controller.workout, controller.state.map { it.status }.distinctUntilChanged()) { workout, status ->
                    screenOnMs(workout != null, status)
                }.distinctUntilChanged().collectLatest { ms ->
                    if (ms <= 0L) {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        if (ms != Long.MAX_VALUE) {
                            delay(ms)
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                }
            }
        }

        setContent {
            ErgCockpitTheme { AppRoot(messages) }
        }
    }

    override fun onStart() {
        super.onStart()
        devices.appVisible()
    }

    override fun onStop() {
        devices.appHidden { controller.recording.value }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleRedirect(intent)
    }

    /** Rückkehr von der Strava-Anmeldung: Code gegen Tokens tauschen. */
    private fun handleRedirect(intent: Intent?) {
        val uri = intent?.data ?: return
        if (!cloud.isStravaRedirect(uri)) return
        lifecycleScope.launch {
            try {
                val name = cloud.completeStravaLogin(uri)
                messages.emit("Strava verbunden: $name")
            } catch (e: Exception) {
                messages.emit("Strava: ${e.message}")
            }
        }
    }

    override fun onDestroy() {
        // Ohne laufende Aufzeichnung die Geräte freigeben, wenn die App wirklich geschlossen wird
        if (isFinishing && !controller.recording.value) devices.disconnectAll()
        super.onDestroy()
    }
}
