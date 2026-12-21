package de.ergcockpit.device

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import de.ergcockpit.core.link.GattTransport
import de.ergcockpit.core.protocol.BleUuids
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.UUID

/** `true`, wenn die App Bluetooth-Geräte suchen und verbinden darf. */
fun hasBluetoothPermission(context: Context): Boolean =
    context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

/**
 * Bluetooth-LE-Verbindung zu einem Gerät. Android erlaubt je Verbindung nur eine laufende
 * GATT-Operation; alle Zugriffe laufen deshalb nacheinander durch [operation] und warten auf
 * den zugehörigen Callback.
 */
@SuppressLint("MissingPermission") // wird in open() geprüft
class BleGattTransport(private val context: Context, private val address: String) : GattTransport {

    private enum class Op { MTU, DISCOVER, READ, WRITE, DESCRIPTOR }

    private class OpResult(val status: Int, val value: ByteArray? = null)

    private val isConnected = MutableStateFlow(false)
    override val connected: StateFlow<Boolean> get() = isConnected
    private val incoming = MutableSharedFlow<Pair<UUID, ByteArray>>(extraBufferCapacity = 128, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val notifications: SharedFlow<Pair<UUID, ByteArray>> get() = incoming

    @Volatile
    private var gatt: BluetoothGatt? = null
    private val link = CompletableDeferred<Int>()

    /** Trennung gemeldet; `link` ist dann womöglich schon mit Erfolg abgeschlossen (Befund M2a) */
    @Volatile
    private var disconnected = false
    private val lock = Mutex()

    @Volatile
    private var pendingOp: Op? = null

    @Volatile
    private var pending: CompletableDeferred<OpResult>? = null

    private fun complete(op: Op, status: Int, value: ByteArray? = null) {
        if (pendingOp == op) pending?.complete(OpResult(status, value))
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                link.complete(BluetoothGatt.GATT_SUCCESS)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnected = true
                link.complete(if (status == BluetoothGatt.GATT_SUCCESS) BluetoothGatt.GATT_FAILURE else status)
                isConnected.value = false
                pending?.completeExceptionally(IOException("Verbindung getrennt (Status $status)"))
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = complete(Op.DISCOVER, status)

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) = complete(Op.MTU, status)

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
            complete(Op.READ, status, value)

        @Deprecated("vor Android 13")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
            complete(Op.READ, status, c.value?.copyOf())

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = complete(Op.WRITE, status)

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = complete(Op.DESCRIPTOR, status)

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            incoming.tryEmit(c.uuid to value)
        }

