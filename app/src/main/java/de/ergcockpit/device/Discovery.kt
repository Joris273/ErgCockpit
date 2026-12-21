package de.ergcockpit.device

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import de.ergcockpit.core.protocol.BleUuids
import de.ergcockpit.core.protocol.DirconCodec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Ab Android 17 (API 37) sperrt das System den Zugriff aufs lokale Netz ohne eigene Berechtigung. */
private const val LOCAL_NETWORK_SDK = 37

/**
 * Berechtigungen für DIRCON (TCP zum Trainer im WLAN, mDNS-Suche): ab Android 17 `ACCESS_LOCAL_NETWORK`
 * (Gruppe „Geräte in der Nähe“ wie Bluetooth), vorher keine. Fehlt sie, laufen Verbindungen still in eine
 * Zeitüberschreitung.
 */
fun localNetworkPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= LOCAL_NETWORK_SDK) arrayOf(Manifest.permission.ACCESS_LOCAL_NETWORK) else emptyArray()

/** `true`, wenn die App Geräte im lokalen Netz erreichen darf. */
fun hasLocalNetworkPermission(context: Context): Boolean =
    localNetworkPermissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

/** Ein bei der Suche gefundenes Bluetooth-Gerät. */
data class FoundDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isTrainer: Boolean,
    val isHeart: Boolean,
)

/** Sucht Smarttrainer und Pulsgurte über Bluetooth LE. */
@SuppressLint("MissingPermission") // start() prüft die Berechtigung
class BleScanner(private val context: Context) {
    private val found = MutableStateFlow<List<FoundDevice>>(emptyList())
    val devices: StateFlow<List<FoundDevice>> get() = found
    private val active = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> get() = active
    private val handler = Handler(Looper.getMainLooper())
    private val autoStop = Runnable { stop() }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val uuids = result.scanRecord?.serviceUuids?.map { it.uuid } ?: emptyList()
            val byService = BleUuids.FTMS_SERVICE in uuids || BleUuids.CPS_SERVICE in uuids || BleUuids.HRS_SERVICE in uuids
            // Geräte ohne Namen nur zeigen, wenn sie einen passenden Dienst ankündigen (Befund N7 b)
            val name = result.scanRecord?.deviceName ?: result.device.name
                ?: if (byService) "Gerät ${result.device.address}" else return
            val trainer = BleUuids.FTMS_SERVICE in uuids || BleUuids.CPS_SERVICE in uuids ||
                TRAINER_NAMES.any { name.contains(it, ignoreCase = true) }
            val heart = BleUuids.HRS_SERVICE in uuids || HEART_NAMES.any { name.contains(it, ignoreCase = true) }
            if (!trainer && !heart) return
            val device = FoundDevice(result.device.address, name, result.rssi, trainer, heart)
            found.value = (found.value.filter { it.address != device.address } + device).sortedByDescending { it.rssi }
        }

        override fun onScanFailed(errorCode: Int) {
            active.value = false
        }
    }

    /** @return `null` oder der Grund, warum die Suche nicht starten konnte */
    fun start(): String? {
        if (!hasBluetoothPermission(context)) return "Bluetooth-Berechtigung fehlt"
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return "kein Bluetooth vorhanden"
        if (!adapter.isEnabled) return "Bluetooth ist ausgeschaltet"
        val scanner = adapter.bluetoothLeScanner ?: return "Bluetooth-Suche nicht verfügbar"
        if (active.value) return null
        found.value = emptyList()
        scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
        active.value = true
        handler.postDelayed(autoStop, SCAN_DURATION_MS)
        return null
    }

    fun stop() {
        handler.removeCallbacks(autoStop)
        if (!active.value) return
        active.value = false
        try {
            context.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: SecurityException) {
            // Berechtigung inzwischen entzogen: die Suche ist damit ohnehin beendet
        }
    }

    private companion object {
        const val SCAN_DURATION_MS = 30_000L
        val TRAINER_NAMES = listOf("KICKR", "Wahoo", "Tacx", "Elite", "Saris", "Zwift")
        val HEART_NAMES = listOf("Polar", "H10", "H9", "HRM", "TICKR")
    }
}

/** Ein im WLAN gefundener Trainer mit Direct Connect. */
data class DirconService(val name: String, val host: String, val port: Int)

/** Sucht per mDNS nach Wahoo-Direct-Connect-Geräten (`_wahoo-fitness-tnp._tcp`). */
class DirconDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val found = MutableStateFlow<List<DirconService>>(emptyList())
    val services: StateFlow<List<DirconService>> get() = found
    private val active = MutableStateFlow(false)
    val searching: StateFlow<Boolean> get() = active

    // Ältere Android-Versionen lösen nur einen Dienst gleichzeitig auf, deshalb der Reihe nach.
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    @Synchronized
    private fun resolveNext() {
        if (resolving) return
        val next = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION")
        nsd?.resolveService(
            next,
            object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = done()

                override fun onServiceResolved(info: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    val host = info.host?.hostAddress
                    if (host != null) {
                        val service = DirconService(info.serviceName, host, info.port)
                        found.value = found.value.filter { it.name != service.name } + service
                    }
                    done()
                }

                private fun done() {
                    synchronized(this@DirconDiscovery) { resolving = false }
                    resolveNext()
                }
            },
        )
    }

    @Synchronized
    fun start() {
        if (listener != null || nsd == null) return
        found.value = emptyList()
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                active.value = false
                synchronized(this@DirconDiscovery) { listener = null }
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onDiscoveryStarted(serviceType: String) {
                active.value = true
            }

            override fun onDiscoveryStopped(serviceType: String) {
                active.value = false
            }

            override fun onServiceFound(info: NsdServiceInfo) {
                synchronized(this@DirconDiscovery) { queue.addLast(info) }
                resolveNext()
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                found.value = found.value.filter { it.name != info.serviceName }
            }
        }
        listener = l
        nsd.discoverServices(DirconCodec.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    @Synchronized
    fun stop() {
        val l = listener ?: return
        listener = null
        active.value = false
        try {
            nsd?.stopServiceDiscovery(l)
        } catch (e: IllegalArgumentException) {
            // Suche war noch nicht registriert
        }
    }
}
