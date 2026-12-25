package de.ergcockpit.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Adjust
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.control.LimiterState
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.DfaBand
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.QualityReason
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.core.workout.StepTarget
import de.ergcockpit.data.AppSettings
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// ---------------------------------------------------------------------------------------------------------------
// Modell: Jeder Messwert wird einmal beschrieben und kann dann als Karte, flache Karte oder im Ring stehen.
// ---------------------------------------------------------------------------------------------------------------

/** Messwerte, die in der Mitte im Ring stehen können. */
internal enum class Metric { POWER, HEART, CADENCE, ALPHA }

/** Eine Nebenzeile: Bezeichnung gedimmt, Wert kräftig. */
internal class Line(val label: String, val value: String = "", val color: Color = Palette.TextDim, val valueColor: Color = Palette.Text)

/** Kleine farbige Marke (Zone, Qualität, Zustand). */
internal class Chip(val text: String, val color: Color)

/**
 * Balken einer Karte: Abschnitte von 0 bis 1, dazu eine Marke (aktueller Wert) und ein Strich (Ziel, Grenze).
 *
 * @param gapped Abschnitte stehen einzeln mit Lücke (Zonen); sonst liegen sie übereinander (Spur + Füllung)
 */
internal class Bar(
    val segments: List<Segment>,
    val marker: Float? = null,
    val tick: Float? = null,
    val tickColor: Color = Palette.Text,
    val gapped: Boolean = false,
) {
    class Segment(val from: Float, val to: Float, val color: Color)
}

/** Alles, was eine Karte oder der Ring von einem Messwert zeigt. [metric] ist `null` bei der Zeitkarte. */
internal class MetricView(
    val metric: Metric?,
    val icon: ImageVector,
    val tint: Color,
    val title: String,
    val value: String,
    val valueColor: Color,
    val unit: String,
    val chip: Chip?,
    val bar: Bar,
    /** hohe Karte: bis zu drei Zeilen */
    val cardLines: List<Line>,
    /** flache Karte: die zwei wichtigsten Zeilen */
    val flatLines: List<Line>,
    /** Ring: Zeile unter dem Wert (Einheit und Ziel) */
    val ringUnit: Line = Line(""),
    /** Ring: bis zu zwei weitere Zeilen */
    val ringLines: List<Line> = emptyList(),
    /** Warnrand der Karte (HR+ greift gerade ein) */
    val warn: Color? = null,
)

/** Ein Nebenwert der Liste „Werte“. */
internal class DetailValue(val label: String, val value: String, val unit: String = "")

internal fun limiterText(state: LimiterState): String = when (state) {
    LimiterState.OFF -> "aus"
    LimiterState.IDLE -> "bereit"
    LimiterState.REDUCING -> "drosselt"
    LimiterState.HOLDING -> "hält"
    LimiterState.RECOVERING -> "hebt an"
    LimiterState.BOOSTING -> "hebt an"
    LimiterState.AT_CEILING -> "am Maximum"
    LimiterState.AT_FLOOR -> "am Minimum"
    LimiterState.FROZEN -> "kein Puls"
}

/** Woher die HF-Grenze stammt, in Kurzform für Taste und Blatt „Mehr“. */
internal fun hrLimitOrigin(state: RideState): String = when (state.hrLimitSource) {
    HrLimitSource.ZONE -> "Z${state.hrLimitZone ?: "?"}"
    HrLimitSource.WORKOUT -> "Plan"
    HrLimitSource.MANUAL -> "fest"
    HrLimitSource.NO_LIMIT -> "Auto"
    HrLimitSource.RECOVERY -> "Z1"
}

internal fun hrLimitValue(state: RideState, settings: AppSettings): String = when (state.hrLimitSource) {
    HrLimitSource.ZONE, HrLimitSource.WORKOUT -> {
        val offset = settings.hrLimitOffsetBpm
        if (offset == 0) "${state.hrLimitBpm} bpm" else "${state.hrLimitBpm} (${if (offset > 0) "+" else "−"}${abs(offset)})"
    }
    HrLimitSource.MANUAL -> "${state.hrLimitBpm} bpm"
    HrLimitSource.NO_LIMIT -> "keine"
    HrLimitSource.RECOVERY -> "ruht"
}

/** Steigung einer freien Fahrt, auch bergab mit richtigem Minuszeichen */
internal fun gradeText(pct: Double?): String = "${formatNumber(pct, 1).replace('-', '−')} %"

/**
 * Ziel eines Schritts als Text. Das Soll kommt vom Player und enthält die eingestellte Leistungskorrektur – dieselbe
 * Zahl, die auch die Stimme ansagt.
 *
 * @param gradePct Steigung, gegen die der Schritt gerade gefahren wird; für einen kommenden steht sie noch nicht fest
 */
internal fun stepTarget(step: WorkoutStep, target: StepTarget?, gradePct: Double? = null): String {
    val parts = ArrayList<String>()
    parts += when {
        gradePct != null -> "Steigung ${gradeText(gradePct)}"
        step.free != null -> "ohne ERG"
        target == null -> "freie Fahrt"
        target.fromW != target.toW -> "${target.fromW} → ${target.toW} W"
        else -> "${target.fromW} W"
    }
    if (step.cadenceLow != null || step.cadenceHigh != null) {
        parts += listOfNotNull(step.cadenceLow, step.cadenceHigh).distinct().joinToString("–") + " rpm"
    }
    if (step.hrHighBpm != null) parts += "HF bis ${step.hrHighBpm}"
    return parts.joinToString(" · ")
}

private const val DIM = 0.28f

/** Zonenleiste: gleich breite Abschnitte, die aktuelle Zone leuchtet. */
private fun zoneBar(count: Int, active: Int?, marker: Float? = null, tick: Float? = null, tickColor: Color = Palette.Text): Bar = Bar(
    segments = (1..count).map { zone ->
        Bar.Segment((zone - 1f) / count, zone.toFloat() / count, Palette.zone(zone).copy(alpha = if (zone == active) 1f else DIM))
    },
    marker = marker, tick = tick, tickColor = tickColor, gapped = true,
)

