package de.ergcockpit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.ecg.EcgSnapshot
import de.ergcockpit.core.ecg.RPeakDetector
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.metrics.DfaPoint
import de.ergcockpit.core.metrics.RegressionLine
import de.ergcockpit.core.metrics.ThresholdRegression
import de.ergcockpit.ride.ChartData
import kotlin.math.max
import kotlin.math.min

/** Ein Abschnitt des geplanten Leistungsverlaufs. `fromW`/`toW` sind NaN bei freier Fahrt. */
data class PlanSegment(val fromS: Int, val toS: Int, val fromW: Float, val toW: Float, val zone: Int?)

/**
 * Geplanter Verlauf ab einer Stelle im Workout, auf die Zeitachse der Fahrt gelegt.
 *
 * @param atS Zeitpunkt der Fahrt, an dem der Rest des Plans beginnt
 * @param currentStepDurationS tatsächliche Dauer des laufenden Schritts (nach ±1 min)
 */
fun planFrom(
    workout: Workout,
    athlete: AthleteProfile,
    atS: Int = 0,
    stepIndex: Int = 0,
    elapsedInStepS: Int = 0,
    currentStepDurationS: Int? = null,
): List<PlanSegment> {
    val out = ArrayList<PlanSegment>()
    var t = atS
    for (i in stepIndex until workout.steps.size) {
        val step = workout.steps[i]
        val duration = if (i == stepIndex) currentStepDurationS ?: step.durationS else step.durationS
        val offset = if (i == stepIndex) elapsedInStepS.coerceAtMost(duration) else 0
        // Schritte ohne festes Ende (freies ERG) bekommen eine Anzeigebreite von zehn Minuten
        val remaining = if (step.openEnded || duration <= 0) 600 else duration - offset
        if (remaining <= 0) continue
        val from = step.targetW(offset.toDouble(), athlete.ftpW, max(duration, 1))
        val to = step.targetW((offset + remaining).toDouble(), athlete.ftpW, max(duration, 1))
        val mean = if (from != null && to != null) (from + to) / 2 else null
        out += PlanSegment(t, t + remaining, from?.toFloat() ?: Float.NaN, to?.toFloat() ?: Float.NaN, mean?.let(athlete::powerZone))
        t += remaining
    }
    return out
}

private fun DrawScope.planArea(segments: List<PlanSegment>, x: (Float) -> Float, y: (Float) -> Float, alpha: Float) {
    val base = y(0f)
    for (s in segments) {
        val left = x(s.fromS.toFloat())
        val right = x(s.toS.toFloat())
        if (s.fromW.isNaN() || s.toW.isNaN()) {
            drawRect(Palette.Outline.copy(alpha = alpha), Offset(left, y(60f)), Size(right - left, base - y(60f)))
            continue
        }
        val path = Path().apply {
            moveTo(left, base)
            lineTo(left, y(s.fromW))
            lineTo(right, y(s.toW))
            lineTo(right, base)
            close()
        }
        drawPath(path, Palette.zone(s.zone).copy(alpha = alpha))
    }
}

