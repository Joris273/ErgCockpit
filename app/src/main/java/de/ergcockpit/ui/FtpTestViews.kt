package de.ergcockpit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ergcockpit.core.domain.FtpTestKind
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.ftptest.FtpTestEvaluator
import de.ergcockpit.core.ftptest.FtpTestProgress
import de.ergcockpit.core.ftptest.FtpTestProtocols
import de.ergcockpit.core.ftptest.FtpTestResult
import de.ergcockpit.core.ftptest.GearStatus
import de.ergcockpit.core.ftptest.LeadIn
import de.ergcockpit.core.ftptest.RampResult
import de.ergcockpit.core.ftptest.RpoResult
import de.ergcockpit.core.ftptest.TestFault
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.workout.PlayerStatus
import kotlin.math.roundToInt

// ---------------------------------------------------------------------------------------------------------------
// FTP-Tests im Cockpit: Karte und Anweisung
// ---------------------------------------------------------------------------------------------------------------

internal val FtpTestKind.label: String
    get() = when (this) {
        FtpTestKind.RPO -> "RPO 1–12"
        FtpTestKind.RAMP -> "FTP-Stufentest"
    }

/** Unterschied zur bisherigen FTP mit Vorzeichen („+56 W“) */
internal fun signedWatts(delta: Int): String = when {
    delta > 0 -> "+$delta W"
    delta < 0 -> "−${-delta} W"
    else -> "±0 W"
}

private fun deltaChip(delta: Int) = Chip(signedWatts(delta), if (delta >= 0) Palette.Ok else Palette.TextDim)

/** „unvollständig“ (nicht zu Ende gefahren) oder „ungültig“ (zu Ende, aber unbrauchbar) */
internal fun invalidText(result: FtpTestResult): String = if (result.faults.any { it.incomplete }) "unvollständig" else "ungültig"

/**
 * Ein gefahrener Testblock ist unbrauchbar, obwohl der Test noch läuft. In der Rampe zählt ein Funkloch nicht dazu:
 * Danach kann noch eine bessere Minute kommen.
 */
private fun brokenBlock(test: FtpTestProgress): TestFault? = test.result.faults.firstOrNull {
    it == TestFault.INTERRUPTED || (it == TestFault.MISSING_POWER && test.phase != TestPhase.RAMP)
}

/**
 * Karte des FTP-Tests. Sie steht während des Tests am Platz von DFA α1 und zeigt groß die Zahl, auf die es in der
 * laufenden Phase ankommt. `null` in jeder anderen Einheit.
 */
internal fun testView(state: RideState): MetricView? {
    val test = state.ftpTest ?: return null
    test.lead?.let { return leadView(it, state) }
    val result = test.result
    val done = test.phase == TestPhase.COOLDOWN
    val ftp = result.ftpW?.takeIf { if (done) result.valid else it > 0 }
    val (title, watts) = when (test.phase) {
        TestPhase.WARMUP, TestPhase.LEAD_IN -> "FTP bisher" to test.previousFtpW
        TestPhase.SPRINT, TestPhase.RECOVERY -> "Ø 1 min" to (result as? RpoResult)?.p1W?.roundToInt()
        TestPhase.TRIAL, TestPhase.RAMP -> "FTP live" to ftp
        TestPhase.COOLDOWN -> "Neue FTP" to ftp
    }
    val rated = ftp?.takeIf { done || test.phase == TestPhase.TRIAL || test.phase == TestPhase.RAMP }
    val lines = if (test.phase == TestPhase.WARMUP) introLines(result.kind) else resultLines(test)
    return MetricView(
        metric = Metric.ALPHA, icon = Icons.Rounded.EmojiEvents, tint = Palette.Accent, title = title,
        value = formatInt(watts), valueColor = Palette.Text, unit = "W",
        chip = when {
            done && !result.valid -> Chip(invalidText(result), Palette.Warn)
            brokenBlock(test) != null -> Chip("ungültig", Palette.Warn)
            rated != null -> deltaChip(rated - test.previousFtpW)
            else -> null
        },
        bar = if (rated != null && test.previousFtpW > 0) {
            deviationBar(rated.toDouble(), test.previousFtpW.toDouble(), Palette.Accent)
        } else {
            Bar(listOf(Bar.Segment(0f, 1f, Palette.Outline)))
        },
        cardLines = lines,
        flatLines = lines.take(2),
        ringUnit = if (rated != null) Line("Watt · bisher", "${test.previousFtpW}") else Line("Watt"),
        ringLines = lines.take(2),
    )
}