/** Die Ränder des Abweichungsbalkens entsprechen ± diesem Anteil (nur Anzeigemaßstab, keine Toleranz). */
private const val DEVIATION_SPAN = 0.20f

/** Abweichung eines Werts von seinem Bezug (Mitte des Balkens). */
internal fun deviationBar(value: Double, reference: Double, color: Color): Bar {
    val marker = (0.5f + ((value - reference) / reference).toFloat() / (2 * DEVIATION_SPAN)).coerceIn(0f, 1f)
    return Bar(
        listOf(Bar.Segment(0f, 1f, Palette.Outline), Bar.Segment(min(0.5f, marker), max(0.5f, marker), color)),
        marker = marker, tick = 0.5f, tickColor = Palette.Target,
    )
}

/** Eingestellte Leistungskorrektur als Text („+2 % +5 W“); `null` ohne Korrektur. */
internal fun biasText(state: RideState): String? {
    val player = state.player ?: return null
    if (player.biasPercent == 0.0 && player.biasWatts == 0.0) return null
    return listOfNotNull(
        player.biasPercent.takeIf { it != 0.0 }?.let { "%+.0f %%".format(Locale.GERMANY, it) },
        player.biasWatts.takeIf { it != 0.0 }?.let { "%+.0f W".format(Locale.GERMANY, it) },
    ).joinToString(" ")
}

internal fun powerView(state: RideState): MetricView {
    val target = state.targetW
    val power = state.powerW
    val reduction = state.hrReductionW + state.dfaReductionW
    val bias = biasText(state)
    val stateTexts = listOfNotNull(
        when {
            reduction > 0 -> "Drossel −$reduction W"
            reduction < 0 -> "Anhebung +${-reduction} W"
            else -> null
        },
        if (state.softStartActive) "Sanftanlauf" else null,
    )
    val stateLine = stateTexts.takeIf { it.isNotEmpty() }?.let { Line(it.joinToString(" · "), color = if (reduction != 0) Palette.HeartRate else Palette.Accent) }
    val smooth = state.power3sW?.let { Line("3 s", "${formatNumber(it)} W") }
    // In den All-outs eines FTP-Tests gibt es kein Soll; dort steht der Mittelwert des laufenden Blocks
    val blockMean = blockMeanW(state)?.let { formatNumber(it) }
    val first = when {
        target != null -> Line("Soll", "$target W" + (bias?.let { " · $it" } ?: ""))
        blockMean != null -> Line("Ø Block", "$blockMean W")
        bias != null -> Line("Bias", bias)
        else -> null
    }
    val ringSmooth = when {
        state.power3sW != null -> Line("3 s", "${formatNumber(state.power3sW)} W" + (bias?.let { " · $it" } ?: ""))
        bias != null -> Line("Bias", bias)
        else -> null
    }
    val zoneColor = Palette.zone(state.powerZone)
    val bar = if (target != null && target > 0 && power != null) {
        deviationBar(power.toDouble(), target.toDouble(), zoneColor)
    } else {
        zoneBar(7, state.powerZone)
    }
    return MetricView(
        metric = Metric.POWER, icon = Icons.Rounded.Bolt, tint = Palette.Power, title = "Leistung",
        value = formatInt(power), valueColor = Palette.Text, unit = "W",
        chip = state.powerZone?.let { Chip("Zone $it", zoneColor) },
        bar = bar,
        cardLines = listOfNotNull(first, smooth, stateLine),
        flatLines = listOfNotNull(first, stateLine, smooth).take(2),
        ringUnit = if (target != null) Line("Watt · Soll", "$target") else if (blockMean != null) Line("Watt · Ø", blockMean) else Line("Watt"),
        // Im Sanftanlauf enthält das 3-s-Mittel noch den Stand davor; ohne die Zeile springt der Ring dort nicht
        ringLines = listOfNotNull(ringSmooth.takeIf { !state.softStartActive }, stateLine),
    )
}

/** Lage einer Herzfrequenz auf der Zonenleiste (0..1) samt Zonenzahl, aus den Zonengrenzen des Profils. */
private class HrScale(athlete: AthleteProfile) {
    private val edges: List<Int>

    init {
        val bounds = athlete.hrZones.filter { it < 999 }
        val low = min(athlete.restingHr, (bounds.firstOrNull() ?: athlete.restingHr) - 10)
        val high = max(athlete.maxHr, (bounds.lastOrNull() ?: athlete.maxHr) + 10)
        edges = listOf(low) + bounds + listOf(high)
    }

    val zones: Int get() = edges.size - 1

    fun position(bpm: Double): Float {
        val index = (0 until zones).firstOrNull { bpm <= edges[it + 1] } ?: return 1f
        val span = (edges[index + 1] - edges[index]).coerceAtLeast(1)
        return ((index + ((bpm - edges[index]) / span).coerceIn(0.0, 1.0)) / zones).toFloat()
    }
}