/** Kleines Leistungsprofil eines Workouts (Vorschau). */
@Composable
fun WorkoutProfile(workout: Workout, athlete: AthleteProfile, modifier: Modifier = Modifier) {
    val segments = remember(workout, athlete) { planFrom(workout, athlete) }
    Canvas(modifier) {
        if (segments.isEmpty()) return@Canvas
        val total = segments.last().toS.toFloat()
        val top = max(athlete.ftpW * 1.2f, segments.maxOf { max(it.fromW.orZero(), it.toW.orZero()) } * 1.08f)
        val x = { s: Float -> s / total * size.width }
        val y = { w: Float -> size.height * (1f - w / top) }
        planArea(segments, x, y, alpha = 0.85f)
        drawLine(Palette.TextDim.copy(alpha = 0.5f), Offset(0f, y(athlete.ftpW.toFloat())), Offset(size.width, y(athlete.ftpW.toFloat())),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
    }
}

private fun Float.orZero() = if (isNaN()) 0f else this

private fun DrawScope.series(seconds: IntArray, values: FloatArray, x: (Float) -> Float, y: (Float) -> Float, color: Color, width: Float) {
    val path = Path()
    var open = false
    for (i in values.indices) {
        val v = values[i]
        if (v.isNaN()) {
            open = false
            continue
        }
        val px = x(seconds[i].toFloat())
        val py = y(v)
        if (open) path.lineTo(px, py) else path.moveTo(px, py)
        open = true
    }
    drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.label(measurer: TextMeasurer, text: String, at: Offset, color: Color, alignRight: Boolean = false) {
    val layout = measurer.measure(text, TextStyle(color = color, fontSize = 11.sp, fontFeatureSettings = "tnum"))
    val x = if (alignRight) at.x - layout.size.width else at.x
    drawText(layout, topLeft = Offset(x.coerceIn(0f, max(0f, size.width - layout.size.width)), at.y.coerceIn(0f, max(0f, size.height - layout.size.height))))
}

/** Kurzname einer Ereignismarke für die Beschriftung im Diagramm. */
fun markerShort(kind: MarkerKind): String = when (kind) {
    MarkerKind.SIGH -> "Seufzer"
    MarkerKind.BREATH_HOLD -> "Atem"
    MarkerKind.DRINK -> "Trinken"
    MarkerKind.METRONOME_ON -> "Metr. an"
    MarkerKind.METRONOME_OFF -> "Metr. aus"
}

/**
 * Zusätze zur α1-Linie: ausgeschlossene HF-Einbrüche als schwach schattierte Bänder, Extraschläge als rote
 * Striche am oberen Rand, Hilfslinien bei 0,75 und 0,5 und die Ereignismarken als gepunktete Linien.
 */
private fun DrawScope.alphaOverlay(
    chart: ChartData,
    x: (Float) -> Float,
    yAlpha: (Float) -> Float,
    measurer: TextMeasurer,
) {
    val minWidth = 1.5.dp.toPx()
    for (r in chart.transients) {
        val left = x(r.start)
        drawRect(Palette.Alpha.copy(alpha = 0.14f), Offset(left, 0f), Size(max(x(r.endInclusive) - left, minWidth), size.height))
    }
    for ((a, name, c) in listOf(Triple(0.75f, "0,75", Palette.Ok), Triple(0.5f, "0,50", Palette.Warn))) {
        drawLine(c.copy(alpha = 0.6f), Offset(0f, yAlpha(a)), Offset(size.width, yAlpha(a)), strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx())))
    }
    val tick = 9.dp.toPx()
    for (s in chart.extraBeats) drawLine(Palette.Error, Offset(x(s), 0f), Offset(x(s), tick), strokeWidth = 2.dp.toPx())
    for ((s, kind) in chart.markers) {
        drawLine(Palette.Text.copy(alpha = 0.75f), Offset(x(s), tick), Offset(x(s), size.height), strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
        label(measurer, markerShort(kind), Offset(x(s) + 3f, tick + 2f), Palette.Text)
    }
}

/**
 * Hauptdiagramm des Cockpits: links von der Jetzt-Linie der gefahrene Verlauf (Soll, Leistung,
 * Herzfrequenz, DFA a1 – final, am Ende vorläufig gedimmt), rechts davon der Rest des Plans.
 */
@Composable
fun RideChart(
    chart: ChartData,
    plan: List<PlanSegment>,
    elapsedS: Int,
    athlete: AthleteProfile,
    hrLimitBpm: Int?,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        val totalS = max(max(plan.lastOrNull()?.toS ?: 0, elapsedS), 300).toFloat()
        var maxW = athlete.ftpW * 1.25f
        for (s in plan) maxW = max(maxW, max(s.fromW.orZero(), s.toW.orZero()) * 1.1f)
        for (v in chart.power) if (!v.isNaN()) maxW = max(maxW, v * 1.05f)
        val hrMin = 60f
        val hrMax = max(athlete.maxHr.toFloat(), 150f) + 5f
        val x = { s: Float -> s / totalS * size.width }
        val yPower = { w: Float -> size.height * (1f - w / maxW) }
        val yHr = { bpm: Float -> size.height * (1f - (bpm - hrMin) / (hrMax - hrMin)).coerceIn(0f, 1f) }
        val yAlpha = { a: Float -> size.height * (1f - (a / 1.5f).coerceIn(0f, 1f)) }

        // Raster: FTP-Linie und Zeitmarken
        val ftpY = yPower(athlete.ftpW.toFloat())
        drawLine(Palette.TextDim.copy(alpha = 0.45f), Offset(0f, ftpY), Offset(size.width, ftpY), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        label(measurer, "FTP ${athlete.ftpW}", Offset(4f, ftpY - 16.dp.toPx()), Palette.TextDim)
        val tick = when {
            totalS > 3 * 3600 -> 1800
            totalS > 5400 -> 900
            totalS > 1800 -> 600
            else -> 300
        }
        var t = tick
        while (t < totalS) {
            drawLine(Palette.Outline, Offset(x(t.toFloat()), 0f), Offset(x(t.toFloat()), size.height))
            label(measurer, formatDuration(t), Offset(x(t.toFloat()) + 4f, size.height - 14.dp.toPx()), Palette.TextDim)
            t += tick
        }

        planArea(plan, x, yPower, alpha = 0.38f)
        alphaOverlay(chart, x, yAlpha, measurer)

        // Gefahrener Teil: Soll als Fläche, darüber die Messwerte
        if (chart.size > 0) {
            val area = Path()
            var open = false
            var lastX = 0f
            for (i in 0 until chart.size) {
                val v = chart.target[i]
                val px = x(chart.seconds[i].toFloat())
                if (v.isNaN()) {
                    if (open) {
                        area.lineTo(lastX, yPower(0f))
                        area.close()
                        open = false
                    }
                    continue
                }
                if (!open) {
                    area.moveTo(px, yPower(0f))
                    open = true
                }
                area.lineTo(px, yPower(v))
                lastX = px
            }
            if (open) {
                area.lineTo(lastX, yPower(0f))
                area.close()
            }
            drawPath(area, Palette.Target.copy(alpha = 0.28f))
            series(chart.seconds, chart.target, x, yPower, Palette.Target, 1.5.dp.toPx())
            series(chart.seconds, chart.power, x, yPower, Palette.Power, 2.dp.toPx())
            series(chart.seconds, chart.heartRate, x, yHr, Palette.HeartRate, 2.dp.toPx())
            series(chart.seconds, chart.alpha1, x, yAlpha, Palette.Alpha, 1.5.dp.toPx())
            series(chart.seconds, chart.alpha1Provisional, x, yAlpha, Palette.Alpha.copy(alpha = 0.4f), 1.5.dp.toPx())
        }

        if (hrLimitBpm != null) {
            val ly = yHr(hrLimitBpm.toFloat())
            drawLine(Palette.HeartRate.copy(alpha = 0.7f), Offset(0f, ly), Offset(size.width, ly), strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f)))
            label(measurer, "HR+ $hrLimitBpm", Offset(size.width - 4f, ly - 16.dp.toPx()), Palette.HeartRate, alignRight = true)
        }

        val nowX = x(elapsedS.toFloat())
        drawLine(Palette.Text, Offset(nowX, 0f), Offset(nowX, size.height), strokeWidth = 1.5.dp.toPx())
    }
}

