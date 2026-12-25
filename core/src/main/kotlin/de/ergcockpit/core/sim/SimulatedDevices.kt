package de.ergcockpit.core.sim

import de.ergcockpit.core.engine.AccPacket
import de.ergcockpit.core.engine.DeviceInfo
import de.ergcockpit.core.engine.EcgPacket
import de.ergcockpit.core.engine.HeartLink
import de.ergcockpit.core.engine.HeartPacket
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.TrainerData
import de.ergcockpit.core.engine.TrainerLink
import de.ergcockpit.core.engine.Transport
import de.ergcockpit.core.protocol.AccFrame
import de.ergcockpit.core.protocol.EcgFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Simulierter Trainer und Pulsgurt hinter denselben Schnittstellen wie die echte Hardware.
 * Damit laufen Cockpit, HR+-Regler, DFA a1 und FIT-Export ohne Geräte.
 */
class SimulatedDevices(
    private val scope: CoroutineScope,
    ftpW: Int = 250,
    seed: Long = System.nanoTime(),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val trainerModel = SimTrainer(seed)
    private val heartModel = SimHeart(seed + 1, ftpW = ftpW.toDouble())
    private var job: Job? = null

    private val trainerState = MutableStateFlow(LinkState.DISCONNECTED)
    private val heartState = MutableStateFlow(LinkState.DISCONNECTED)
    private val trainerData = MutableSharedFlow<TrainerData>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val heartPackets = MutableSharedFlow<HeartPacket>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val ecgPackets = MutableSharedFlow<EcgPacket>(extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val ecgOn = MutableStateFlow(false)
    private val accPackets = MutableSharedFlow<AccPacket>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private val accOn = MutableStateFlow(false)
    private val chestModel = SimChest(seed + 2, ACC_RATE_HZ)
    private var lastPower = 0
    private var lastCadence = 0.0
    private var lastBpm: Int? = null

    /** `false` simuliert eine Tretpause */
    var pedaling: Boolean
        get() = trainerModel.pedaling
        set(value) {
            trainerModel.pedaling = value
        }

    /** eingelegter Gang des simulierten Rads */
    var gear: SimGear
        get() = trainerModel.gear
        set(value) {
            trainerModel.gear = value
        }

    /** Speist eine Störung in den simulierten Pulsgurt ein. */
    fun inject(artifact: SimArtifact) = heartModel.inject(artifact)

    private fun ensureRunning() {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                delay(1000)
                val now = clock()
                if (trainerState.value == LinkState.CONNECTED) {
                    val out = trainerModel.step()
                    lastPower = out.powerW
                    lastCadence = out.cadenceRpm
                    trainerData.tryEmit(TrainerData(now, out.powerW, out.cadenceRpm, null))
                }
                if (heartState.value == LinkState.CONNECTED) {
                    val out = heartModel.step(lastPower.toDouble())
                    out.measurement?.let {
                        heartPackets.tryEmit(HeartPacket(now, it))
                        lastBpm = it.bpm
                    }
                    if (ecgOn.value && out.ecgUv.isNotEmpty()) {
                        ecgPackets.tryEmit(EcgPacket(now, EcgFrame(now * 1_000_000L, out.ecgUv)))
                    }
                    val (x, y, z) = chestModel.step(lastBpm, lastCadence.takeIf { trainerModel.pedaling })
                    accPackets.tryEmit(AccPacket(now, AccFrame(now * 1_000_000L, x, y, z), ACC_RATE_HZ))
                }
                if (trainerState.value != LinkState.CONNECTED && heartState.value != LinkState.CONNECTED) break
            }
        }
    }

    val trainer: TrainerLink = object : TrainerLink {
        override val state: StateFlow<LinkState> = trainerState
        override val info = MutableStateFlow<DeviceInfo?>(DeviceInfo("Simulator-Trainer", Transport.SIMULATOR, batteryPct = 100))
        override val data: SharedFlow<TrainerData> = trainerData

        override fun connect() {
            trainerState.value = LinkState.CONNECTED
            ensureRunning()
        }

        override fun disconnect() {
            trainerState.value = LinkState.DISCONNECTED
        }

        override suspend fun setTargetPower(watts: Int): Boolean {
            trainerModel.targetW = watts.toDouble()
            return trainerState.value == LinkState.CONNECTED
        }

        override suspend fun setSimulation(gradePct: Double, crr: Double, cwKgM: Double): Boolean {
            trainerModel.climb(gradePct)
            return trainerState.value == LinkState.CONNECTED
        }

        override suspend fun release(crr: Double, cwKgM: Double): Boolean {
            trainerModel.roll()
            return trainerState.value == LinkState.CONNECTED
        }
    }

    val heart: HeartLink = object : HeartLink {
        override val state: StateFlow<LinkState> = heartState
        override val info = MutableStateFlow<DeviceInfo?>(DeviceInfo("Simulator-H10", Transport.SIMULATOR, batteryPct = 100))
        override val packets: SharedFlow<HeartPacket> = heartPackets
        override val ecg: SharedFlow<EcgPacket> = ecgPackets
        override val ecgActive: StateFlow<Boolean> = ecgOn
        override val acc: SharedFlow<AccPacket> = accPackets
        override val accActive: StateFlow<Boolean> = accOn

        override fun connect() {
            heartState.value = LinkState.CONNECTED
            accOn.value = true
            ensureRunning()
        }

        override fun disconnect() {
            heartState.value = LinkState.DISCONNECTED
            ecgOn.value = false
            accOn.value = false
        }

        override fun setEcgEnabled(enabled: Boolean) {
            ecgOn.value = enabled
        }
    }

    private companion object {
        const val ACC_RATE_HZ = 50
    }
}