internal fun heartView(state: RideState, athlete: AthleteProfile): MetricView {
    val source = state.hrLimitSource
    val enabled = state.hrPlusEnabled
    // Im FTP-Test ruht HR+; eine Grenze im Bild ließe das Gegenteil vermuten
    val testing = state.ftpTest != null
    val hasLimit = enabled && !testing && (source == HrLimitSource.ZONE || source == HrLimitSource.WORKOUT || source == HrLimitSource.MANUAL)
    val throttling = state.hrReductionW != 0
    // Befund M8: Ohne Puls friert HR+ die Drosselung ein (vorsichtige Richtung); das soll sichtbar sein
    val frozen = state.hrPlusActive && state.hrPlusState == LimiterState.FROZEN
    val status = when {
        testing -> "im FTP-Test"
        frozen && state.hrReductionW > 0 -> "kein Puls · hält −${state.hrReductionW} W"
        state.hrPlusActive -> limiterText(state.hrPlusState)
        source == HrLimitSource.NO_LIMIT -> "keine Grenze"
        source == HrLimitSource.RECOVERY -> "Zone 1: ERG"
        else -> "Schritt: aus"
    }
    val statusColor = when {
        frozen -> Palette.Warn
        throttling -> Palette.HeartRate
        else -> Palette.Text
    }
    val average = when {
        state.smoothedHr != null && state.filteredRecently -> Line("Ø 8 s", "${formatNumber(state.smoothedHr)} · gefiltert", valueColor = Palette.Warn)
        state.smoothedHr != null -> Line("Ø 8 s", formatNumber(state.smoothedHr))
        state.filteredRecently -> Line("gefiltert", color = Palette.Warn)
        else -> null
    }
    val head = when {
        testing || source == HrLimitSource.RECOVERY -> "HR+ ruht"
        source == HrLimitSource.ZONE -> "HR+ ${state.hrLimitBpm} · Z${state.hrLimitZone ?: "?"}"
        source == HrLimitSource.WORKOUT -> "HR+ ${state.hrLimitBpm} · Plan"
        source == HrLimitSource.MANUAL -> "HR+ ${state.hrLimitBpm} fest"
        else -> "HR+ frei"
    }
    // Kurzform in einer Zeile für flache Karte und Ring; die hohe Karte zeigt Grenze und Zustand getrennt
    val combined = when {
        !enabled -> Line("HR+ aus")
        testing -> Line("HR+ ruht ·", "Test")
        state.hrPlusActive || hasLimit -> Line("HR+ ${state.hrLimitBpm} ·", status, valueColor = statusColor)
        source == HrLimitSource.RECOVERY -> Line("HR+ ruht ·", "Zone 1")
        else -> Line("HR+ frei ·", "ohne Grenze")
    }
    val scale = HrScale(athlete)
    return MetricView(
        metric = Metric.HEART, icon = Icons.Rounded.FavoriteBorder, tint = Palette.HeartRate, title = "Puls",
        value = formatInt(state.heartRate), valueColor = Palette.Text, unit = "bpm",
        chip = state.hrZone?.let { Chip("Zone $it", Palette.zone(it)) },
        bar = zoneBar(
            scale.zones, state.hrZone?.coerceAtMost(scale.zones),
            marker = state.heartRate?.let { scale.position(it.toDouble()) },
            tick = if (hasLimit) scale.position(state.hrLimitBpm.toDouble()) else null,
            tickColor = Palette.HeartRate,
        ),
        cardLines = if (enabled) {
            listOfNotNull(Line(head, color = Palette.HeartRate), Line(status, color = if (throttling) Palette.HeartRate else Palette.TextDim), average)
        } else {
            listOfNotNull(Line("HR+ aus"), average)
        },
        flatLines = listOfNotNull(combined, average),
        ringUnit = if (hasLimit) Line("bpm · Grenze", "${state.hrLimitBpm}") else Line("bpm"),
        ringLines = listOfNotNull(combined, average),
        warn = if (throttling) Palette.HeartRate else null,
    )
}

/** Anzeigebereich der Kadenzleiste ohne Zielvorgabe und Rand um ein Zielband (nur Maßstab) */
private const val CADENCE_MIN = 40f
private const val CADENCE_MAX = 130f
private const val CADENCE_MARGIN = 25f

internal fun cadenceView(state: RideState): MetricView {
    val step = state.player?.step
    val low = step?.cadenceLow
    val high = step?.cadenceHigh
    val rpm = state.cadenceRpm
    val targetText = listOfNotNull(low, high).distinct().joinToString("–").takeIf { it.isNotEmpty() }
    // „im Ziel“ nur bei einem echten Bereich: Für einen Einzelwert gibt das Workout keine Toleranz vor
    val chip = if (low != null && high != null && low < high && rpm != null) {
        when {
            rpm < low -> Chip("zu niedrig", Palette.Warn)
            rpm > high -> Chip("zu hoch", Palette.Warn)
            else -> Chip("im Ziel", Palette.Ok)
        }
    } else {
        null
    }
    val goal = targetText?.let { Line("Ziel", it) }
    // Atmung hat einen festen Platz: Die Engine hält den letzten gültigen Wert 15 s, danach „–“ statt einer verschwindenden Zeile
    val breathing = Line("Atmung", state.respirationRate?.let { "${formatNumber(it)}/min" } ?: "–")
    val speed = Line("Tempo", "${formatNumber(state.speedKmh, 1)} km/h")
    val bandLow = listOfNotNull(low, high).minOrNull()?.toFloat()
    val bandHigh = listOfNotNull(low, high).maxOrNull()?.toFloat()
    val from = if (bandLow != null) bandLow - CADENCE_MARGIN else CADENCE_MIN
    val to = if (bandHigh != null) bandHigh + CADENCE_MARGIN else CADENCE_MAX
    val at = { value: Float -> ((value - from) / (to - from)).coerceIn(0f, 1f) }
    val segments = ArrayList<Bar.Segment>()
    segments += Bar.Segment(0f, 1f, Palette.Outline)
    if (bandLow != null && bandHigh != null && bandHigh > bandLow) segments += Bar.Segment(at(bandLow), at(bandHigh), Palette.Cadence.copy(alpha = 0.6f))
    return MetricView(
        metric = Metric.CADENCE, icon = Icons.Rounded.Autorenew, tint = Palette.Cadence, title = "Kadenz",
        value = formatInt(rpm), valueColor = Palette.Text, unit = "rpm",
        chip = chip,
        bar = Bar(
            segments, marker = rpm?.let { at(it.toFloat()) },
            tick = if (bandLow != null && bandLow == bandHigh) at(bandLow) else null, tickColor = Palette.Cadence,
        ),
        cardLines = listOfNotNull(goal, breathing, speed),
        flatLines = listOfNotNull(goal, breathing, speed).take(2),
        ringUnit = if (targetText != null) Line("rpm · Ziel", targetText) else Line("rpm"),
        ringLines = listOf(breathing, speed),
    )
}