/**
 * DFA-α1-Verlauf der Analyse: eine Linie mit den finalen Werten (bei „ungültig“ Lücke), Hilfslinien bei
 * 0,75 und 0,5, ausgeschlossene Einbrüche schattiert, Extraschläge als Striche, Ereignismarken.
 */
@Composable
fun AlphaChart(chart: ChartData, modifier: Modifier = Modifier, highlight: IntRange? = null) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        if (chart.size == 0) return@Canvas
        val total = max(chart.seconds.last(), 1).toFloat()
        val x = { s: Float -> s / total * size.width }
        val aMin = 0.2f
        val aMax = 1.6f
        val y = { a: Float -> size.height * (1f - ((a - aMin) / (aMax - aMin)).coerceIn(0f, 1f)) }
        if (highlight != null) {
            drawRect(Palette.Text.copy(alpha = 0.08f), Offset(x(highlight.first.toFloat()), 0f), Size(x(highlight.last.toFloat()) - x(highlight.first.toFloat()), size.height))
        }
        val tick = if (total > 5400) 900 else if (total > 1800) 600 else 300
        var t = tick
        while (t < total) {
            drawLine(Palette.Outline, Offset(x(t.toFloat()), 0f), Offset(x(t.toFloat()), size.height))
            label(measurer, formatDuration(t), Offset(x(t.toFloat()) + 4f, size.height - 14.dp.toPx()), Palette.TextDim)
            t += tick
        }
        alphaOverlay(chart, x, y, measurer)
        series(chart.seconds, chart.alpha1, x, y, Palette.Alpha, 2.dp.toPx())
        series(chart.seconds, chart.alpha1Provisional, x, y, Palette.Alpha.copy(alpha = 0.4f), 2.dp.toPx())
        thresholdLabelsLeft(measurer, y)
    }
}

/**
 * Beschriftung der Hilfslinien 0,75 und 0,5 am linken Rand, über der Linie gezeichnet: Dort liegt fast immer
 * keine α1-Kurve (das erste Fenster ist erst nach 2 min fertig); ein Hintergrund in Diagrammfarbe hält sie
 * auch bei langen Fahrten lesbar. Rechts lagen sie über dem Fahrtende und verdeckten die Kurve.
 */