/** Karte im Vorlauf: welche Leistung der gemessene Gang bei Zieltrittfrequenz verlangen wird und ob das zum All-out passt. */
private fun leadView(lead: LeadIn, state: RideState): MetricView {
    val goalW = lead.goal.expectedW
    val expected = lead.expectedW
    val chip = when (lead.status) {
        GearStatus.MEASURING -> Chip(if ((state.player?.remainingInStepS ?: 0) > CueSounds.PHASE_COUNT_IN_SECONDS) "misst …" else "unbekannt", Palette.TextDim)
        GearStatus.FITS -> Chip("passt", Palette.Ok)
        GearStatus.TOO_LIGHT -> Chip("zu leicht", Palette.Warn)
        GearStatus.TOO_HEAVY -> Chip("zu schwer", Palette.Warn)
    }
    val lines = listOf(
        Line("Ziel bei ${lead.goal.cadenceRpm} rpm", "$goalW W"),
        Line("Startsteigung", gradeText(lead.startGradePct)),
        Line("Entfaltung", "${formatNumber(lead.developmentM, 1)} m"),
    )
    return MetricView(
        metric = Metric.ALPHA, icon = Icons.Rounded.EmojiEvents, tint = Palette.Accent, title = "Gang",
        value = formatInt(expected), valueColor = Palette.Text, unit = "W",
        chip = chip,
        bar = if (expected != null) deviationBar(expected.toDouble(), goalW.toDouble(), chip.color) else Bar(listOf(Bar.Segment(0f, 1f, Palette.Outline))),
        cardLines = lines, flatLines = lines.take(2),
        ringUnit = Line("Watt · Ziel", "$goalW"), ringLines = lines.drop(1),
    )
}

/** Anweisung im Vorlauf: rollen, und nur wenn der Gang gar nicht passt, schalten. */
private fun leadHeadline(lead: LeadIn): TestHeadline = when (lead.status) {
    GearStatus.MEASURING -> TestHeadline(FtpTestProtocols.LEAD_IN_TEXT)
    GearStatus.FITS -> TestHeadline("Gang passt – locker weiterrollen, die Steigung kommt mit dem Countdown.")
    GearStatus.TOO_LIGHT -> TestHeadline("Gang zu leicht für den All-out – bitte schwerer schalten.", urgent = true)
    GearStatus.TOO_HEAVY -> TestHeadline("Gang zu schwer für den All-out – bitte leichter schalten.", urgent = true)
}

private fun introLines(kind: FtpTestKind): List<Line> = listOf(
    Line("Test", kind.label),
    Line(
        when (kind) {
            FtpTestKind.RPO -> "FTP = Ø 12 min − 5 % von Ø 1 min"
            FtpTestKind.RAMP -> "FTP = 75 % der besten Minute"
        },
    ),
)

private fun resultLines(test: FtpTestProgress): List<Line> = when (val result = test.result) {
    is RpoResult -> {
        val deduction = Line("Abzug 5 %", "${formatNumber(result.deductionW, 1)} W")
        if (test.phase == TestPhase.SPRINT || test.phase == TestPhase.RECOVERY) {
            listOf(deduction)
        } else {
            listOf(Line("Ø 12 min", "${formatNumber(result.p12W)} W"), Line("Ø 1 min", "${formatNumber(result.p1W)} W"), deduction)
        }
    }
    is RampResult -> listOf(Line("beste Minute", "${formatNumber(result.bestMinuteW)} W"), Line("Stufe ${formatInt(result.stage)}", "${formatInt(result.stageW)} W"))
}

/** Mittelwert des laufenden All-outs, solange er gefahren wird. */
internal fun blockMeanW(state: RideState): Double? {
    val test = state.ftpTest ?: return null
    val result = test.result as? RpoResult ?: return null
    return when (test.phase) {
        TestPhase.SPRINT -> result.p1W
        TestPhase.TRIAL -> result.p12W
        else -> null
    }
}

/** Anweisung eines FTP-Tests für die Kopfzeile; [urgent] = Countdown oder Warnung. */
internal data class TestHeadline(val text: String, val urgent: Boolean = false)