/** Anzeigebereich der α1-Leiste (wie die Diagramme, Befund N10); die Grenzen der Bänder sind die von [DfaBand]. */
private const val ALPHA_MIN = AlphaAxis.MIN
private const val ALPHA_MAX = AlphaAxis.MAX

internal fun alphaView(state: RideState): MetricView {
    val trend = when {
        state.alpha1 == null -> ""
        state.alpha1Trend > 0 -> "↗ steigend"
        state.alpha1Trend < 0 -> "↘ fallend"
        else -> "→ stabil"
    }
    // Qualität des vorläufigen Fensters: gut = Wert in der Bandfarbe, eingeschränkt = gedimmt, ungültig = „–“.
    // Die erste Zeile nennt bei gut den Trend, sonst den Grund (Kurzform; die Analyse zeigt den Verlauf).
    val quality = state.alpha1Quality
    val reason = state.alpha1Reasons.firstOrNull { it.lowersQuality }
    // Starker Atemrhythmus: Der Wert sagt nichts über die Belastung und bekommt deshalb weder Warnfarbe noch Band.
    val unreliable = quality == Alpha1Quality.LIMITED && state.alpha1Reasons.any { it is QualityReason.RhythmDominates && it.unreliable }
    val first = when (quality) {
        null, Alpha1Quality.GOOD -> trend.takeIf { it.isNotEmpty() }?.let { Line(it) }
        Alpha1Quality.LIMITED -> Line(reason?.shortText() ?: quality.label)
        Alpha1Quality.INVALID -> Line(reason?.shortText() ?: quality.label, color = Palette.Warn)
    }
    val guard = if (state.dfaGuardEnabled) {
        Line("Wächter", limiterText(state.dfaGuardState), valueColor = if (state.dfaReductionW > 0) Palette.HeartRate else Palette.Text)
    } else {
        null
    }
    val valueColor = when (quality.takeUnless { unreliable }) {
        Alpha1Quality.GOOD -> Palette.dfa(state.alpha1)
        // gedämpft, aber lesbar: ≥ 3,4 : 1 für alle Bandfarben (Großschrift, Befund N9)
        Alpha1Quality.LIMITED -> Palette.dfa(state.alpha1).copy(alpha = 0.72f)
        else -> Palette.TextDim
    }
    val shown = state.alpha1?.takeIf { quality != Alpha1Quality.INVALID && !unreliable }
    val band = shown?.let { DfaBand.of(it) }
    val at = { value: Float -> ((value - ALPHA_MIN) / (ALPHA_MAX - ALPHA_MIN)).coerceIn(0f, 1f) }
    val bands = listOf(
        Triple(DfaBand.SEVERE, ALPHA_MIN, 0.5f), Triple(DfaBand.THRESHOLD, 0.5f, 0.75f),
        Triple(DfaBand.TRANSITION, 0.75f, 1.0f), Triple(DfaBand.AEROBIC, 1.0f, ALPHA_MAX),
    )
    val colorOf = { b: DfaBand ->
        when (b) {
            DfaBand.AEROBIC -> Palette.Ok
            DfaBand.TRANSITION -> Palette.Transition
            DfaBand.THRESHOLD -> Palette.Warn
            DfaBand.SEVERE -> Palette.Error
        }
    }
    return MetricView(
        metric = Metric.ALPHA, icon = Icons.Rounded.Timeline, tint = Palette.Alpha, title = "DFA α1",
        value = if (quality == Alpha1Quality.INVALID) "–" else formatNumber(state.alpha1, 2), valueColor = valueColor, unit = "",
        chip = quality?.let {
            Chip(
                if (unreliable) "ohne Aussage" else it.label,
                when (it) {
                    Alpha1Quality.GOOD -> Palette.Ok
                    Alpha1Quality.LIMITED -> if (unreliable) Palette.TextDim else Palette.Transition
                    Alpha1Quality.INVALID -> Palette.Warn
                },
            )
        },
        bar = Bar(
            bands.map { (b, lo, hi) -> Bar.Segment(at(lo), at(hi), colorOf(b).copy(alpha = if (b == band) 1f else DIM)) },
            marker = shown?.let { at(it.toFloat()) }, gapped = true,
        ),
        cardLines = listOfNotNull(first, guard),
        flatLines = listOfNotNull(first, guard),
        ringUnit = first ?: Line(""),
        ringLines = listOfNotNull(guard),
    )
}