private fun DrawScope.thresholdLabelsLeft(measurer: TextMeasurer, yAlpha: (Float) -> Float) {
    val pad = 3.dp.toPx()
    for ((a, name, c) in listOf(Triple(0.75f, "0,75", Palette.Ok), Triple(0.5f, "0,50", Palette.Warn))) {
        val layout = measurer.measure("α1 $name", TextStyle(color = c, fontSize = 11.sp, fontFeatureSettings = "tnum"))
        val top = (yAlpha(a) - layout.size.height - pad).coerceIn(0f, max(0f, size.height - layout.size.height))
        drawRoundRect(
            Palette.Background.copy(alpha = 0.85f), Offset(0f, top - 1f),
            Size(layout.size.width + 2 * pad, layout.size.height + 2f), CornerRadius(3.dp.toPx()),
        )
        drawText(layout, topLeft = Offset(pad, top))
    }
}

/** Eine Messreihe für [LineChart]; jede Reihe bringt ihren eigenen Wertebereich mit. */
class Series(val values: FloatArray, val color: Color, val min: Float, val max: Float, val width: Float = 1.6f)

/** Verlaufsdiagramm der Analyse: mehrere Reihen über der Zeit, optional mit markiertem Bereich. */
@Composable
fun LineChart(seconds: IntArray, series: List<Series>, modifier: Modifier = Modifier, highlight: IntRange? = null) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        if (seconds.isEmpty()) return@Canvas
        val total = max(seconds.last(), 1).toFloat()
        val x = { s: Float -> s / total * size.width }
        if (highlight != null) {
            drawRect(Palette.Text.copy(alpha = 0.08f), Offset(x(highlight.first.toFloat()), 0f), Size(x(highlight.last.toFloat()) - x(highlight.first.toFloat()), size.height))
        }
        val tick = if (total > 5400) 900 else if (total > 1800) 600 else 300
        var t = tick
        while (t < total) {
            drawLine(Palette.Outline, Offset(x(t.toFloat()), 0f), Offset(x(t.toFloat()), size.height))
            label(measurer, formatDuration(t), Offset(x(t.toFloat()) + 4f, size.height - 14.dp.toPx()), Palette.TextDim)
            t += tick
        }
        for (s in series) {
            val span = max(s.max - s.min, 1e-6f)
            series(seconds, s.values, x, { v -> size.height * (1f - ((v - s.min) / span).coerceIn(0f, 1f)) }, s.color, s.width.dp.toPx())
        }
    }
}

/**
 * DFA-a1 gegen Herzfrequenz oder Leistung mit Regressionsgerade. Die Schnittpunkte mit 0,75 und
 * 0,5 sind die Schätzungen für die erste und zweite Schwelle.
 */