/** Was gerade zu tun ist, vor jedem Phasenwechsel der Countdown. `null` vor dem Start und außerhalb eines Tests. */
internal fun testHeadline(state: RideState): TestHeadline? {
    val test = state.ftpTest ?: return null
    val player = state.player ?: return null
    val step = player.step ?: return null
    if (state.status != PlayerStatus.RUNNING && state.status != PlayerStatus.PAUSED) return null
    val paused = state.status == PlayerStatus.PAUSED
    val next = player.nextStep
    val left = player.remainingInStepS
    val lead = test.lead
    val broken = brokenBlock(test)
    return when {
        paused && test.phase.scored ->
            TestHeadline("Pause im Testblock – ab ${FtpTestEvaluator.MAX_PAUSE_MS / 1000} s zählt der Test nicht mehr.", urgent = true)
        test.stopInS != null && !paused -> TestHeadline("Keine Leistung – Test endet in ${test.stopInS} s", urgent = true)
        next != null && left != null && left <= CueSounds.PHASE_COUNT_IN_SECONDS && next.beginsTestPhase(step) ->
            TestHeadline("In $left s: ${next.name}", urgent = true)
        lead != null -> leadHeadline(lead)
        test.phase == TestPhase.COOLDOWN && test.result.valid -> TestHeadline("Test fertig – locker ausfahren, jederzeit beendbar.")
        test.phase == TestPhase.COOLDOWN -> TestHeadline("Test ${invalidText(test.result)} – locker ausfahren, jederzeit beendbar.", urgent = true)
        broken != null -> TestHeadline(broken.text, urgent = true)
        else -> TestHeadline(step.text ?: step.name)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Ergebnis
// ---------------------------------------------------------------------------------------------------------------

/**
 * Ergebnis eines FTP-Tests mit Übernahme der neuen FTP; dieselbe Ansicht im Ausfahren und in der Analyse.
 *
 * @param previousFtpW FTP beim Start des Tests, Bezug für den Vergleich
 * @param currentFtpW FTP, die jetzt eingestellt ist
 */
@Composable
internal fun FtpResultView(
    result: FtpTestResult,
    previousFtpW: Int,
    currentFtpW: Int,
    weightKg: Double,
    modifier: Modifier = Modifier,
    onApply: (Int) -> Unit,
) {
    val ftp = result.ftpW?.takeIf { result.valid }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f)) {
                Text(
                    formatInt(ftp), Modifier.alignByBaseline(),
                    style = numberStyle(46.sp, FontWeight.ExtraBold, if (ftp != null) Palette.Text else Palette.TextFaint), maxLines = 1, softWrap = false,
                )
                if (ftp != null) {
                    Text(" W", Modifier.alignByBaseline(), style = numberStyle(18.sp, FontWeight.SemiBold, Palette.TextDim), maxLines = 1, softWrap = false)
                    if (weightKg > 0) {
                        Text(
                            "${formatNumber(ftp / weightKg, 2)} W/kg", Modifier.padding(start = 18.dp).alignByBaseline(),
                            style = numberStyle(20.sp, FontWeight.SemiBold, Palette.TextDim), maxLines = 1, softWrap = false,
                        )
                    }
                }
            }
            Text("bisher $previousFtpW W", Modifier.padding(end = 10.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = 1, softWrap = false)
            ChipLabel(if (ftp != null) deltaChip(ftp - previousFtpW) else Chip(invalidText(result), Palette.Warn), 15.sp)
        }
        StatGrid(Modifier.fillMaxWidth(), minCell = 120.dp) {
            when (result) {
                is RpoResult -> {
                    Stat("Ø 1 min", formatNumber(result.p1W), unit = "W", color = Palette.Power)
                    Stat("Ø 12 min", formatNumber(result.p12W), unit = "W", color = Palette.Power)
                    Stat("Anaerober Abzug", formatNumber(result.deductionW, 1), unit = "W")
                    Stat("Anteil an Ø 12 min", formatNumber(result.deductionPctOfP12, 1), unit = "%")
                }
                is RampResult -> {
                    Stat("Beste Minute", formatNumber(result.bestMinuteW), unit = "W", color = Palette.Power)
                    Stat("Höchste Stufe", if (result.stage != null) "${result.stage} · ${formatInt(result.stageW)}" else "–", unit = "W")
                }
            }
        }
        if (ftp == null) {
            for (fault in result.faults) Hint(fault.text, color = Palette.Warn)
            Hint("Ohne gültiges Ergebnis lässt sich keine FTP übernehmen.")
        } else {
            for (note in result.notes) Hint(note.text)
            ApplyFtp(ftp, currentFtpW, onApply)
        }
    }
}

/** Taste „Neue FTP übernehmen“ mit Rückfrage; danach steht hier die Bestätigung. */
@Composable
private fun ApplyFtp(ftpW: Int, currentFtpW: Int, onApply: (Int) -> Unit) {
    var asking by remember(ftpW, currentFtpW) { mutableStateOf(false) }
    when {
        ftpW == currentFtpW -> {
            Text("✓ FTP $ftpW W ist eingestellt.", style = MaterialTheme.typography.titleMedium, color = Palette.Ok)
            Hint("Intervals.icu behält seinen eigenen Wert – dort bei Bedarf selbst eintragen.")
        }
        asking -> {
            Text(
                "FTP von $currentFtpW W auf $ftpW W ändern?", Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = { asking = false }, modifier = Modifier.weight(1f).height(APPLY_HEIGHT)) { Text("Abbrechen") }
                Button(onClick = { onApply(ftpW) }, modifier = Modifier.weight(1f).height(APPLY_HEIGHT)) { Text("FTP ändern") }
            }
        }
        else -> Button(onClick = { asking = true }, modifier = Modifier.fillMaxWidth().height(APPLY_HEIGHT)) { Text("Neue FTP ($ftpW W) übernehmen") }
    }
}

/** so hoch wie „Schließen“ im Blatt darunter */
private val APPLY_HEIGHT = 56.dp