/** Zeitkarte: Name und Restzeit des laufenden Abschnitts, sein Ziel und was danach kommt. */
internal fun timeView(state: RideState): MetricView {
    val player = state.player
    val step = player?.step
    val next = player?.nextStep
    val running = state.status == PlayerStatus.RUNNING
    val current = step?.let { Line(stepTarget(it, player.stepTarget, player.gradePct)) }
    val following = next?.let { "${stepTarget(it, player.nextTarget)} · ${formatDuration(it.durationS)}" } ?: ""
    val duration = player?.stepDurationS
    val progress = if (player != null && duration != null && duration > 0) (player.elapsedInStepS.toFloat() / duration).coerceIn(0f, 1f) else 0f
    return MetricView(
        metric = null, icon = Icons.Rounded.Timer, tint = Palette.TextDim,
        title = if (state.status == PlayerStatus.FINISHED) "Beendet" else step?.name ?: "",
        value = formatDuration(player?.remainingInStepS ?: player?.elapsedInStepS),
        valueColor = if ((player?.remainingInStepS ?: 99) <= 5 && running) Palette.Warn else Palette.Text,
        unit = "",
        chip = when (state.status) {
            PlayerStatus.READY -> Chip("bereit", Palette.Accent)
            PlayerStatus.PAUSED -> Chip("Pause", Palette.Power)
            PlayerStatus.FINISHED -> Chip("beendet", Palette.TextDim)
            PlayerStatus.RUNNING -> null
        },
        bar = Bar(listOf(Bar.Segment(0f, 1f, Palette.Outline), Bar.Segment(0f, progress, Palette.Accent))),
        cardLines = when {
            next != null -> listOfNotNull(current, Line("danach", next.name), Line(following))
            step != null -> listOfNotNull(current, Line("letzter Schritt"))
            else -> emptyList()
        },
        flatLines = when {
            // flach ist neben der Restzeit wenig Platz: Ziel und Dauer des nächsten Schritts statt seines Namens, der
            // sonst abgeschnitten wird (der Name steht in der hohen Karte)
            next != null -> listOfNotNull(current, Line("→", following))
            step != null -> listOfNotNull(current, Line("letzter Schritt"))
            else -> emptyList()
        },
    )
}

/** Die vierzehn Nebenwerte der Taste „Werte“, in zwei gleich langen Listen. */
internal fun detailValues(state: RideState): Pair<List<DetailValue>, List<DetailValue>> = Pair(
    listOf(
        DetailValue("Distanz", formatNumber(state.distanceKm, 2), "km"),
        DetailValue("Tempo", formatNumber(state.speedKmh, 1), "km/h"),
        DetailValue("Fahrzeit", formatDuration(state.player?.totalElapsedS)),
        DetailValue("Restzeit", formatDuration(state.player?.totalRemainingS)),
        DetailValue("Runde ${state.lapIndex + 1}", formatDuration(state.lapElapsedS)),
        DetailValue("Ø Leistung", formatNumber(state.avgPowerW), "W"),
        DetailValue("NP", formatNumber(state.normalizedPowerW), "W"),
    ),
    listOf(
        DetailValue("10 s", formatNumber(state.power10sW), "W"),
        DetailValue("IF", formatNumber(state.intensityFactor, 2)),
        DetailValue("TSS", formatNumber(state.tss)),
        DetailValue("Arbeit", formatNumber(state.workKj), "kJ"),
        DetailValue("Pw:Hr", state.decouplingPct?.let { formatNumber(it, 1) } ?: "–", if (state.decouplingPct != null) "%" else ""),
        DetailValue("HR+ aktiv", formatDuration(state.throttledSeconds)),
        DetailValue("EKG", "${state.snapshotCount}"),
    ),
)

// ---------------------------------------------------------------------------------------------------------------
// Bausteine
// ---------------------------------------------------------------------------------------------------------------

/** Höhe eines Zeilenplatzes als Vielfaches der Schriftgröße (natürliche Zeilenhöhe der Schrift) */
private const val LINE_SLOT = 1.2f

/** Schriftstil der Nebenzeilen: Tabellenziffern, etwas Luft zwischen den Zeilen. */
private fun lineStyle(size: TextUnit, weight: FontWeight = FontWeight.Medium) = numberStyle(size, weight).copy(lineHeight = safeTextSize(size) * 1.36f)

@Composable
internal fun LineText(line: Line, size: TextUnit, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Start) {
    FitText(
        buildAnnotatedString {
            withStyle(SpanStyle(color = line.color)) { append(line.label) }
            if (line.value.isNotEmpty()) {
                if (line.label.isNotEmpty()) append(" ")
                withStyle(SpanStyle(color = line.valueColor, fontWeight = FontWeight.SemiBold)) { append(line.value) }
            }
        },
        lineStyle(size), modifier, align,
    )
}

@Composable
internal fun ChipLabel(chip: Chip, size: TextUnit = 12.sp) {
    Text(
        chip.text,
        Modifier
            .clip(RoundedCornerShape(Radius.Chip))
            .background(Palette.tinted(chip.color, 0.2f, Palette.Surface))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        color = chip.color, style = lineStyle(size, FontWeight.Bold), maxLines = 1, softWrap = false,
    )
}

@Composable
internal fun MetricBar(bar: Bar, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(14.dp)) {
        val track = 7.dp.toPx()
        val top = (size.height - track) / 2
        val round = CornerRadius(track / 2)
        val gap = if (bar.gapped) 3.dp.toPx() else 0f
        for (s in bar.segments) {
            val left = s.from * size.width + if (s.from > 0f) gap / 2 else 0f
            val right = s.to * size.width - if (s.to < 1f) gap / 2 else 0f
            if (right - left < 1f) continue
            drawRoundRect(s.color, Offset(left, top), Size(right - left, track), round)
        }
        bar.tick?.let {
            val x = (it * size.width).coerceIn(1.dp.toPx(), size.width - 1.dp.toPx())
            drawLine(bar.tickColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        }
        bar.marker?.let {
            val w = 5.dp.toPx()
            val x = (it * size.width).coerceIn(w / 2, size.width - w / 2)
            // dunkler Saum, damit die Marke auch auf hellen Abschnitten klar absteht
            drawRoundRect(Palette.Surface, Offset(x - w / 2 - 2.dp.toPx(), 0f), Size(w + 4.dp.toPx(), size.height), CornerRadius(w))
            drawRoundRect(Palette.Text, Offset(x - w / 2, 0f), Size(w, size.height), CornerRadius(w / 2))
        }
    }
}

