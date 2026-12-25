package de.ergcockpit.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.LocalDrink
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MusicOff
import androidx.compose.material.icons.rounded.PauseCircleOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.mutableIntStateOf
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.domain.TestPhase
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.ftptest.FtpTestProtocols
import de.ergcockpit.core.sim.SimArtifact
import de.ergcockpit.core.sim.SimGear
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.data.AppSettings
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.ride.RideController
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.math.roundToInt

/**
 * Live-Cockpit. In der Mitte ein Ring mit dem wichtigsten Messwert (Leistung, auf Wunsch Puls, Kadenz oder α1),
 * links und rechts Karten, an den Rändern große Flächen für Leistung ±, unten Plan-Zeitleiste und Tastenleiste.
 * Im FTP-Test steht am Platz von α1 die Testkarte, die Kopfzeile sagt, was zu tun ist, und statt der Puls-Grenze gibt
 * es die Taste der Phase. Die Bausteine stehen in CockpitParts.kt und FtpTestViews.kt.
 */
@Composable
fun CockpitScreen(onMenu: () -> Unit) {
    val controller: RideController = koinInject()
    val devices: DeviceManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val workout by controller.workout.collectAsStateWithLifecycle()
    val state by controller.state.collectAsStateWithLifecycle()
    val settings by settingsStore.settings.collectAsStateWithLifecycle()
    val trainerState by devices.trainerState.collectAsStateWithLifecycle()
    val heartState by devices.heartState.collectAsStateWithLifecycle()
    val ecgActive by devices.ecgActive.collectAsStateWithLifecycle()
    val trainerInfo by devices.trainerInfo.collectAsStateWithLifecycle()
    val accepted by controller.trainerAccepted.collectAsStateWithLifecycle()

    val current = workout
    if (current == null) {
        Box(Modifier.fillMaxSize().background(Palette.Background), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Kein Workout geladen", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(12.dp))
                Button(onClick = onMenu) { Text("Zur Übersicht") }
            }
        }
        return
    }

    // Farbblitz bei Intervallwechsel und beim ersten Eingriff von HR+
    val flash = remember { Animatable(0f) }
    var flashColor by remember { mutableStateOf(Palette.Accent) }
    LaunchedEffect(controller) {
        controller.events.collect { event ->
            val color = when (event) {
                is RideEvent.StepStarted -> Palette.Accent
                is RideEvent.LimiterChanged -> if (event.previousW == 0 && event.reductionW > 0) Palette.HeartRate else null
                else -> null
            }
            if (color != null && settings.soundEnabled) {
                flashColor = color
                flash.snapTo(0.35f)
                flash.animateTo(0f, tween(700))
            }
        }
    }

    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    // Der Ring zeigt zu Beginn immer die Leistung; die Wahl gilt nur für diese Fahrt und wird nicht gespeichert
    var ringMetric by remember(current) { mutableStateOf(Metric.POWER) }
    val details = settings.cockpitDetails
    val athlete = remember(settings) { settings.athlete() }
    val player = state.player

    // Anordnung nach Fenstergröße: breit (Querformat), schmal (Hochformat) und schmal + niedrig (halbe Breite
    // im Splitscreen). Reicht die Höhe für die festen Teile nicht, wird die Seite scrollbar statt abgeschnitten.
    val layout = LocalWindowLayout.current
    val narrow = layout.narrow
    val tight = narrow && layout.short
    val sizes = remember(narrow, tight) { Sizes(narrow, tight) }
    val headline = testHeadline(state)
    // Im Splitscreen bleiben Status- und Navigationsleiste stehen und kosten Höhe. Quer läuft das Cockpit im Vollbild;
    // dort zählt das ganze Fenster, sonst spränge die Anordnung um, während die Leisten beim Öffnen verschwinden.
    val bars = WindowInsets.safeDrawing.asPaddingValues()
    val height = if (narrow) layout.height - bars.calculateTopPadding() - bars.calculateBottomPadding() else layout.height
    val scrolls = height < sizes.neededHeight(details, listOf(headline != null, devices.isSimulated).count { it })

    // Bemerkung zum Abschnitt: erscheint zu Beginn von selbst, wenn sie mehr sagt als die Zeitkarte; ein Druck auf die
    // Zeitkarte hält sie fest, ein Druck auf die Bemerkung blendet sie für diesen Abschnitt aus.
    var notePinned by remember { mutableStateOf(false) }
    var noteDismissedAt by remember { mutableIntStateOf(-1) }
    val note = cockpitNote(current, state, notePinned, noteDismissedAt)

    val power = powerView(state)
    val heart = heartView(state, athlete)
    val cadence = cadenceView(state)
    val alpha = testView(state) ?: alphaView(state)
    val byMetric = { metric: Metric ->
        when (metric) {
            Metric.POWER -> power
            Metric.HEART -> heart
            Metric.CADENCE -> cadence
            Metric.ALPHA -> alpha
        }
    }
    val duration = player?.stepDurationS
    val phase = testPhase(current, state)
    // Eine Rückfrage zur Testphase verfällt, wenn die Phase von selbst wechselt
    LaunchedEffect(phase) { if (sheet == Sheet.SHORTEN || sheet == Sheet.END_TEST) sheet = Sheet.NONE }
    val ui = CockpitUi(
        workout = current, state = state, settings = settings, athlete = athlete, controller = controller, sizes = sizes, testPhase = phase,
        ring = byMetric(ringMetric),
        time = timeView(state),
        // Wer im Ring steht, gibt seinen Platz an die Leistung ab; alle anderen Karten bleiben, wo sie sind
        slot = { home -> if (ringMetric == home) power else byMetric(home) },
        onSwap = { home -> ringMetric = if (ringMetric == home) Metric.POWER else home },
        onRing = { ringMetric = Metric.POWER },
        ringProgress = if (player != null && duration != null && duration > 0) (player.elapsedInStepS.toFloat() / duration).coerceIn(0f, 1f) else 0f,
        hasNote = !showsHeadline(current, state) && (stepHasNote(player?.step) || current.description.isNotBlank()),
        onNote = {
            notePinned = !notePinned
            noteDismissedAt = -1
        },
        details = details,
        onDetails = { scope.launch { settingsStore.update { it.copy(cockpitDetails = !it.cockpitDetails) } } },
        onMore = { sheet = Sheet.MORE },
        onMarker = { sheet = Sheet.MARKER },
        onStop = { if (state.status == PlayerStatus.READY) controller.stop() else sheet = Sheet.STOP },
        onTest = {
            when (phase) {
                // Ausbelastung: ohne Rückfrage sofort ins Ausfahren
                TestPhase.RAMP -> controller.endTest()
                TestPhase.RECOVERY -> sheet = Sheet.SHORTEN
                TestPhase.LEAD_IN, TestPhase.SPRINT, TestPhase.TRIAL -> sheet = Sheet.END_TEST
                TestPhase.COOLDOWN -> sheet = Sheet.RESULT
                TestPhase.WARMUP, null -> Unit
            }
        },
        scrolls = scrolls, tight = tight,
    )

    // Tasten 1–4 einer angeschlossenen (Bluetooth-)Tastatur setzen Marken wie die Auswahl der Taste „Marke“
    val keyFocus = remember { FocusRequester() }
    LaunchedEffect(sheet) { if (sheet == Sheet.NONE) runCatching { keyFocus.requestFocus() } }
    Box(
        Modifier
            .fillMaxSize()
            .background(Palette.Background)
            .focusRequester(keyFocus)
            .focusable()
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                val number = when (event.key) {
                    Key.One, Key.NumPad1 -> 1
                    Key.Two, Key.NumPad2 -> 2
                    Key.Three, Key.NumPad3 -> 3
                    Key.Four, Key.NumPad4 -> 4
                    else -> return@onPreviewKeyEvent false
                }
                markerChoices(state).firstOrNull { it.key == number }?.let(controller::mark)
                true
            },
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = sizes.pad, vertical = sizes.gap)
                .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(sizes.gap),
        ) {
            // Ohne ERG-Unterstützung ist ein abgelehntes Soll erwartbar; eine abgelehnte Steigung im All-out ist es nie
            val rejected = accepted == false && (player?.gradePct != null || trainerInfo?.supportsErg != false)
            TopBar(current, state, headline, trainerState, heartState, ecgActive, rejected, devices, narrow, tight, onMenu)
            if (narrow) NarrowBody(ui) else WideBody(ui)
        }
        if (note != null) {
            // liegt über der Zeitleiste und wächst nach oben; die Tasten darunter bleiben frei
            NoteBanner(note, tight, Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(start = sizes.pad, end = sizes.pad, bottom = sizes.noteBottom)) {
                notePinned = false
                noteDismissedAt = player?.stepIndex ?: -1
            }
        }
        if (flash.value > 0f) Box(Modifier.fillMaxSize().background(flashColor.copy(alpha = flash.value)))
    }

    when (sheet) {
        Sheet.MORE -> MoreSheet(state, phase, settings, controller) { sheet = Sheet.NONE }
        Sheet.MARKER -> MarkerSheet(state, controller) { sheet = Sheet.NONE }
        Sheet.STOP -> StopSheet(controller) { sheet = Sheet.NONE }
        Sheet.SHORTEN -> ShortenSheet(controller) { sheet = Sheet.NONE }
        Sheet.END_TEST -> EndTestSheet(controller) { sheet = Sheet.NONE }
        Sheet.RESULT -> CockpitSheet("Ergebnis: ${current.ftpTest?.label ?: ""}", { sheet = Sheet.NONE }) {
            state.ftpTest?.let { test ->
                FtpResultView(test.result, test.previousFtpW, settings.ftpW, settings.weightKg) { ftp ->
                    scope.launch { settingsStore.update { it.withTestFtp(ftp) } }
                }
            }
        }
        Sheet.NONE -> Unit
    }
}

