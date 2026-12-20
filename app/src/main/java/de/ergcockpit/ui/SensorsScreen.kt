package de.ergcockpit.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.sim.SimArtifact
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.TrainerTransport
import de.ergcockpit.device.BleScanner
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.device.DirconDiscovery
import de.ergcockpit.device.hasBluetoothPermission
import de.ergcockpit.device.hasLocalNetworkPermission
import de.ergcockpit.device.localNetworkPermissions
import de.ergcockpit.ride.RideController
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

private fun stateText(state: LinkState): String = when (state) {
    LinkState.DISCONNECTED -> "getrennt"
    LinkState.CONNECTING -> "verbindet …"
    LinkState.CONNECTED -> "verbunden"
    LinkState.RECONNECTING -> "Verbindung verloren – neuer Versuch …"
}

private fun transportText(info: DeviceInfo?): String = when (info?.transport) {
    Transport.BLE -> "Bluetooth"
    Transport.DIRCON -> "WLAN (DIRCON)"
    Transport.SIMULATOR -> "Simulator"
    null -> "–"
}

/** Sensor-Manager: Trainer und Pulsgurt suchen, auswählen, Verbindung und Messwerte prüfen. */
@Composable
fun SensorsScreen(notify: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val devices: DeviceManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val scanner: BleScanner = koinInject()
    val dircon: DirconDiscovery = koinInject()
    val controller: RideController = koinInject()

    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val trainerState by devices.trainerState.collectAsStateWithLifecycle()
    val heartState by devices.heartState.collectAsStateWithLifecycle()
    val trainerInfo by devices.trainerInfo.collectAsStateWithLifecycle()
    val heartInfo by devices.heartInfo.collectAsStateWithLifecycle()
    val trainerData by devices.lastTrainerData.collectAsStateWithLifecycle()
    val heartPacket by devices.lastHeartPacket.collectAsStateWithLifecycle()
    val ecgActive by devices.ecgActive.collectAsStateWithLifecycle()
    val accActive by devices.accActive.collectAsStateWithLifecycle()
    val found by scanner.devices.collectAsStateWithLifecycle()
    val scanning by scanner.scanning.collectAsStateWithLifecycle()
    val dirconFound by dircon.services.collectAsStateWithLifecycle()
    val dirconSearching by dircon.searching.collectAsStateWithLifecycle()
    val recording by controller.recording.collectAsStateWithLifecycle()

    var permitted by remember { mutableStateOf(hasBluetoothPermission(context)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = hasBluetoothPermission(context)
        if (permitted) {
            devices.connectAll()
            scanner.start()?.let(notify)
        } else {
            notify("Ohne Bluetooth-Berechtigung sind nur Simulator und DIRCON nutzbar")
        }
    }
    // DIRCON: ab Android 17 Zugriff aufs lokale Netz erst nach Erlaubnis, danach direkt suchen
    val localNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasLocalNetworkPermission(context)) {
            devices.connectAll()
            dircon.start()
        } else {
            notify("Ohne Zugriff auf das lokale Netz ist DIRCON (Trainer per WLAN) nicht nutzbar")
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            scanner.stop()
            dircon.stop()
        }
    }

    fun update(transform: (de.ergcockpit.data.AppSettings) -> de.ergcockpit.data.AppSettings) {
        scope.launch { settingsStore.update(transform) }
    }

    val layout = LocalWindowLayout.current

    // ---------- Status ----------
    val statusSpalte: @Composable (Modifier) -> Unit = { mod ->
        Column(mod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(Palette.link(trainerState))
                    Spacer(Modifier.width(8.dp))
                    SectionTitle("Smarttrainer", Modifier.weight(1f))
                    Text(stateText(trainerState), color = Palette.link(trainerState), style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(6.dp))
                val name = when {
                    settings.simulator -> "Simulator-Trainer"
                    settings.trainerTransport == TrainerTransport.DIRCON -> settings.dirconName.ifBlank { settings.dirconHost }
                    else -> settings.trainerName.ifBlank { settings.trainerAddress }
                }
                KeyValue("Gerät", name.ifBlank { "nicht ausgewählt" })
                KeyValue("Verbindung", transportText(trainerInfo))
                KeyValue("ERG-Steuerung", when (trainerInfo?.supportsErg) {
                    true -> "ja (FTMS)"
                    false -> "nein – nur Leistungsmessung"
                    null -> "–"
                })
                trainerInfo?.batteryPct?.let { KeyValue("Akku", "$it %") }
                KeyValue("Leistung", trainerData?.powerW?.let { "$it W" } ?: "–", valueColor = Palette.Power)
                KeyValue("Kadenz", trainerData?.cadenceRpm?.let { "${formatNumber(it)} rpm" } ?: "–", valueColor = Palette.Cadence)
                if (!settings.simulator) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(settings.trainerTransport == TrainerTransport.BLE, enabled = !recording, onClick = { update { it.copy(trainerTransport = TrainerTransport.BLE) } }, label = { Text("Bluetooth") })
                        FilterChip(settings.trainerTransport == TrainerTransport.DIRCON, enabled = !recording, onClick = { update { it.copy(trainerTransport = TrainerTransport.DIRCON) } }, label = { Text("WLAN (DIRCON)") })
                    }
                }
            }
            Panel(Modifier.fillMaxWidth()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusDot(Palette.link(heartState))
                    Spacer(Modifier.width(8.dp))
                    SectionTitle("Pulsgurt", Modifier.weight(1f))
                    Text(stateText(heartState), color = Palette.link(heartState), style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(6.dp))
                KeyValue("Gerät", (if (settings.simulator) "Simulator-H10" else settings.heartName.ifBlank { settings.heartAddress }).ifBlank { "nicht ausgewählt" })
                heartInfo?.batteryPct?.let { KeyValue("Akku", "$it %") }
                val m = heartPacket?.measurement
                KeyValue("Herzfrequenz", m?.let { "${it.bpm} bpm" } ?: "–", valueColor = Palette.HeartRate)
                KeyValue("R-R im letzten Paket", m?.rrMs?.takeIf { it.isNotEmpty() }?.joinToString(" · ") { formatNumber(it) + " ms" } ?: "–")
                KeyValue("Hautkontakt", when (m?.contactDetected) {
                    true -> "ja"
                    false -> "nein"
                    null -> "–"
                })
                KeyValue("Roh-EKG (130 Hz)", if (ecgActive) "läuft" else "aus", valueColor = if (ecgActive) Palette.Ok else Palette.TextDim)
                KeyValue(
                    "Brustkorbbewegung (Atmung)", if (accActive) "läuft" else "aus",
                    valueColor = if (accActive) Palette.Ok else Palette.TextDim,
                )
                SwitchRow("Roh-EKG aufzeichnen", settings.ecgEnabled, { v -> update { it.copy(ecgEnabled = v) } }, hint = "Nur Polar H10. Grundlage für die EKG-Ausschnitte bei Artefakten.")
            }
            Panel(Modifier.fillMaxWidth()) {
                SwitchRow(
                    "Simulator", settings.simulator, { v -> if (!recording) update { it.copy(simulator = v) } },
                    hint = "Ersetzt Trainer und Gurt durch ein Modell: Leistung folgt dem Soll verzögert, die Herzfrequenz träge.",
                )
                if (settings.simulator) {
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { devices.inject(SimArtifact.SPIKE) }) { Text("HF-Spike") }
                        OutlinedButton(onClick = { devices.inject(SimArtifact.MISSED_BEAT) }) { Text("Aussetzer") }
                        OutlinedButton(onClick = { devices.inject(SimArtifact.DROPOUT) }) { Text("Funkloch") }
                    }
                }
            }
        }
    }

    // ---------- Suche ----------
    val suchPanel: @Composable (Modifier) -> Unit = { mod ->
        Panel(mod) {
            if (settings.simulator) {
                SectionTitle("Gerätesuche")
                Hint("Der Simulator ist aktiv. Zum Verbinden echter Geräte den Simulator ausschalten.")
                return@Panel
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Bluetooth-Geräte", Modifier.weight(1f))
                if (scanning) {
                    TextButton(onClick = { scanner.stop() }) { Text("Stopp") }
                } else {
                    Button(onClick = {
                        if (permitted) {
                            scanner.start()?.let(notify)
                        } else {
                            permission.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT))
                        }
                    }) { Text(if (permitted) "Suchen" else "Bluetooth erlauben") }
                }
            }
            if (scanning) Hint("Suche läuft … Trainer wachtreten, Gurt anlegen.")
            // schmal: feste Obergrenze statt Gewicht, weil der Bereich selbst scrollt
            LazyColumn((if (layout.narrow) Modifier.heightIn(max = 260.dp) else Modifier.weight(1f)).padding(top = 6.dp)) {
                items(found, key = { it.address }) { device ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(device.name, fontWeight = FontWeight.Medium)
                            Hint("${device.address} · ${device.rssi} dBm")
                        }
                        if (device.isTrainer) {
                            val active = settings.trainerAddress == device.address && settings.trainerTransport == TrainerTransport.BLE
                            FilledTonalButton(enabled = !active && !recording, onClick = {
                                update { it.copy(trainerAddress = device.address, trainerName = device.name, trainerTransport = TrainerTransport.BLE) }
                            }) { Text(if (active) "Trainer ✓" else "Als Trainer") }
                        }
                        if (device.isHeart) {
                            Spacer(Modifier.width(6.dp))
                            val active = settings.heartAddress == device.address
                            FilledTonalButton(enabled = !active && !recording, onClick = {
                                update { it.copy(heartAddress = device.address, heartName = device.name) }
                            }) { Text(if (active) "Gurt ✓" else "Als Gurt") }
                        }
                    }
                    HorizontalDivider(color = Palette.Outline)
                }
                if (found.isEmpty() && !scanning) item { Hint("Noch nichts gefunden.", Modifier.padding(top = 8.dp)) }
            }

            HorizontalDivider(color = Palette.Outline, modifier = Modifier.padding(vertical = 8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Direct Connect (WLAN)", Modifier.weight(1f))
                if (dirconSearching) {
                    TextButton(onClick = { dircon.stop() }) { Text("Stopp") }
                } else {
                    OutlinedButton(onClick = {
                        if (hasLocalNetworkPermission(context)) dircon.start() else localNetwork.launch(localNetworkPermissions())
                    }) { Text("Im WLAN suchen") }
                }
            }
            for (service in dirconFound) {
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(service.name, fontWeight = FontWeight.Medium)
                        Hint("${service.host}:${service.port}")
                    }
                    val active = settings.trainerTransport == TrainerTransport.DIRCON && settings.dirconHost == service.host
                    FilledTonalButton(enabled = !active && !recording, onClick = {
                        update { it.copy(trainerTransport = TrainerTransport.DIRCON, dirconHost = service.host, dirconPort = service.port, dirconName = service.name) }
                    }) { Text(if (active) "Trainer ✓" else "Als Trainer") }
                }
            }
            Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CommitField(
                    "IP-Adresse des Trainers", settings.dirconHost, { v -> if (!recording) update { it.copy(dirconHost = v.trim(), dirconName = "") } else notify(TRAINER_LOCKED) },
                    Modifier.weight(1f), keyboard = KeyboardType.Uri,
                )
                IntField("Port", settings.dirconPort, 1..65535, { v -> if (!recording) update { it.copy(dirconPort = v) } else notify(TRAINER_LOCKED) }, Modifier.width(130.dp))
            }
            Hint("Tablet und Trainer müssen im selben WLAN sein. Ohne Fund per Suche die IP-Adresse von Hand eintragen.", Modifier.padding(top = 4.dp))
        }
    }

    if (layout.narrow) {
        // schmal (hoch oder halbe Breite): eine durchgehende, scrollbare Seite – Trainer, Gurt, dann die Suche.
        // Getrennt scrollende Hälften versteckten im Splitscreen den Pulsgurt unter dem Trainer.
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            statusSpalte(Modifier.fillMaxWidth())
            suchPanel(Modifier.fillMaxWidth())
        }
    } else {
        Row(Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            statusSpalte(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()))
            suchPanel(Modifier.weight(1.1f).fillMaxHeight())
        }
    }
}

/** Befund M14: während einer Aufzeichnung bleibt der Trainer fest */
private const val TRAINER_LOCKED = "Trainer lässt sich während der Aufzeichnung nicht wechseln"