@Composable
private fun CardHeader(view: MetricView, swappable: Boolean, noteMark: Boolean, size: TextUnit) {
    Row(Modifier.fillMaxWidth().height(24.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Icon(view.icon, contentDescription = null, tint = view.tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(7.dp))
            FitText(view.title, lineStyle(size, FontWeight.SemiBold).copy(color = Palette.TextDim), Modifier.weight(1f, fill = false))
            // kleines Zeichen: Diese Karte lässt sich antippen (Wert in den Ring holen bzw. Bemerkung zeigen)
            if (swappable || noteMark) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Rounded.Adjust, contentDescription = null, tint = Palette.TextFaint, modifier = Modifier.size(14.dp))
            }
        }
        view.chip?.let {
            Spacer(Modifier.width(8.dp))
            ChipLabel(it)
        }
    }
}

/** Platzhalter eines fehlenden Messwerts: dünn und gedimmt, damit kein dicker Balken auf der Karte steht. */
private const val NO_VALUE = "–"

private fun valueStyle(view: MetricView, size: TextUnit) =
    if (view.value == NO_VALUE) numberStyle(size, FontWeight.Normal, Palette.TextFaint) else numberStyle(size, FontWeight.ExtraBold, view.valueColor)

@Composable
private fun ValueText(view: MetricView, size: TextUnit) {
    Row {
        Text(view.value, Modifier.alignByBaseline(), style = valueStyle(view, size), maxLines = 1, softWrap = false)
        if (view.unit.isNotEmpty()) {
            Text(" ${view.unit}", Modifier.alignByBaseline(), style = numberStyle(size * 0.34f, FontWeight.SemiBold, Palette.TextDim), maxLines = 1, softWrap = false)
        }
    }
}

/**
 * Karte eines Messwerts. Alle Karten sind gleich aufgebaut – Kopf, Wert, Balken, Nebenzeilen –, damit das Cockpit
 * ruhig und symmetrisch bleibt; die Zeilenplätze sind fest, leere Plätze bleiben frei.
 *
 * @param flat flache Form: Wert links, Nebenzeilen rechts, kein Balken
 * @param lines Zahl der Nebenzeilen (hoch: 3, flach: 2)
 * @param tappable zeigt das kleine Zeichen im Kopf (nur wenn [onClick] etwas tut)
 */
@Composable
internal fun MetricCard(
    view: MetricView,
    flat: Boolean,
    modifier: Modifier = Modifier,
    lines: Int = if (flat) 2 else 3,
    valueSize: TextUnit = if (flat) 38.sp else 64.sp,
    tappable: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(Radius.Card)
    val box = modifier
        .clip(shape)
        .background(Palette.Surface)
        .then(if (view.warn != null) Modifier.border(2.dp, view.warn, shape) else Modifier)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    val swappable = tappable && view.metric != null
    val noteMark = tappable && view.metric == null
    if (flat) {
        Column(box.padding(horizontal = 14.dp, vertical = 8.dp)) {
            CardHeader(view, swappable, noteMark, 14.sp)
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ValueText(view, valueSize)
                Column(Modifier.weight(1f).padding(start = 10.dp), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.Center) {
                    for (line in (if (lines >= 3) view.cardLines else view.flatLines).take(lines)) LineText(line, 14.sp, align = TextAlign.End)
                }
            }
        }
    } else {
        Column(box.padding(horizontal = 16.dp, vertical = 14.dp)) {
            CardHeader(view, swappable, noteMark, 15.sp)
            Spacer(Modifier.height(2.dp))
            ValueText(view, valueSize)
            Spacer(Modifier.weight(1f))
            MetricBar(view.bar)
            Spacer(Modifier.height(8.dp))
            // feste Zeilenplätze: Balken und Zeilen stehen in allen Karten auf gleicher Höhe, auch wenn eine lange
            // Zeile ihre Schrift verkleinert
            val slot = with(LocalDensity.current) { (15.sp * LINE_SLOT).toDp() }
            repeat(lines) { index ->
                Box(Modifier.fillMaxWidth().height(slot), contentAlignment = Alignment.CenterStart) { view.cardLines.getOrNull(index)?.let { LineText(it, 15.sp) } }
            }
        }
    }
}

/** Kleinstform einer Karte für die Zeile über den Wertelisten im halben Querformat: Symbol und Wert. */
@Composable
internal fun MiniValue(view: MetricView, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier
            .clip(RoundedCornerShape(Radius.Inner))
            .background(Palette.Surface)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 6.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(view.icon, contentDescription = view.title, tint = view.tint, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(view.value, style = valueStyle(view, 21.sp), maxLines = 1, softWrap = false)
    }
}

/** Ab diesem Durchmesser passen beide Zeilen unter die Marke … */
private val RING_TWO_LINES = 185.dp

/** … und ab diesem eine Zeile samt Titel und Einheit. */
private val RING_ONE_LINE = 155.dp

/**
 * Ring in der Mitte: der Bogen zeigt den Fortschritt des Abschnitts, innen steht der gewählte Messwert.
 * Alle Schriftgrößen folgen dem Durchmesser; Marke und Zeilen haben feste Plätze, damit der Wert nicht springt.
 * Der sichtbare Inhalt steht mittig im Ring: Fehlt eine der beiden Zeilen, rückt alles um die halbe Zeilenhöhe nach
 * unten (gleitend), sonst säße der Block zu hoch – im kleinen Ring der halben Ansicht stieß der Titel an den Bogen.
 *
 * Unter einer Mindestgröße werden die Schriften nicht kleiner. Kleine Ringe (FTP-Test im Splitscreen) zeigen deshalb
 * weniger, statt in den Bogen zu ragen: erst entfällt die zweite Zeile, dann auch die erste und eine der Beschriftungen.
 */