private enum class Sheet { NONE, MORE, MARKER, STOP, SHORTEN, END_TEST, RESULT }

/** Phase des FTP-Tests, auch schon vor dem Start; `null` in jeder anderen Einheit. */
private fun testPhase(workout: Workout, state: RideState): TestPhase? =
    if (workout.ftpTest == null) null else state.player?.step?.testPhase ?: TestPhase.WARMUP

/** Im gestarteten FTP-Test steht die Anweisung in der Kopfzeile und wird nicht zusätzlich eingeblendet. */
private fun showsHeadline(workout: Workout, state: RideState): Boolean = workout.ftpTest != null && state.status != PlayerStatus.READY

/** Maße der drei Anordnungen an einer Stelle, damit Abstände und Tastenhöhen überall zusammenpassen. */
private class Sizes(val narrow: Boolean, val tight: Boolean) {
    val pad = if (narrow) 8.dp else 12.dp
    val gap = if (tight) 8.dp else 10.dp
    val top = if (!narrow) 40.dp else if (tight) 30.dp else 36.dp
    val edge = if (!narrow) 92.dp else if (tight) 100.dp else 112.dp
    val card = if (tight) 82.dp else 104.dp
    val flatCard = 92.dp
    val timeline = if (tight) 44.dp else 56.dp
    val stepper = if (tight) 64.dp else 72.dp
    val dock = if (!narrow) 76.dp else if (tight) 58.dp else 66.dp
    val miniRow = 44.dp
    val listRow = 30.dp

    /** Höhe der zwei Wertelisten im Hochformat (sieben Zeilen) */
    val lists: Dp get() = listRow * 7 + 12.dp

    /** Abstand der Bemerkung vom unteren Rand: knapp über den Tasten, auf der Zeitleiste */
    val noteBottom: Dp get() = if (narrow) gap * 3 + dock + stepper else gap * 2 + dock

    /** Höhe der Bühne (Ring und Karten), wenn die Seite scrollt */
    fun stageWhenScrolling(details: Boolean): Dp = if (narrow) 230.dp else if (details) 400.dp else 300.dp

    /**
     * Höhe, ab der alles ohne Scrollen passt; im halben Querformat genügt dafür die knappe Form von [MetricRing].
     *
     * @param extraRows Zeilen unter der Kopfzeile, nur im schmalen Fenster: Anweisung des FTP-Tests, Knöpfe des Simulators.
     *   Die Warnung „Trainer bestätigt … nicht“ zählt nicht mit: Sie kommt und geht, die Tasten sollen dabei stehen bleiben.
     */
    fun neededHeight(details: Boolean, extraRows: Int): Dp {
        val height = when {
            !narrow -> top + timeline + dock + gap * 5 + if (details) 380.dp else 280.dp
            tight -> top + card * 2 + timeline + stepper + dock + gap * 8 + 110.dp
            else -> top + card * 2 + timeline + stepper + dock + gap * 8 + 200.dp + if (details) lists + gap else 0.dp
        }
        return if (narrow) height + (HEADLINE_ROW + 4.dp) * extraRows else height
    }
}