        @Deprecated("vor Android 13")
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            c.value?.let { incoming.tryEmit(c.uuid to it.copyOf()) }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class) // getCompleted() nach isCompleted
    override suspend fun open() {
        if (!hasBluetoothPermission(context)) throw IOException("Bluetooth-Berechtigung fehlt")
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: throw IOException("kein Bluetooth vorhanden")
        if (!adapter.isEnabled) throw IOException("Bluetooth ist ausgeschaltet")
        // Erst suchen, dann verbinden: Nur ein Gerät aus einer frischen Suche trägt den richtigen Adresstyp.
        // Ein Aufbau allein über die gespeicherte Adresse scheitert bei Geräten mit zufälliger statischer
        // Adresse (z. B. KICKR BIKE), sobald Android sie nicht mehr kennt – nach Bluetooth aus/an, nach einem
        // Neustart oder nach längerer Zeit. Am Gerät belegt: der Trainer sendete, war so aber nicht erreichbar.
        val scanned = findByScan(adapter)
        val device = scanned ?: try {
            // Ohne Fund (Gerät aus, außer Reichweite oder Suche vom System gebremst) ein kurzer Direktversuch;
            // er gelingt bei öffentlichen Adressen wie der des Polar H10.
            adapter.getRemoteDevice(address)
        } catch (e: IllegalArgumentException) {
            throw IOException("ungültige Geräteadresse")
        }
        // Ab API 37 veraltet; der Ersatz (connectGatt mit BluetoothGattConnectionSettings) fehlt unter 37, minSdk ist 31
        @Suppress("DEPRECATION")
        val opened = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        gatt = opened ?: throw IOException("Verbindungsaufbau abgelehnt")
        val status = withTimeoutOrNull(if (scanned != null) CONNECT_TIMEOUT_MS else BLIND_CONNECT_TIMEOUT_MS) { link.await() }
            ?: throw IOException(if (scanned != null) "Gerät gefunden, aber nicht erreichbar" else "Gerät nicht erreichbar (sendet nicht)")
        if (status != BluetoothGatt.GATT_SUCCESS) throw IOException("Verbindung fehlgeschlagen (Status $status)")
        // Große MTU für die EKG-Frames des H10 (bis 229 Byte); eine Ablehnung ist unkritisch.
        try {
            operation(Op.MTU) { it.requestMtu(PREFERRED_MTU) }
        } catch (e: IOException) {
            // Befund M2a: eine Trennung während der MTU-Aushandlung nicht verschlucken (sonst 8 s bis zum Timeout)
            if (disconnected || (link.isCompleted && link.getCompleted() != BluetoothGatt.GATT_SUCCESS)) throw e
        }
        val discovered = operation(Op.DISCOVER) { it.discoverServices() }
        if (discovered.status != BluetoothGatt.GATT_SUCCESS) throw IOException("Dienste nicht lesbar (Status ${discovered.status})")
        isConnected.value = true
    }

    /**
     * Wartet kurz auf ein Werbepaket des Geräts und liefert es mit dem Adresstyp, den Android zum Verbinden
     * braucht. Die Filter (Adresse und die Dienste von Trainern und Pulsgurten) erlauben die Suche auch bei
     * ausgeschaltetem Bildschirm; verglichen wird immer die Adresse.
     */
    private suspend fun findByScan(adapter: BluetoothAdapter): BluetoothDevice? {
        val found = CompletableDeferred<BluetoothDevice?>()
        val scan = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                if (result.device.address.equals(address, ignoreCase = true)) found.complete(result.device)
            }

            override fun onScanFailed(errorCode: Int) {
                found.complete(null)
            }
        }
        val scanner = try {
            adapter.bluetoothLeScanner
        } catch (e: RuntimeException) {
            null
        } ?: return null
        val filters = buildList {
            try {
                add(ScanFilter.Builder().setDeviceAddress(address).build())
            } catch (e: IllegalArgumentException) {
                // ungültige Adresse: open() meldet das gleich selbst
            }
            for (service in listOf(BleUuids.FTMS_SERVICE, BleUuids.CPS_SERVICE, BleUuids.HRS_SERVICE)) {
                add(ScanFilter.Builder().setServiceUuid(ParcelUuid(service)).build())
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        return try {
            scanner.startScan(filters, settings, scan)
            withTimeoutOrNull(SCAN_TIMEOUT_MS) { found.await() }
        } catch (e: RuntimeException) {
            null
        } finally {
            try {
                scanner.stopScan(scan)
            } catch (e: RuntimeException) {
                // Bluetooth inzwischen aus oder Berechtigung entzogen: die Suche ist damit ohnehin beendet
            }
        }
    }

    private suspend fun operation(op: Op, start: (BluetoothGatt) -> Boolean): OpResult = lock.withLock {
        val g = gatt ?: throw IOException("nicht verbunden")
        val deferred = CompletableDeferred<OpResult>()
        pendingOp = op
        pending = deferred
        try {
            val started = try {
                start(g)
            } catch (e: SecurityException) {
                throw IOException("Bluetooth-Berechtigung fehlt")
            } catch (e: RuntimeException) {
                // z. B. DeadObjectException: Bluetooth wurde abgeschaltet oder der Dienst neu gestartet. Android
                // meldet dann keine Trennung – die Verbindung hier selbst als verloren kennzeichnen.
                isConnected.value = false
                throw IOException("Bluetooth-Dienst nicht erreichbar")
            }
            if (!started) throw IOException("Bluetooth-Operation abgelehnt ($op)")
            withTimeoutOrNull(OPERATION_TIMEOUT_MS) { deferred.await() } ?: throw IOException("Zeitüberschreitung ($op)")
        } finally {
            pending = null
            pendingOp = null
        }
    }

    private fun find(service: UUID, characteristic: UUID): BluetoothGattCharacteristic =
        gatt?.getService(service)?.getCharacteristic(characteristic) ?: throw IOException("Characteristic $characteristic fehlt")

    override suspend fun characteristics(service: UUID): List<UUID> =
        gatt?.getService(service)?.characteristics?.map { it.uuid } ?: emptyList()

    override suspend fun read(service: UUID, characteristic: UUID): ByteArray {
        val c = find(service, characteristic)
        val result = operation(Op.READ) { it.readCharacteristic(c) }
        if (result.status != BluetoothGatt.GATT_SUCCESS) throw IOException("Lesen fehlgeschlagen (Status ${result.status})")
        return result.value ?: ByteArray(0)
    }

    override suspend fun write(service: UUID, characteristic: UUID, value: ByteArray) {
        val c = find(service, characteristic)
        val type = if (c.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val result = operation(Op.WRITE) { g ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                g.writeCharacteristic(c, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    c.writeType = type
                    c.value = value
                    g.writeCharacteristic(c)
                }
            }
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) throw IOException("Schreiben fehlgeschlagen (Status ${result.status})")
    }

    override suspend fun subscribe(service: UUID, characteristic: UUID) {
        val c = find(service, characteristic)
        val g = gatt ?: throw IOException("nicht verbunden")
        if (!g.setCharacteristicNotification(c, true)) throw IOException("Notification nicht einschaltbar")
        val descriptor = c.getDescriptor(BleUuids.CCC_DESCRIPTOR) ?: throw IOException("Characteristic ohne CCC-Descriptor")
        // Befund M2d: Control Points antworten laut FTMS-Spezifikation per Indication; setzt ein Gerät beide Bits,
        // Indication wählen. Sonst wie bisher Notification vor Indication.
        val indicate = c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        val notify = c.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        val enable = if (notify && !(indicate && characteristic == BleUuids.FTMS_CONTROL_POINT)) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }
        val result = operation(Op.DESCRIPTOR) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeDescriptor(descriptor, enable) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    descriptor.value = enable
                    it.writeDescriptor(descriptor)
                }
            }
        }
        if (result.status != BluetoothGatt.GATT_SUCCESS) throw IOException("Abonnieren fehlgeschlagen (Status ${result.status})")
    }

    override fun close() {
        isConnected.value = false
        val g = gatt ?: return
        gatt = null
        try {
            g.disconnect()
            g.close()
        } catch (e: RuntimeException) {
            // Berechtigung entzogen oder Bluetooth-Dienst nicht mehr da: nichts mehr zu schließen
        }
    }

    private companion object {
        const val CONNECT_TIMEOUT_MS = 20_000L
        const val BLIND_CONNECT_TIMEOUT_MS = 10_000L
        const val SCAN_TIMEOUT_MS = 8_000L
        const val OPERATION_TIMEOUT_MS = 8_000L
        const val PREFERRED_MTU = 247
    }
}