@Composable
internal fun MetricRing(view: MetricView, progress: Float, arcColor: Color, diameter: Dp, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val density = LocalDensity.current
    val sp = { dp: Dp -> with(density) { dp.toSp() } }
    val lines = if (diameter >= RING_TWO_LINES) 2 else if (diameter >= RING_ONE_LINE) 1 else 0
    // „Watt“, „bpm“ und „rpm“ sagen selbst, was gemessen wird; α1 und die Testkarte brauchen ihren Titel
    val title = lines > 0 || view.metric == Metric.ALPHA
    val unit = lines > 0 || !title
    val valueFactor = if (view.value.length >= 4) 0.25f else 0.3f
    val lineSize = max(diameter.value * 0.045f, 12.5f).dp
    val chipSize = max(diameter.value * 0.04f, 11f).dp
    val lineSlot = lineSize * 1.4f
    val centering by animateDpAsState(lineSlot * (lines - min(lines, view.ringLines.size)) / 2f, label = "ringMitte")
    Box(
        modifier.size(diameter).clip(CircleShape).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = max(size.minDimension * 0.04f, 8.dp.toPx())
            val inset = stroke / 2
            val arcSize = Size(size.width - stroke, size.height - stroke)
            drawCircle(Palette.Surface.copy(alpha = 0.55f), radius = size.minDimension / 2 - stroke - 5.dp.toPx())
            drawArc(Palette.Outline, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(stroke))
            if (progress > 0f) {
                drawArc(arcColor, -90f, 360f * progress.coerceIn(0f, 1f), false, Offset(inset, inset), arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Column(Modifier.offset { IntOffset(0, centering.roundToPx()) }, horizontalAlignment = Alignment.CenterHorizontally) {
            if (title) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(view.icon, contentDescription = null, tint = view.tint, modifier = Modifier.size(max(diameter.value * 0.062f, 16f).dp))
                    Spacer(Modifier.width(6.dp))
                    Text(view.title, color = Palette.TextDim, style = lineStyle(sp(max(diameter.value * 0.052f, 13f).dp), FontWeight.SemiBold), maxLines = 1, softWrap = false)
                }
            }
            Text(view.value, style = valueStyle(view, sp(diameter * valueFactor)), maxLines = 1, softWrap = false)
            if (unit) LineText(view.ringUnit, sp(max(diameter.value * 0.056f, 13.5f).dp), align = TextAlign.Center)
            Spacer(Modifier.height(diameter * 0.022f))
            Box(Modifier.height(chipSize * 1.9f), contentAlignment = Alignment.Center) { view.chip?.let { ChipLabel(it, sp(chipSize)) } }
            Spacer(Modifier.height(diameter * 0.012f))
            repeat(lines) { index ->
                Box(Modifier.height(lineSlot), contentAlignment = Alignment.Center) {
                    view.ringLines.getOrNull(index)?.let { LineText(it, sp(lineSize), Modifier.width(diameter * 0.6f), align = TextAlign.Center) }
                }
            }
        }
    }
}

/** Was die Randflächen verstellen: die zwei Schrittweiten in Prozent (bei der Steigung Prozentpunkte), oben die große. */
internal enum class EdgeControl(val label: String, val steps: List<Double>) {
    POWER("Leistung", listOf(5.0, 1.0)),

    /** All-outs eines FTP-Tests: kein ERG, der Widerstand folgt der Steigung */
    GRADE("Steigung", listOf(1.0, 0.2)),
}

/** darunter passen Zeichen, Zahl und Beschriftung nicht mehr übereinander (halbe Breite im Splitscreen) */
private val EDGE_ROOMY = 124.dp

/**
 * Randfläche über die ganze Höhe, in zwei gleich große Tasten geteilt: oben der große, unten der kleine Schritt nach
 * unten oder oben (Leistung 5 % und 1 %). Groß genug für den Griff ohne Hinsehen, links und rechts spiegelbildlich.
 *
 * @param enabled `false`: Das Soll liegt fest (Rampe eines FTP-Tests)
 * @param onStep Änderung in Prozent mit Vorzeichen
 */
@Composable
internal fun EdgeButtons(plus: Boolean, gap: Dp, modifier: Modifier = Modifier, control: EdgeControl = EdgeControl.POWER, enabled: Boolean = true, onStep: (Double) -> Unit) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        for (step in control.steps) {
            EdgeButton(plus, step, control.label, enabled, Modifier.weight(1f).fillMaxWidth()) { onStep(if (plus) step else -step) }
        }
    }
}

