package de.ergcockpit.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.delay
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val CLOCK_FORMAT = DateTimeFormatter.ofPattern("HH:mm", Locale.GERMANY)

/** Unter dieser Ladung wird die Anzeige farbig, damit ein langer Ritt nicht am leeren Tablet endet */
private const val BATTERY_LOW_PCT = 20

/** Akkustand des Geräts; `null`, solange das System noch nichts gemeldet hat. */
data class BatteryInfo(val percent: Int, val charging: Boolean)

/**
 * Dezente Uhrzeit und Akkustand für das Cockpit, das im Vollbild läuft und die Statusleiste des Systems
 * verdeckt. Die Uhr springt zur vollen Minute, der Akkustand kommt aus dem (klebrigen) System-Broadcast.
 */
@Composable
fun SystemStatus(modifier: Modifier = Modifier) {
    val time by produceState(LocalTime.now()) {
        while (true) {
            value = LocalTime.now()
            delay(60_000L - (System.currentTimeMillis() % 60_000L) + 50L)
        }
    }
    val battery = rememberBattery()
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        battery?.let { BatteryLevel(it) }
        Text(time.format(CLOCK_FORMAT), style = numberStyle(MaterialTheme.typography.bodyLarge.fontSize), color = Palette.TextDim, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun rememberBattery(): BatteryInfo? {
    val context = LocalContext.current
    var info by remember { mutableStateOf<BatteryInfo?>(null) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                batteryOf(intent)?.let { info = it }
            }
        }
        // ACTION_BATTERY_CHANGED ist klebrig: registerReceiver liefert den aktuellen Stand sofort zurück
        ContextCompat.registerReceiver(context, receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
            ?.let { batteryOf(it)?.let { b -> info = b } }
        onDispose { runCatching { context.unregisterReceiver(receiver) } }
    }
    return info
}

private fun batteryOf(intent: Intent): BatteryInfo? {
    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
    if (level < 0 || scale <= 0) return null
    val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
    val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    return BatteryInfo((level * 100 / scale).coerceIn(0, 100), charging)
}

@Composable
private fun BatteryLevel(battery: BatteryInfo) {
    val low = battery.percent < BATTERY_LOW_PCT && !battery.charging
    val color = when {
        low -> Palette.Warn
        battery.charging -> Palette.Ok
        else -> Palette.TextDim
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        BatteryIcon(battery.percent, color)
        Text(
            (if (battery.charging) "⚡" else "") + "${battery.percent} %",
            style = numberStyle(MaterialTheme.typography.bodyLarge.fontSize), color = color, maxLines = 1, softWrap = false,
        )
    }
}

/** Liegende Batterie, Füllung entsprechend dem Ladestand. */
@Composable
private fun BatteryIcon(percent: Int, color: Color) {
    Canvas(Modifier.size(width = 24.dp, height = 12.dp)) {
        val stroke = 1.5.dp.toPx()
        val nub = 2.5.dp.toPx()
        val body = Size(size.width - nub, size.height)
        drawRoundRect(color, Offset(stroke / 2, stroke / 2), Size(body.width - stroke, body.height - stroke), CornerRadius(2.dp.toPx()), style = Stroke(stroke))
        drawRoundRect(color, Offset(body.width, size.height * 0.3f), Size(nub, size.height * 0.4f), CornerRadius(1.dp.toPx()))
        val inset = stroke + 1.dp.toPx()
        val fill = (body.width - 2 * inset) * percent / 100f
        if (fill > 0f) drawRoundRect(color, Offset(inset, inset), Size(fill, body.height - 2 * inset), CornerRadius(1.dp.toPx()))
    }
}