/** Alles, was die Anordnungen zum Zeichnen brauchen: Zustand, fertige Kartenbeschreibungen und die Aktionen. */
private class CockpitUi(
    val workout: Workout,
    val state: RideState,
    val settings: AppSettings,
    val athlete: AthleteProfile,
    val controller: RideController,
    val sizes: Sizes,
    val testPhase: TestPhase?,
    val ring: MetricView,
    val time: MetricView,
    val slot: (Metric) -> MetricView,
    val onSwap: (Metric) -> Unit,
    val onRing: () -> Unit,
    val ringProgress: Float,
    val hasNote: Boolean,
    val onNote: () -> Unit,
    val details: Boolean,
    val onDetails: () -> Unit,
    val onMore: () -> Unit,
    val onMarker: () -> Unit,
    val onStop: () -> Unit,
    /** Taste der laufenden Testphase */
    val onTest: () -> Unit,
    val scrolls: Boolean,
    val tight: Boolean,
) {
    val started: Boolean get() = state.status != PlayerStatus.READY

    /** All-out eines FTP-Tests samt Vorlauf: kein ERG, statt der Leistung lässt sich die Steigung verstellen */
    val allOut: Boolean get() = testPhase == TestPhase.LEAD_IN || testPhase == TestPhase.SPRINT || testPhase == TestPhase.TRIAL
    val canMark: Boolean get() = state.status == PlayerStatus.RUNNING || state.status == PlayerStatus.PAUSED

    /** Farbe des Fortschrittsbogens: kurz vor dem Wechsel warnend, in der Pause wie die Pausentaste */
    val arcColor: Color
        get() = when {
            state.status == PlayerStatus.PAUSED -> Palette.Power
            state.status == PlayerStatus.RUNNING && (state.player?.remainingInStepS ?: 99) <= 5 -> Palette.Warn
            else -> Palette.Accent
        }
}

// ---------------------------------------------------------------------------------------------------------------
// Anordnungen
// ---------------------------------------------------------------------------------------------------------------

/** Querformat: Randfläche · zwei Karten · Ring · zwei Karten · Randfläche, darunter Zeitleiste und Tastenleiste. */
@Composable
private fun ColumnScope.WideBody(ui: CockpitUi) {
    val sizes = ui.sizes
    val gap = sizes.gap
    BoxWithConstraints(if (ui.scrolls) Modifier.fillMaxWidth().height(sizes.stageWhenScrolling(ui.details)) else Modifier.weight(1f).fillMaxWidth()) {
        val diameter = min(maxHeight, maxWidth * 0.345f).coerceAtLeast(MIN_RING_DIAMETER)
        // hohe Karten brauchen Platz für Kopf, Wert, Balken und drei Zeilen; sonst die flache Form
        val flat = ui.details || (maxHeight - gap) / 2 < 190.dp
        val (left, right) = detailValues(ui.state)
        RingGlow(ui, diameter, Modifier.align(Alignment.Center))
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Edge(ui, plus = false)
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                val card = if (ui.details) Modifier.fillMaxWidth().height(sizes.flatCard) else Modifier.fillMaxWidth().weight(1f)
                SlotCard(ui, Metric.HEART, flat, card)
                SlotCard(ui, Metric.ALPHA, flat, card)
                if (ui.details) DetailList(left, Modifier.fillMaxWidth().weight(1f))
            }
            Box(Modifier.width(diameter).fillMaxHeight(), contentAlignment = Alignment.Center) {
                MetricRing(ui.ring, ui.ringProgress, ui.arcColor, diameter, onClick = ui.onRing.takeIf { ui.ring.metric != Metric.POWER })
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                val card = if (ui.details) Modifier.fillMaxWidth().height(sizes.flatCard) else Modifier.fillMaxWidth().weight(1f)
                TimeCard(ui, flat, card)
                SlotCard(ui, Metric.CADENCE, flat, card)
                if (ui.details) DetailList(right, Modifier.fillMaxWidth().weight(1f))
            }
            Edge(ui, plus = true)
        }
    }
    TimelineBar(ui)
    // Leiste spiegelbildlich: links und rechts je eine gleich breite Tastengruppe, dazwischen zwei gleich breite Stufentasten
    Row(Modifier.fillMaxWidth().height(sizes.dock), horizontalArrangement = Arrangement.spacedBy(gap)) {
        Row(Modifier.weight(1f).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            Main(ui, Modifier.weight(2f).fillMaxHeight())
            NextButton(ui, Modifier.weight(1f).fillMaxHeight())
        }
        Controls(ui, Modifier.weight(2.2f).fillMaxHeight(), 72.dp)
        Row(Modifier.weight(1f).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            MarkerButton(ui, Modifier.weight(1f).fillMaxHeight())
            DetailsButton(ui, Modifier.weight(1f).fillMaxHeight())
            MoreButton(ui, Modifier.weight(1f).fillMaxHeight())
        }
    }
}

/**
 * Hochformat und halbes Querformat (Splitscreen neben einem Video): Ring zwischen den Randflächen, darunter
 * vier flache Karten in zwei Reihen, Zeitleiste, die zwei Stufentasten und die Tastenleiste.
 */