@Composable
private fun EdgeButton(plus: Boolean, step: Double, label: String, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val text = "${formatNumber(step, if (step < 1) 1 else 0)} %"
    val tint = if (enabled) Palette.Text else Palette.TextFaint.copy(alpha = 0.55f)
    BoxWithConstraints(
        modifier
            .clip(RoundedCornerShape(Radius.Card))
            .background(Palette.Surface)
            .clickable(enabled, onClickLabel = "$label um $text ${if (plus) "anheben" else "senken"}", onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val roomy = maxHeight >= EDGE_ROOMY
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(if (plus) Icons.Rounded.Add else Icons.Rounded.Remove, contentDescription = null, tint = tint, modifier = Modifier.size(if (roomy) 44.dp else 28.dp))
            Text(text, style = numberStyle(if (roomy) 26.sp else 20.sp, FontWeight.ExtraBold, tint), maxLines = 1, softWrap = false)
            if (roomy) {
                Spacer(Modifier.height(4.dp))
                Text(label, color = if (enabled) Palette.TextDim else tint, style = lineStyle(13.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
            }
        }
    }
}

/** Liste mit Nebenwerten: Zeilen gleicher Höhe, feine Trennlinien. */
@Composable
internal fun DetailList(values: List<DetailValue>, modifier: Modifier = Modifier, dense: Boolean = false) {
    val size = if (dense) 14.sp else 15.sp
    Column(modifier.clip(RoundedCornerShape(Radius.Card)).background(Palette.Surface).padding(horizontal = 16.dp, vertical = if (dense) 2.dp else 6.dp)) {
        values.forEachIndexed { index, item ->
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                FitText(item.label, lineStyle(size).copy(color = Palette.TextDim), Modifier.weight(1f))
                Row {
                    Text(item.value, Modifier.alignByBaseline(), style = numberStyle(size * 1.14f, FontWeight.Bold), maxLines = 1, softWrap = false)
                    if (item.unit.isNotEmpty()) {
                        Text(" ${item.unit}", Modifier.alignByBaseline(), style = numberStyle(size * 0.84f, FontWeight.Medium, Palette.TextDim), maxLines = 1, softWrap = false)
                    }
                }
            }
            if (index < values.lastIndex) Box(Modifier.fillMaxWidth().height(1.dp).background(Palette.Outline))
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Tasten der unteren Leiste
// ---------------------------------------------------------------------------------------------------------------

/** Taste der Leiste: Symbol über der Beschriftung, beides mittig. */
@Composable
internal fun DockButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    background: Color = Palette.SurfaceHigh,
    content: Color = Palette.Text,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> Palette.TextFaint.copy(alpha = 0.55f)
        active -> Palette.Accent
        else -> content
    }
    val fill = when {
        !enabled -> Palette.Surface
        active -> Palette.tinted(Palette.Accent, 0.26f)
        else -> background
    }
    Column(
        modifier.clip(RoundedCornerShape(Radius.Button)).background(fill).clickable(enabled = enabled, onClick = onClick).padding(horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(26.dp))
        FitText(label, lineStyle(13.sp, FontWeight.Bold).copy(color = tint))
    }
}

/** Breite Taste der Leiste für die Aktion einer Testphase: Beschriftung über einer erklärenden Zeile, beides mittig. */
@Composable
internal fun ActionButton(label: String, hint: String, modifier: Modifier = Modifier, background: Color = Palette.SurfaceHigh, content: Color = Palette.Text, onClick: () -> Unit) {
    Column(
        modifier.clip(RoundedCornerShape(Radius.Button)).background(background).clickable(onClick = onClick).padding(horizontal = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        FitText(label, lineStyle(18.sp, FontWeight.Bold).copy(color = content))
        FitText(hint, lineStyle(13.sp, FontWeight.SemiBold).copy(color = if (background == Palette.SurfaceHigh) Palette.TextDim else content.copy(alpha = 0.8f)))
    }
}

/**
 * Haupttaste mit drei Zuständen: vor der Fahrt „Start“, in der Fahrt „Pause“, in der Pause geteilt in
 * „Weiter“ und „Beenden“. Beenden ist damit nie versehentlich aus voller Fahrt erreichbar.
 */
@Composable
internal fun MainButton(status: PlayerStatus, modifier: Modifier = Modifier, onStart: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onStop: () -> Unit) {
    val shape = RoundedCornerShape(Radius.Button)
    when (status) {
        PlayerStatus.READY, PlayerStatus.RUNNING -> {
            val ready = status == PlayerStatus.READY
            val content = if (ready) Palette.OnOk else Palette.OnPower
            Row(
                modifier.clip(shape).background(if (ready) Palette.Ok else Palette.Power).clickable(onClick = if (ready) onStart else onPause),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (ready) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, contentDescription = null, tint = content, modifier = Modifier.size(30.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (ready) "Start" else "Pause", color = content, style = lineStyle(19.sp, FontWeight.Bold), maxLines = 1, softWrap = false)
            }
        }
        else -> Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DockButton(Icons.Rounded.PlayArrow, "Weiter", Modifier.weight(1f).fillMaxHeight(), background = Palette.Ok, content = Palette.OnOk, onClick = onResume)
            DockButton(
                Icons.Rounded.Stop, "Beenden", Modifier.weight(1f).fillMaxHeight(),
                background = Palette.tinted(Palette.Error, 0.3f), content = Palette.ErrorOnTint, onClick = onStop,
            )
        }
    }
}

/**
 * Stufentaste: links −, rechts +, in der Mitte Titel über Wert – alles mittig. Mit [onCenter] ist die Mitte
 * selbst eine Taste (HR+ ein/aus) und trägt dann eine eigene Fläche; [centerActive] tönt sie in [accent].
 *
 * @param stepWidth Breite der Felder − und +
 */
@Composable
internal fun Stepper(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    stepWidth: Dp = 72.dp,
    accent: Color = Palette.Text,
    centerActive: Boolean = false,
    valueDim: Boolean = false,
    container: Color = Palette.Surface,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCenter: (() -> Unit)? = null,
) {
    val inner = RoundedCornerShape(Radius.Inner)
    Row(
        modifier.clip(RoundedCornerShape(Radius.Button)).background(container).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(stepWidth).fillMaxHeight().clip(inner).background(Palette.SurfaceTop).clickable(onClick = onMinus), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Remove, contentDescription = "weniger", tint = Palette.Text, modifier = Modifier.size(30.dp))
        }
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clip(inner)
                .then(
                    when {
                        onCenter == null -> Modifier
                        centerActive -> Modifier.background(Palette.tinted(accent, 0.34f, container)).clickable(onClick = onCenter)
                        else -> Modifier.background(Palette.SurfaceHigh).clickable(onClick = onCenter)
                    },
                ),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            FitText(
                title, lineStyle(13.sp, FontWeight.SemiBold).copy(color = if (centerActive) lerp(accent, Palette.Text, 0.5f) else Palette.TextDim),
                Modifier.padding(horizontal = 2.dp), TextAlign.Center,
            )
            FitText(
                value, numberStyle(19.sp, FontWeight.Bold, if (valueDim) Palette.TextDim else Palette.Text),
                Modifier.padding(horizontal = 2.dp), TextAlign.Center,
            )
        }
        Box(Modifier.width(stepWidth).fillMaxHeight().clip(inner).background(Palette.SurfaceTop).clickable(onClick = onPlus), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Add, contentDescription = "mehr", tint = Palette.Text, modifier = Modifier.size(30.dp))
        }
    }
}
