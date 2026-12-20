package de.ergcockpit.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import androidx.core.graphics.createBitmap
import de.ergcockpit.core.ecg.EcgSnapshot
import de.ergcockpit.core.ecg.RPeakDetector
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * Zeichnet einen EKG-Ausschnitt als PNG: Sekundenraster, Kurve, erkannte R-Zacken und die
 * Auslösestelle. Gedacht zum Weitergeben, deshalb heller Grund wie auf Papier.
 */
fun ecgPng(snapshot: EcgSnapshot, width: Int = 2000, height: Int = 600): ByteArray {
    val bitmap = createBitmap(width, height)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val samples = snapshot.samplesUv
    val out = ByteArrayOutputStream()
    if (samples.size >= 2) {
        val lo = samples.min()
        val hi = samples.max()
        val span = max(hi - lo, 200).toFloat()
        val mid = (hi + lo) / 2f
        val margin = 40f
        val x = { i: Float -> margin + i / (samples.size - 1) * (width - 2 * margin) }
        val y = { uv: Float -> height / 2f - (uv - mid) / span * (height - 2 * margin) }

        val grid = Paint().apply { color = Color.rgb(225, 190, 190); strokeWidth = 1f }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.DKGRAY; textSize = 22f }
        var second = 0
        while (second * snapshot.sampleRateHz < samples.size) {
            val gx = x((second * snapshot.sampleRateHz).toFloat())
            canvas.drawLine(gx, margin, gx, height - margin, grid)
            canvas.drawText("$second s", gx + 4f, height - 12f, text)
            second++
        }
        val eventIndex = (snapshot.eventTimeMs - snapshot.startMs) * snapshot.sampleRateHz / 1000f
        if (eventIndex in 0f..(samples.size - 1).toFloat()) {
            val marker = Paint().apply { color = Color.rgb(230, 120, 30); strokeWidth = 3f }
            canvas.drawLine(x(eventIndex), margin, x(eventIndex), height - margin, marker)
        }
        val path = Path()
        for (i in samples.indices) {
            if (i == 0) path.moveTo(x(0f), y(samples[0].toFloat())) else path.lineTo(x(i.toFloat()), y(samples[i].toFloat()))
        }
        canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; strokeWidth = 2.5f; style = Paint.Style.STROKE })
        val peak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(210, 40, 60) }
        for (p in RPeakDetector.detect(samples, snapshot.sampleRateHz)) {
            canvas.drawCircle(x(p.toFloat()), y(samples[p].toFloat()), 6f, peak)
        }
        canvas.drawText(
            "${String.format(java.util.Locale.GERMANY, "%.1f", span / 1000f)} mV Spanne · ${snapshot.sampleRateHz} Hz · HF ${snapshot.heartRate ?: "–"} bpm · ${snapshot.powerW ?: "–"} W",
            margin, 28f, text,
        )
    }
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
    bitmap.recycle()
    return out.toByteArray()
}
