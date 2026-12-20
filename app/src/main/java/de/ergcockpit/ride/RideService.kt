package de.ergcockpit.ride

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import de.ergcockpit.MainActivity
import de.ergcockpit.R
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.data.AppLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

/**
 * Hält die App während einer Aufzeichnung am Leben: Vordergrunddienst vom Typ `connectedDevice`
 * mit Dauerbenachrichtigung und Wake-Lock. Die Aufzeichnung selbst führt der [RideController];
 * der Dienst endet, sobald dieser keine laufende Sitzung mehr meldet.
 */
class RideService : LifecycleService() {

    private val controller: RideController by inject()
    private val log: AppLog by inject()
    private var wakeLock: PowerManager.WakeLock? = null
    private var started = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (started) return START_NOT_STICKY
        started = true
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            },
        )
        try {
            startForeground(NOTIFICATION_ID, notification(controller.state.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: RuntimeException) {
            // z. B. Start aus dem Hintergrund verweigert: Aufzeichnung läuft weiter, aber ohne Schutz
            log.warn(TAG, "Vordergrunddienst nicht gestartet: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ErgCockpit:Aufzeichnung")
            .apply { acquire(MAX_RIDE_MS) }

        lifecycleScope.launch {
            controller.recording.first { !it }
            stopSelf()
        }
        lifecycleScope.launch {
            while (true) {
                delay(NOTIFICATION_INTERVAL_MS)
                manager.notify(NOTIFICATION_ID, notification(controller.state.value))
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(state: RideState): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val elapsed = state.player?.totalElapsedS ?: 0
        val parts = ArrayList<String>()
        parts += "%d:%02d:%02d".format(java.util.Locale.GERMANY, elapsed / 3600, elapsed / 60 % 60, elapsed % 60)
        state.powerW?.let { parts += "$it W" }
        state.heartRate?.let { parts += "$it bpm" }
        val adjust = state.hrReductionW + state.dfaReductionW
        if (adjust > 0) parts += "−$adjust W"
        if (adjust < 0) parts += "+${-adjust} W"
        val title = getString(if (state.status == PlayerStatus.PAUSED) R.string.notification_paused else R.string.notification_recording)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_ride)
            .setContentTitle(if (state.workoutName.isBlank()) title else "$title · ${state.workoutName}")
            .setContentText(parts.joinToString(" · "))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_WORKOUT)
            .setContentIntent(open)
            .build()
    }

    /** App aus der Übersicht gewischt: Der Vordergrunddienst hält die Aufzeichnung am Leben, sie läuft weiter. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (controller.recording.value) log.info(TAG, "App aus der Übersicht entfernt – Aufzeichnung läuft weiter")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        // Befund H4: endet der Dienst, obwohl noch aufgezeichnet wird (vom System beendet), den Trainer freigeben
        if (controller.recording.value) controller.emergencyRelease("Aufzeichnungsdienst beendet")
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Dienst"
        private const val CHANNEL = "ride"
        private const val NOTIFICATION_ID = 1
        private const val NOTIFICATION_INTERVAL_MS = 5000L
        private const val MAX_RIDE_MS = 12 * 60 * 60 * 1000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, RideService::class.java))
        }
    }
}
