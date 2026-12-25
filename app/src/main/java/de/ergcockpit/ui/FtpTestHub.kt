package de.ergcockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.ftptest.FtpTestProtocols
import de.ergcockpit.data.AppSettings
import kotlin.math.roundToInt

/** Schritte der Einstellungen in der Auswahl */
private const val WARMUP_STEP_PCT = 5
private const val CADENCE_STEP = 5
private const val START_STEP_W = 10

/**
 * Auswahl „FTP-Tests“: beide Protokolle gleichberechtigt nebeneinander (schmal: untereinander) mit Vorschau und
 * Einstellungen. Die Einstellungen bleiben gespeichert.
 *
 * @param recording während einer Aufzeichnung lässt sich kein Test laden
 * @param freeRideSupported `false`, wenn der Trainer keinen Steigungsmodus meldet
 * @param onChange ändert die Einstellungen ausgehend vom aktuellen Stand, damit schnelles Tippen keinen Schritt verliert
 */
@Composable
internal fun FtpTestHub(
    settings: AppSettings,
    recording: Boolean,
    freeRideSupported: Boolean,
    onChange: ((AppSettings) -> AppSettings) -> Unit,
    onLoad: (Workout) -> Unit,
    onDismiss: () -> Unit,
) {
    val athlete = remember(settings) { settings.athlete() }
    val rpo = remember(settings) { FtpTestProtocols.rpo(settings.ftpW, settings.physics(), settings.rpoConfig()) }
    val ramp = remember(settings) { FtpTestProtocols.ramp(settings.ftpW, settings.rampConfig()) }
    CockpitSheet("FTP-Tests", onDismiss, closeLabel = null, closeIcon = true, maxWidth = 940.dp) {
        val cards: @Composable (Modifier) -> Unit = { card ->
            TestCard(
                "RPO 1–12 Test (Uni Mailand / GCN)",
                "1 min All-Out + 20 min locker + 12 min All-Out (~45 min). Rechnet anaeroben Anteil individuell heraus.",
                "10 min Einfahren · 33 min Test · 5 min Ausfahren",
                rpo, athlete, !recording, card, onLoad,
            ) {
                fun warmup(delta: Int) = onChange { it.copy(rpoWarmupPct = (it.rpoWarmupPct + delta).coerceIn(FtpTestProtocols.WARMUP_PCT)) }
                HubStepper(
                    "Einfahren", "${settings.rpoWarmupPct} % · ${(settings.rpoWarmupPct / 100.0 * settings.ftpW).roundToInt()} W",
                    { warmup(-WARMUP_STEP_PCT) }, { warmup(WARMUP_STEP_PCT) },
                )
                fun shift(delta: Int) = onChange {
                    it.copy(rpoCadenceShift = (it.rpoCadenceShift + delta).coerceIn(-FtpTestProtocols.CADENCE_SHIFT_MAX, FtpTestProtocols.CADENCE_SHIFT_MAX))
                }
                HubStepper(
                    "Zieltrittfrequenz der All-outs", "1 min ${goalRpm(rpo, TestPhase.SPRINT)} · 12 min ${goalRpm(rpo, TestPhase.TRIAL)} rpm",
                    { shift(-CADENCE_STEP) }, { shift(CADENCE_STEP) },
                )
            }
            TestCard(
                "FTP-Stufentest (Ramp Test)",
                "Kontinuierliche +${settings.rampStepW} W/min Steigerung im ERG-Modus bis zur Ausbelastung (~15–25 min).",
                "5 min Einfahren · Stufen je ${settings.rampConfig().stepSeconds} s · 5 min Ausfahren",
                ramp, athlete, !recording, card, onLoad,
            ) {
                fun start(delta: Int) = onChange { it.copy(rampStartW = (it.rampStartW + delta).coerceIn(FtpTestProtocols.RAMP_START_W)) }
                HubStepper("Startleistung", "${settings.rampStartW} W", { start(-START_STEP_W) }, { start(START_STEP_W) })
                val steps = FtpTestProtocols.RAMP_STEPS_W
                fun step(offset: Int) = onChange { it.copy(rampStepW = steps[(steps.indexOf(it.rampStepW) + offset).coerceIn(steps.indices)]) }
                HubStepper("Steigerung pro Minute", "+${settings.rampStepW} W", { step(-1) }, { step(1) })
            }
        }
        if (LocalWindowLayout.current.narrow) {
            cards(Modifier.fillMaxWidth())
        } else {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                cards(Modifier.weight(1f).fillMaxHeight())
            }
        }
        val notes = listOfNotNull(
            if (recording) "Während einer Aufzeichnung lässt sich kein Test laden." else null,
            if (!freeRideSupported) "Der Trainer meldet keinen Steigungsmodus: Die All-outs des RPO 1–12 hätten keinen passenden Widerstand." else null,
        )
        for (note in notes) Hint(note, Modifier.fillMaxWidth(), Palette.Warn, TextAlign.Center)
        Hint(
            "Gerechnet mit FTP ${settings.ftpW} W. HR+ und DFA-Wächter ruhen. Vor jedem All-out misst die App ${FtpTestProtocols.LEAD_IN_S} s lang den Gang und stellt die Steigung darauf ein.",
            Modifier.fillMaxWidth(), align = TextAlign.Center,
        )
    }
}

private fun goalRpm(workout: Workout, phase: TestPhase): Int? = workout.steps.first { it.testPhase == phase }.free?.cadenceRpm

/** Karte eines Protokolls. Alle Teile unter der Beschreibung stehen in beiden Karten auf gleicher Höhe. */
@Composable
private fun TestCard(
    title: String,
    text: String,
    facts: String,
    workout: Workout,
    athlete: AthleteProfile,
    enabled: Boolean,
    modifier: Modifier,
    onLoad: (Workout) -> Unit,
    settings: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(Radius.Card)).background(Palette.SurfaceHigh).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        Spacer(Modifier.weight(1f))
        WorkoutProfile(workout, athlete, Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(Radius.Inner)).background(Palette.Background))
        Hint(facts)
        settings()
        Button(onClick = { onLoad(workout) }, modifier = Modifier.fillMaxWidth().height(44.dp), enabled = enabled) { Text("Ins Cockpit laden") }
    }
}

@Composable
private fun HubStepper(title: String, value: String, onMinus: () -> Unit, onPlus: () -> Unit) {
    Stepper(title, value, Modifier.fillMaxWidth().height(54.dp), stepWidth = 64.dp, container = Palette.Surface, onMinus = onMinus, onPlus = onPlus)
}