@Composable
private fun ColumnScope.NarrowBody(ui: CockpitUi) {
    val sizes = ui.sizes
    val gap = sizes.gap
    val row = Arrangement.spacedBy(gap)
    BoxWithConstraints(if (ui.scrolls) Modifier.fillMaxWidth().height(sizes.stageWhenScrolling(ui.details)) else Modifier.weight(1f).fillMaxWidth()) {
        // nie negativ: in sehr schmalen Fenstern ist der Platz neben den Randflächen kleiner als null (Befund H1)
        val diameter = min(maxHeight, maxWidth - sizes.edge * 2 - gap * 2).coerceAtLeast(MIN_RING_DIAMETER)
        RingGlow(ui, diameter, Modifier.align(Alignment.Center))
        Row(Modifier.fillMaxSize(), horizontalArrangement = row) {
            Edge(ui, plus = false)
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                MetricRing(ui.ring, ui.ringProgress, ui.arcColor, diameter, onClick = ui.onRing.takeIf { ui.ring.metric != Metric.POWER })
            }
            Edge(ui, plus = true)
        }
    }
    val (left, right) = detailValues(ui.state)
    if (ui.details && ui.tight) {
        // halbe Breite: Die Höhe reicht nicht für Karten und Listen. „Werte“ tauscht deshalb Karten und Zeitleiste
        // gegen eine Zeile mit den vier Hauptwerten und die zwei Listen – auf derselben Fläche.
        Row(Modifier.fillMaxWidth().height(sizes.miniRow), horizontalArrangement = row) {
            MiniValue(ui.time, Modifier.weight(1f).fillMaxHeight(), onClick = ui.onNote.takeIf { ui.hasNote })
            for (home in listOf(Metric.HEART, Metric.CADENCE, Metric.ALPHA)) {
                MiniValue(ui.slot(home), Modifier.weight(1f).fillMaxHeight()) { ui.onSwap(home) }
            }
        }
        Row(Modifier.fillMaxWidth().height(sizes.card * 2 + sizes.timeline + gap - sizes.miniRow), horizontalArrangement = row) {
            DetailList(left, Modifier.weight(1f).fillMaxHeight(), dense = true)
            DetailList(right, Modifier.weight(1f).fillMaxHeight(), dense = true)
        }
    } else {
        val card = Modifier.weight(1f).fillMaxHeight()
        Row(Modifier.fillMaxWidth().height(sizes.card), horizontalArrangement = row) {
            TimeCard(ui, true, card)
            SlotCard(ui, Metric.HEART, true, card)
        }
        Row(Modifier.fillMaxWidth().height(sizes.card), horizontalArrangement = row) {
            SlotCard(ui, Metric.CADENCE, true, card)
            SlotCard(ui, Metric.ALPHA, true, card)
        }
        if (ui.details) {
            Row(Modifier.fillMaxWidth().height(sizes.lists), horizontalArrangement = row) {
                DetailList(left, Modifier.weight(1f).fillMaxHeight())
                DetailList(right, Modifier.weight(1f).fillMaxHeight())
            }
        }
        TimelineBar(ui)
    }
    Controls(ui, Modifier.fillMaxWidth().height(sizes.stepper), if (ui.tight) 64.dp else 76.dp)
    Row(Modifier.fillMaxWidth().height(sizes.dock), horizontalArrangement = row) {
        Main(ui, Modifier.weight(1.5f).fillMaxHeight())
        NextButton(ui, Modifier.weight(1f).fillMaxHeight())
        MarkerButton(ui, Modifier.weight(1f).fillMaxHeight())
        DetailsButton(ui, Modifier.weight(1f).fillMaxHeight())
        MoreButton(ui, Modifier.weight(1f).fillMaxHeight())
    }
}

/** Weicher Schein hinter dem Ring in der Farbe der aktuellen Zone bzw. des Messwerts. */
@Composable
private fun RingGlow(ui: CockpitUi, diameter: Dp, modifier: Modifier) {
    val color = ui.ring.chip?.color ?: ui.ring.tint
    Box(modifier.requiredSize(diameter * 1.45f).background(Brush.radialGradient(listOf(color.copy(alpha = 0.13f), Color.Transparent))))
}

/** Karte auf dem Platz eines Messwerts. Antippen holt den Wert in den Ring (und die Leistung auf diesen Platz) bzw. zurück. */
@Composable
private fun SlotCard(ui: CockpitUi, home: Metric, flat: Boolean, modifier: Modifier) {
    val lines = if (!flat) 3 else if (ui.sizes.narrow && !ui.tight) 3 else 2
    MetricCard(
        ui.slot(home), flat, modifier, lines = lines,
        valueSize = if (!flat) 64.sp else if (ui.tight) 34.sp else 38.sp,
        tappable = true, onClick = { ui.onSwap(home) },
    )
}

/** Zeitkarte: Antippen hält die Bemerkung des Abschnitts fest bzw. blendet sie wieder aus. */
@Composable
private fun TimeCard(ui: CockpitUi, flat: Boolean, modifier: Modifier) {
    val lines = if (!flat) 3 else if (ui.sizes.narrow && !ui.tight) 3 else 2
    MetricCard(
        ui.time, flat, modifier, lines = lines,
        valueSize = if (!flat) 64.sp else if (ui.tight) 34.sp else 38.sp,
        tappable = ui.hasNote, onClick = ui.onNote.takeIf { ui.hasNote },
    )
}

/** Plan-Zeitleiste zwischen gefahrener Zeit (links) und Restzeit (rechts) – beide Seiten gleich aufgebaut. */
@Composable
private fun TimelineBar(ui: CockpitUi) {
    val player = ui.state.player
    val small = ui.tight
    Row(
        Modifier.fillMaxWidth().height(ui.sizes.timeline).clip(RoundedCornerShape(Radius.Button)).background(Palette.Surface).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TimeCell("gefahren", formatDuration(player?.totalElapsedS ?: 0), small)
        PlanTimeline(
            ui.workout, ui.athlete, player?.stepIndex ?: 0, player?.elapsedInStepS ?: 0, player?.stepDurationS, ui.started,
            Modifier.weight(1f).fillMaxHeight().padding(vertical = if (small) 6.dp else 8.dp).clip(RoundedCornerShape(6.dp)),
        )
        TimeCell("noch", formatDuration(player?.totalRemainingS), small)
    }
}