@Composable
fun DfaScatter(
    points: List<DfaPoint>,
    line: RegressionLine?,
    xOf: (DfaPoint) -> Double,
    unit: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    Canvas(modifier) {
        if (points.isEmpty()) return@Canvas
        val xs = points.map(xOf)
        var xMin = xs.min()
        var xMax = xs.max()
        if (line != null) {
            for (alpha in listOf(ThresholdRegression.VT1_ALPHA, ThresholdRegression.VT2_ALPHA)) {
                val at = line.xAt(alpha)
                if (at.isFinite() && at > xMin * 0.5 && at < xMax * 1.5) {
                    xMin = min(xMin, at)
                    xMax = max(xMax, at)
                }
            }
        }
        val pad = max((xMax - xMin) * 0.06, 1.0)
        xMin -= pad
        xMax += pad
        val aMin = 0.2f
        val aMax = 1.6f
        val x = { v: Double -> ((v - xMin) / (xMax - xMin)).toFloat() * size.width }
        val y = { a: Float -> size.height * (1f - (a - aMin) / (aMax - aMin)) }

        for ((alpha, name, c) in listOf(Triple(0.75f, "0,75", Palette.Ok), Triple(0.5f, "0,50", Palette.Warn))) {
            drawLine(c.copy(alpha = 0.7f), Offset(0f, y(alpha)), Offset(size.width, y(alpha)), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
            label(measurer, name, Offset(4f, y(alpha) - 15.dp.toPx()), c)
        }
        for (p in points) {
            drawCircle(color.copy(alpha = 0.75f), 3.dp.toPx(), Offset(x(xOf(p)), y(p.alpha1.toFloat().coerceIn(aMin, aMax))))
        }
        if (line != null) {
            val y0 = (line.intercept + line.slope * xMin).toFloat()
            val y1 = (line.intercept + line.slope * xMax).toFloat()
            drawLine(Palette.Text, Offset(0f, y(y0)), Offset(size.width, y(y1)), strokeWidth = 1.5.dp.toPx())
            for ((alpha, c) in listOf(ThresholdRegression.VT1_ALPHA to Palette.Ok, ThresholdRegression.VT2_ALPHA to Palette.Warn)) {
                val at = line.xAt(alpha)
                if (at.isFinite() && at in xMin..xMax) {
                    drawLine(c, Offset(x(at), y(alpha.toFloat())), Offset(x(at), size.height), strokeWidth = 1.dp.toPx())
                    label(measurer, "${formatNumber(at)} $unit", Offset(x(at) + 4f, size.height - 15.dp.toPx()), c)
                }
            }
        }
        label(measurer, "${formatNumber(xMin)} $unit", Offset(4f, 2f), Palette.TextDim)
        label(measurer, "${formatNumber(xMax)} $unit", Offset(size.width - 4f, 2f), Palette.TextDim, alignRight = true)
    }
}

/**
 * EKG-Ausschnitt mit Zoom (zwei Finger) und Verschieben. Erkannte R-Zacken sind markiert, die
 * Mitte des Ausschnitts – der Auslöser – ist als Linie eingezeichnet.
 */
@Composable
fun EcgView(snapshot: EcgSnapshot, modifier: Modifier = Modifier) {
    var zoom by remember(snapshot) { mutableFloatStateOf(1f) }
    var center by remember(snapshot) { mutableFloatStateOf(0.5f) }
    val peaks = remember(snapshot) { RPeakDetector.detect(snapshot.samplesUv, snapshot.sampleRateHz) }
    val measurer = rememberTextMeasurer()
    Canvas(
        modifier.pointerInput(snapshot) {
            detectTransformGestures { _, pan, gestureZoom, _ ->
                zoom = (zoom * gestureZoom).coerceIn(1f, 12f)
                center = (center - pan.x / size.width / zoom).coerceIn(0.5f / zoom, 1f - 0.5f / zoom)
            }
        },
    ) {
        val samples = snapshot.samplesUv
        if (samples.size < 2) return@Canvas
        val visible = samples.size / zoom
        val first = ((center * samples.size) - visible / 2).coerceIn(0f, samples.size - visible)
        val from = first.toInt()
        val to = min(samples.size - 1, (first + visible).toInt() + 1)
        var lo = Int.MAX_VALUE
        var hi = Int.MIN_VALUE
        for (i in from..to) {
            lo = min(lo, samples[i])
            hi = max(hi, samples[i])
        }
        val span = max(hi - lo, 200).toFloat()
        val mid = (hi + lo) / 2f
        val x = { i: Float -> (i - first) / visible * size.width }
        val y = { uv: Float -> size.height / 2 - (uv - mid) / span * size.height * 0.84f }

        // Zeitraster: 1 s, bei starkem Zoom 0,2 s
        val gridS = if (visible / snapshot.sampleRateHz > 4f) 1f else 0.2f
        var g = (first / snapshot.sampleRateHz / gridS).toInt() * gridS
        while (g * snapshot.sampleRateHz <= to) {
            val gx = x(g * snapshot.sampleRateHz)
            if (gx >= 0f) drawLine(Palette.Outline, Offset(gx, 0f), Offset(gx, size.height))
            g += gridS
        }
        val eventIndex = (snapshot.eventTimeMs - snapshot.startMs) * snapshot.sampleRateHz / 1000f
        if (eventIndex in first..(first + visible)) {
            drawLine(Palette.Warn, Offset(x(eventIndex), 0f), Offset(x(eventIndex), size.height), strokeWidth = 1.5.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
            label(measurer, "Auslöser", Offset(x(eventIndex) + 4f, 2f), Palette.Warn)
        }
        val path = Path()
        for (i in from..to) {
            val px = x(i.toFloat())
            val py = y(samples[i].toFloat())
            if (i == from) path.moveTo(px, py) else path.lineTo(px, py)
        }
        drawPath(path, Palette.Ok, style = Stroke(1.6.dp.toPx(), join = StrokeJoin.Round))
        for (p in peaks) {
            if (p in from..to) drawCircle(Palette.HeartRate, 3.dp.toPx(), Offset(x(p.toFloat()), y(samples[p].toFloat())))
        }
        label(measurer, "${formatNumber(span / 1000.0, 1)} mV · ${formatNumber(visible / snapshot.sampleRateHz.toDouble(), 1)} s", Offset(size.width - 4f, size.height - 15.dp.toPx()), Palette.TextDim, alignRight = true)
    }
}