@Composable
private fun TimeCell(label: String, value: String, small: Boolean) {
    Column(Modifier.width(if (small) 72.dp else 88.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = Palette.TextDim, style = numberStyle(if (small) 10.sp else 11.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
        Text(value, style = numberStyle(if (small) 16.sp else 19.sp, FontWeight.Bold), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun Main(ui: CockpitUi, modifier: Modifier) {
    MainButton(ui.state.status, modifier, onStart = { ui.controller.start() }, onPause = { ui.controller.pause() }, onResume = { ui.controller.resume() }, onStop = ui.onStop)
}

@Composable
private fun NextButton(ui: CockpitUi, modifier: Modifier) {
    // Im FTP-Test nur beim Ein- und Ausfahren; aus Testblock und Erholung führt die Taste der Phase
    val free = ui.testPhase == null || ui.testPhase == TestPhase.WARMUP || ui.testPhase == TestPhase.COOLDOWN
    DockButton(Icons.Rounded.SkipNext, "Nächster", modifier, enabled = ui.started && free) { ui.controller.skipForward() }
}

@Composable
private fun MarkerButton(ui: CockpitUi, modifier: Modifier) {
    DockButton(Icons.Rounded.BookmarkBorder, "Marke", modifier, enabled = ui.canMark, onClick = ui.onMarker)
}

@Composable
private fun DetailsButton(ui: CockpitUi, modifier: Modifier) {
    DockButton(Icons.AutoMirrored.Rounded.ViewList, "Werte", modifier, active = ui.details, onClick = ui.onDetails)
}

@Composable
private fun MoreButton(ui: CockpitUi, modifier: Modifier) {
    DockButton(Icons.Rounded.MoreHoriz, "Mehr", modifier, onClick = ui.onMore)
}

/** Randfläche: verstellt die Leistung, im All-out eines FTP-Tests die Steigung. In der Rampe liegt das Soll fest. */
@Composable
private fun Edge(ui: CockpitUi, plus: Boolean) {
    EdgeButtons(
        plus, ui.sizes.gap, Modifier.width(ui.sizes.edge).fillMaxHeight(),
        control = if (ui.allOut) EdgeControl.GRADE else EdgeControl.POWER, enabled = ui.testPhase != TestPhase.RAMP,
        onStep = if (ui.allOut) ui.controller::adjustGrade else ui.controller::adjustBiasPercent,
    )
}

/** Mitte der Leiste: zwei gleich breite Stufentasten. Im FTP-Test stehen dort die Bedienelemente der laufenden Phase. */
@Composable
private fun Controls(ui: CockpitUi, modifier: Modifier, stepWidth: Dp) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(ui.sizes.gap)) {
        val slot = Modifier.weight(1f).fillMaxHeight()
        when (ui.testPhase) {
            null -> {
                DurationStepper(ui, slot, stepWidth)
                HrStepper(ui, slot, stepWidth)
            }
            TestPhase.WARMUP -> {
                DurationStepper(ui, slot, stepWidth)
                PowerStepper(ui, slot, stepWidth)
            }
            TestPhase.LEAD_IN, TestPhase.SPRINT, TestPhase.TRIAL -> {
                GradeStepper(ui, slot, stepWidth)
                ActionButton("Test abbrechen", "ohne Ergebnis", slot, Palette.tinted(Palette.Error, 0.22f), Palette.ErrorOnTint, ui.onTest)
            }
            TestPhase.RECOVERY -> {
                PowerStepper(ui, slot, stepWidth)
                ActionButton("Erholung verkürzen / Weiter", "20 min empfohlen", slot, onClick = ui.onTest)
            }
            TestPhase.RAMP -> ActionButton("Ausbelastung / Test beenden", "sofort ins Ausfahren", slot, Palette.Error, Palette.OnError, ui.onTest)
            TestPhase.COOLDOWN -> {
                DurationStepper(ui, slot, stepWidth)
                val result = ui.state.ftpTest?.result
                val ftp = result?.ftpW?.takeIf { result.valid }
                if (ftp != null) {
                    ActionButton("Ergebnis ansehen", "neue FTP $ftp W", slot, Palette.Ok, Palette.OnOk, ui.onTest)
                } else {
                    ActionButton("Ergebnis ansehen", result?.let { "Test ${invalidText(it)}" } ?: "", slot, onClick = ui.onTest)
                }
            }
        }
    }
}

/** Steigung, gegen die im All-out gefahren wird; im Vorlauf schon die, mit der er beginnt */
@Composable
private fun GradeStepper(ui: CockpitUi, modifier: Modifier, stepWidth: Dp) {
    val lead = ui.state.ftpTest?.lead
    Stepper(
        if (lead != null) "Startsteigung" else "Steigung ± 0,5 %", gradeText(lead?.startGradePct ?: ui.state.player?.gradePct), modifier, stepWidth,
        onMinus = { ui.controller.adjustGrade(-0.5) }, onPlus = { ui.controller.adjustGrade(0.5) },
    )
}

/** Sollleistung des laufenden Abschnitts in Watt */
@Composable
private fun PowerStepper(ui: CockpitUi, modifier: Modifier, stepWidth: Dp) {
    Stepper(
        "Leistung ± 5 W", "${formatInt(ui.state.player?.baseTargetW?.roundToInt())} W", modifier, stepWidth,
        onMinus = { ui.controller.adjustBiasWatts(-5.0) }, onPlus = { ui.controller.adjustBiasWatts(5.0) },
    )
}

/** Dauer des laufenden Abschnitts um eine Minute kürzen oder verlängern; die Mitte zeigt die aktuelle Dauer. */
@Composable
private fun DurationStepper(ui: CockpitUi, modifier: Modifier, stepWidth: Dp) {
    val duration = ui.state.player?.stepDurationS
    Stepper(
        "Dauer ± 1 min", if (duration != null) formatDuration(duration) else "offen", modifier, stepWidth,
        onMinus = { ui.controller.adjustStep(-60) }, onPlus = { ui.controller.adjustStep(60) },
    )
}

/**
 * Puls-Grenze: − und + verstellen die Grenze (bzw. die Korrektur der Automatik), die Mitte schaltet HR+ ein und
 * aus. Der Umschalter „Zonen-Automatik ↔ feste Grenze“ liegt im Blatt „Mehr“.
 */
@Composable
private fun HrStepper(ui: CockpitUi, modifier: Modifier, stepWidth: Dp) {
    val on = ui.state.hrPlusEnabled
    Stepper(
        if (on) "HR+ an · ${hrLimitOrigin(ui.state)}" else "HR+ aus", hrLimitValue(ui.state, ui.settings), modifier, stepWidth,
        accent = Palette.HeartRate, centerActive = on, valueDim = !on,
        onMinus = { ui.controller.adjustHrLimit(-1) }, onPlus = { ui.controller.adjustHrLimit(1) }, onCenter = { ui.controller.toggleHrPlus() },
    )
}

// ---------------------------------------------------------------------------------------------------------------
// Kopfzeile
// ---------------------------------------------------------------------------------------------------------------

@Composable
private fun TopBar(
    workout: Workout,
    state: RideState,
    headline: TestHeadline?,
    trainer: LinkState,
    heart: LinkState,
    ecgActive: Boolean,
    commandRejected: Boolean,
    devices: DeviceManager,
    narrow: Boolean,
    tight: Boolean,
    onMenu: () -> Unit,
) {
    val player = state.player
    val simButtons: @Composable () -> Unit = {
        // Im FTP-Test braucht die Anweisung den Platz; dort zählen nur der Gang (jeder Druck schaltet schwerer) und „Tretpause“
        if (headline == null) {
            SimButton("HF-Spike") { devices.inject(SimArtifact.SPIKE) }
            SimButton("Aussetzer") { devices.inject(SimArtifact.MISSED_BEAT) }
            SimButton("Funkloch") { devices.inject(SimArtifact.DROPOUT) }
        } else {
            var gear by remember { mutableStateOf(devices.simulatedGear) }
            SimButton(gear.toString()) {
                gear = SimGear.ALL[(SimGear.ALL.indexOf(gear) - 1).mod(SimGear.ALL.size)]
                devices.simulatedGear = gear
            }
        }
        var pedaling by remember { mutableStateOf(devices.simulatedPedaling) }
        SimButton(if (pedaling) "Tretpause" else "Treten") {
            pedaling = !pedaling
            devices.simulatedPedaling = pedaling
        }
    }
    val badges: @Composable (Boolean) -> Unit = { labels ->
        DeviceBadge("Trainer", Palette.link(trainer), state.trainerFresh || trainer != LinkState.CONNECTED, labels)
        DeviceBadge("Gurt", Palette.link(heart), state.heartFresh || heart != LinkState.CONNECTED, labels)
        DeviceBadge("EKG", if (ecgActive) Palette.Ok else Palette.TextFaint, true, labels)
    }
    val warning: @Composable () -> Unit = {
        // vor dem Start geht nur die Steigung hinaus, mit der ein Test den Trainer prüft
        val slope = player?.gradePct != null || state.status == PlayerStatus.READY
        Text("Trainer bestätigt ${if (slope) "Steigung" else "Soll"} nicht", color = Palette.Warn, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
    }
    if (narrow) {
        // schmal: Gerätestatus, Akku und Uhrzeit bleiben immer ganz sichtbar; Name und Schritt kürzen mit „…“
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth().height(if (tight) 30.dp else 36.dp), verticalAlignment = Alignment.CenterVertically) {
                MenuButton(onMenu, small = true)
                FitText(
                    workout.name + (player?.let { " · ${it.stepIndex + 1}/${it.stepCount}" } ?: ""),
                    MaterialTheme.typography.bodyLarge.copy(color = Palette.TextDim),
                    Modifier.weight(1f).padding(horizontal = 10.dp),
                )
                badges(!tight)
                SystemStatus(Modifier.padding(start = 12.dp, end = 4.dp))
            }
            if (headline != null) {
                Box(Modifier.fillMaxWidth().height(HEADLINE_ROW), contentAlignment = Alignment.Center) { Headline(headline) }
            }
            if (devices.isSimulated || commandRejected) {
                Row(Modifier.fillMaxWidth().height(HEADLINE_ROW).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    if (commandRejected) {
                        warning()
                        Spacer(Modifier.width(12.dp))
                    }
                    if (devices.isSimulated) simButtons()
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        MenuButton(onMenu, small = false)
        // Linker Block nimmt den ganzen freien Platz, damit Geräte, Akku und Uhrzeit bündig am rechten Rand stehen
        Row(Modifier.weight(1f).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (headline != null) {
                Headline(headline)
            } else {
                FitText(workout.name, MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = Palette.Text), Modifier.weight(1f, fill = false))
                if (player != null) {
                    // Mit den Knöpfen des Simulators wird es eng: dann entfallen die Striche, der Name hat Vorrang
                    if (!devices.isSimulated) {
                        Spacer(Modifier.width(14.dp))
                        StepPips(player.stepIndex, player.stepCount)
                    }
                    Text("Schritt ${player.stepIndex + 1} von ${player.stepCount}", Modifier.padding(start = 14.dp), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        if (devices.isSimulated) {
            simButtons()
            Spacer(Modifier.width(8.dp))
        }
        if (commandRejected) {
            warning()
            Spacer(Modifier.width(4.dp))
        }
        badges(true)
        // Das Cockpit läuft im Vollbild ohne Statusleiste: Uhrzeit und Akkustand dezent ganz rechts
        SystemStatus(Modifier.padding(start = 14.dp, end = 4.dp))
    }
}

/** Anweisung des FTP-Tests; Countdown und Warnungen in Orange. */
@Composable
private fun Headline(headline: TestHeadline) {
    FitText(
        headline.text,
        MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold, color = if (headline.urgent) Palette.Warn else Palette.Text),
    )
}

@Composable
private fun MenuButton(onMenu: () -> Unit, small: Boolean) {
    Box(
        Modifier.size(width = if (small) 44.dp else 52.dp, height = if (small) 30.dp else 40.dp).clip(RoundedCornerShape(12.dp)).background(Palette.SurfaceHigh).clickable(onClick = onMenu),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Menu, contentDescription = "Übersicht", tint = Palette.Text, modifier = Modifier.size(if (small) 20.dp else 24.dp))
    }
}

/** Die Schritte des Workouts als kurze Striche: erledigt, laufend, offen. Bei sehr vielen Schritten entfällt die Reihe. */
@Composable
private fun StepPips(index: Int, count: Int) {
    if (count !in 2..MAX_PIPS) return
    Row(Modifier.width((count * 26).coerceAtMost(230).dp), horizontalArrangement = Arrangement.spacedBy(if (count > 14) 2.dp else 4.dp)) {
        repeat(count) { i ->
            val color = when {
                i < index -> Palette.TextDim.copy(alpha = 0.75f)
                i == index -> Palette.Accent
                else -> Palette.Outline
            }
            Box(Modifier.weight(1f).height(5.dp).clip(CircleShape).background(color))
        }
    }
}

private const val MAX_PIPS = 40

/** Zeile der Kopfzeile für die Anweisung des FTP-Tests bzw. die Knöpfe des Simulators (schmal) */
private val HEADLINE_ROW = 34.dp

/** kleinster Ringdurchmesser; darunter ragt der Ring über seinen Platz hinaus, statt das Layout zu sprengen */
private val MIN_RING_DIAMETER = 96.dp

@Composable
private fun SimButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier
            .padding(horizontal = 3.dp)
            .clip(RoundedCornerShape(Radius.Chip))
            .background(Palette.SurfaceHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Palette.Text, maxLines = 1, softWrap = false,
    )
}

/**
 * @param fresh `false`: verbunden, aber es kommen gerade keine Werte
 * @param labels `false`: nur der Punkt (halbe Breite)
 */
@Composable
private fun DeviceBadge(label: String, color: Color, fresh: Boolean, labels: Boolean) {
    Row(Modifier.padding(start = if (labels) 12.dp else 7.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (fresh) color else Palette.Warn)
        if (labels) {
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, maxLines = 1, softWrap = false)
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Bemerkungen
// ---------------------------------------------------------------------------------------------------------------

/** Bemerkung, die über der Zeitleiste eingeblendet wird. */
internal data class CockpitNote(val title: String, val text: String, val detail: String? = null)

/** Sekunden, die eine Bemerkung zu Beginn eines Abschnitts von selbst sichtbar bleibt */
private const val NOTE_SECONDS = 15

private fun stepHasNote(step: WorkoutStep?): Boolean = step != null && (!step.text.isNullOrBlank() || !step.section.isNullOrBlank())

/**
 * Bemerkung eines Schritts, sofern sie mehr sagt als sein Name; sonst `null`. Bei Workouts aus Intervals.icu ist der
 * Name meist die Bemerkung selbst (samt „2/5“), und der steht schon in der Zeitkarte.
 */
private fun stepRemark(step: WorkoutStep): String? = step.text?.trim()?.takeIf { it.isNotEmpty() && !step.name.startsWith(it) }

/**
 * Wählt die Bemerkung, die gerade gezeigt wird: vor dem Start das Ziel des Workouts, zu Beginn eines Abschnitts dessen
 * Bemerkung, wenn sie mehr sagt als sein Name. Was als Nächstes kommt, steht in der Zeitkarte und wird angesagt; dafür
 * gibt es bewusst keine Einblendung. Festgehalten ([pinned]) bleibt die Bemerkung des laufenden Abschnitts stehen.
 * Im gestarteten FTP-Test steht alles in der Kopfzeile.
 */
internal fun cockpitNote(workout: Workout, state: RideState, pinned: Boolean, dismissedAtStep: Int): CockpitNote? {
    val player = state.player ?: return null
    val dismissed = dismissedAtStep == player.stepIndex
    val goal = workout.description.trim().takeIf { it.isNotEmpty() }
    val goalNote = goal?.let { CockpitNote("Ziel des Workouts", it) }
    if (state.status == PlayerStatus.FINISHED || showsHeadline(workout, state)) return null
    if (state.status == PlayerStatus.READY) return goalNote.takeIf { pinned || !dismissed }
    val step = player.step ?: return null
    val title = step.section?.takeIf { it.isNotBlank() } ?: "Bemerkung"
    if (pinned) return if (stepHasNote(step)) CockpitNote(title, step.text?.takeIf { it.isNotBlank() } ?: step.name, goal) else goalNote
    if (dismissed || player.elapsedInStepS >= NOTE_SECONDS) return null
    return stepRemark(step)?.let { CockpitNote(title, it) }
}

@Composable
private fun NoteBanner(note: CockpitNote, tight: Boolean, modifier: Modifier, onDismiss: () -> Unit) {
    val shape = RoundedCornerShape(Radius.Button)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Palette.tinted(Palette.Accent, 0.16f, Palette.SurfaceTop))
            .border(1.dp, Palette.Accent.copy(alpha = 0.45f), shape)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 16.dp, vertical = if (tight) 7.dp else 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(note.title.uppercase(), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, color = Palette.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Rounded.Close, contentDescription = "ausblenden", tint = Palette.TextDim, modifier = Modifier.size(16.dp))
        }
        Text(note.text, style = MaterialTheme.typography.titleMedium, maxLines = if (tight) 2 else 3, overflow = TextOverflow.Ellipsis)
        if (note.detail != null) {
            Text(note.detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = if (tight) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Blätter: Mehr, Marke, Beenden, FTP-Test
// ---------------------------------------------------------------------------------------------------------------

/** Die Marken in der Reihenfolge von Auswahl und Tasten 1–4; das Metronom zeigt, was ein Druck auslöst. */
private fun markerChoices(state: RideState): List<MarkerKind> = listOf(
    MarkerKind.SIGH, MarkerKind.BREATH_HOLD, MarkerKind.DRINK,
    if (state.metronomeOn) MarkerKind.METRONOME_OFF else MarkerKind.METRONOME_ON,
)

private fun markerIcon(kind: MarkerKind): ImageVector = when (kind) {
    MarkerKind.SIGH -> Icons.Rounded.Air
    MarkerKind.BREATH_HOLD -> Icons.Rounded.PauseCircleOutline
    MarkerKind.DRINK -> Icons.Rounded.LocalDrink
    MarkerKind.METRONOME_ON -> Icons.Rounded.MusicNote
    MarkerKind.METRONOME_OFF -> Icons.Rounded.MusicOff
}

/**
 * Gemeinsamer Rahmen der Blätter: Titel mittig, darunter große Kacheln, unten „Schließen“ über die ganze Breite.
 *
 * @param closeIcon Schließen als Symbol in der Titelzeile, wenn unten der Platz fehlt
 */
@Composable
internal fun CockpitSheet(title: String, onDismiss: () -> Unit, closeLabel: String? = "Schließen", closeIcon: Boolean = false, maxWidth: Dp = 620.dp, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(28.dp)
        Column(
            Modifier
                .padding(16.dp)
                .widthIn(max = maxWidth)
                .fillMaxWidth()
                .clip(shape)
                .background(Palette.Surface)
                .border(1.dp, Palette.Outline, shape)
                .verticalScroll(rememberScrollState())
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.fillMaxWidth().padding(bottom = 4.dp), contentAlignment = Alignment.Center) {
                Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                if (closeIcon) {
                    Icon(
                        Icons.Rounded.Close, contentDescription = "Schließen", tint = Palette.TextDim,
                        modifier = Modifier.align(Alignment.CenterEnd).clip(CircleShape).clickable(onClick = onDismiss).padding(2.dp).size(28.dp),
                    )
                }
            }
            content()
            if (closeLabel != null) {
                Box(
                    Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(Radius.Button)).background(Palette.SurfaceHigh).clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(closeLabel, style = MaterialTheme.typography.titleMedium, color = Palette.TextDim)
                }
            }
        }
    }
}

@Composable
private fun TileRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().height(92.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/** Große Kachel eines Blatts: Symbol, Beschriftung und eine erklärende Zeile, alles mittig. */
@Composable
private fun RowScope.Tile(
    icon: ImageVector,
    label: String,
    hint: String,
    enabled: Boolean = true,
    background: Color = Palette.SurfaceHigh,
    content: Color = Palette.Text,
    onClick: () -> Unit,
) {
    val tint = if (enabled) content else Palette.TextFaint.copy(alpha = 0.55f)
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .clip(RoundedCornerShape(Radius.Button))
            .background(if (enabled) background else Palette.Background)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
        FitText(label, MaterialTheme.typography.titleSmall.copy(color = tint, fontWeight = FontWeight.Bold))
        // auf farbiger Kachel folgt die Erklärung der Schriftfarbe der Kachel, sonst wäre sie kaum lesbar
        val hintColor = if (!enabled) tint else if (background == Palette.SurfaceHigh) Palette.TextDim else content.copy(alpha = 0.8f)
        FitText(hint, MaterialTheme.typography.bodySmall.copy(color = hintColor))
    }
}

/** Blatt „Mehr“: alles, was während der Fahrt selten gebraucht wird – nichts davon ist entfallen. */
@Composable
private fun MoreSheet(state: RideState, phase: TestPhase?, settings: AppSettings, controller: RideController, onDismiss: () -> Unit) {
    val started = state.status != PlayerStatus.READY
    val bias = biasText(state)
    CockpitSheet("Mehr", onDismiss) {
        TileRow {
            Tile(Icons.Rounded.SkipPrevious, "Zurück", "vorheriger Schritt", enabled = started && (phase == null || phase == TestPhase.WARMUP)) { controller.skipBack() }
            Tile(Icons.Rounded.Flag, "Runde", "Runde ${state.lapIndex + 1} abschließen", enabled = state.status == PlayerStatus.RUNNING) {
                controller.lap()
                onDismiss()
            }
            Tile(Icons.Rounded.MonitorHeart, "EKG", if (state.ecgFresh) "Ausschnitt sichern" else "kein EKG-Signal", enabled = state.ecgFresh) {
                controller.markEcg()
                onDismiss()
            }
        }
        // In den Testblöcken liegt das Soll fest, im Vorlauf gibt es keines
        if (phase?.scored != true && phase != TestPhase.LEAD_IN) {
            Stepper(
                "Leistung ± 5 W", bias ?: "ohne Korrektur", Modifier.fillMaxWidth().height(76.dp), stepWidth = 120.dp, valueDim = bias == null,
                container = Palette.SurfaceHigh,
                onMinus = { controller.adjustBiasWatts(-5.0) }, onPlus = { controller.adjustBiasWatts(5.0) },
            )
        }
        TileRow {
            Tile(Icons.Rounded.RestartAlt, "Korrektur zurücksetzen", if (bias != null) "Leistung wieder nach Plan" else "keine Korrektur aktiv", enabled = bias != null) { controller.resetBias() }
            // wechselt zwischen Zonen-Automatik und fester Grenze; ± der Puls-Grenze verstellt dann Korrektur bzw. Grenze
            Tile(
                Icons.Rounded.Tune, if (settings.hrLimitFromZone) "Puls-Grenze: Automatik" else "Puls-Grenze: fest",
                if (settings.hrLimitFromZone) "tippen für feste Grenze" else "tippen für Zonen-Automatik",
            ) { controller.toggleHrLimitMode() }
        }
        if (!started) {
            TileRow {
                Tile(Icons.Rounded.Close, "Workout schließen", "zurück zur Übersicht, nichts wird gespeichert") {
                    onDismiss()
                    controller.stop()
                }
            }
        }
    }
}

/** Blatt „Marke“: Seufzer, Atem anhalten, Trinken, Metronom an/aus – dieselben vier wie die Tasten 1–4. */
@Composable
private fun MarkerSheet(state: RideState, controller: RideController, onDismiss: () -> Unit) {
    CockpitSheet("Marke setzen", onDismiss) {
        for (pair in markerChoices(state).chunked(2)) {
            TileRow {
                for (kind in pair) {
                    Tile(markerIcon(kind), kind.label, "Taste ${kind.key}") {
                        controller.mark(kind)
                        onDismiss()
                    }
                }
            }
        }
    }
}

/** Rückfrage vor dem Verkürzen der Erholung im RPO-Test */
@Composable
private fun ShortenSheet(controller: RideController, onDismiss: () -> Unit) {
    CockpitSheet("Erholung verkürzen?", onDismiss, closeLabel = null) {
        SheetText("Für ein gültiges Ergebnis sind 20 Minuten empfohlen. Nach kürzerer Erholung fallen die 12 Minuten schwächer aus, und die FTP wird zu niedrig.")
        TileRow {
            Tile(Icons.Rounded.PlayArrow, "Weiter erholen", "wie geplant", background = Palette.Ok, content = Palette.OnOk, onClick = onDismiss)
            Tile(Icons.Rounded.SkipNext, "Verkürzen", "12 min beginnen in ${FtpTestProtocols.LEAD_IN_S} s") {
                onDismiss()
                controller.skipForward()
            }
        }
    }
}

/** Rückfrage vor dem Abbruch eines All-outs */
@Composable
private fun EndTestSheet(controller: RideController, onDismiss: () -> Unit) {
    CockpitSheet("Test abbrechen?", onDismiss, closeLabel = null) {
        SheetText("Der Test bleibt dann unvollständig und liefert keine FTP. Es geht sofort ins Ausfahren, die Fahrt wird wie jede andere gespeichert.")
        TileRow {
            Tile(Icons.Rounded.PlayArrow, "Weiterfahren", "Test läuft weiter", background = Palette.Ok, content = Palette.OnOk, onClick = onDismiss)
            Tile(Icons.Rounded.Stop, "Abbrechen", "sofort ausfahren", background = Palette.tinted(Palette.Error, 0.22f), content = Palette.ErrorOnTint) {
                onDismiss()
                controller.endTest()
            }
        }
    }
}

@Composable
private fun SheetText(text: String) {
    Text(text, Modifier.fillMaxWidth().padding(bottom = 4.dp), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
}

/** Blatt „Fahrt beenden?“: Verwerfen braucht zwei Drücke, damit keine echte Einheit versehentlich verloren geht. */
@Composable
private fun StopSheet(controller: RideController, onDismiss: () -> Unit) {
    var confirmDiscard by remember { mutableStateOf(false) }
    CockpitSheet("Fahrt beenden?", onDismiss, closeLabel = null) {
        SheetText("Beenden schließt die Aufzeichnung ab und speichert sie als FIT-Datei. Verwerfen löscht sie, ohne etwas zu speichern oder hochzuladen.")
        TileRow {
            Tile(
                Icons.Rounded.DeleteOutline, if (confirmDiscard) "Wirklich verwerfen" else "Verwerfen", if (confirmDiscard) "nochmal tippen" else "nichts speichern",
                background = Palette.tinted(Palette.Error, if (confirmDiscard) 0.42f else 0.22f), content = Palette.ErrorOnTint,
            ) {
                if (confirmDiscard) {
                    onDismiss()
                    controller.discard()
                } else {
                    confirmDiscard = true
                }
            }
            Tile(Icons.Rounded.PlayArrow, "Weiterfahren", "zurück zur Fahrt", onClick = onDismiss)
            Tile(Icons.Rounded.Check, "Beenden", "und speichern", background = Palette.Ok, content = Palette.OnOk) {
                onDismiss()
                controller.stop()
            }
        }
    }
}
