package de.ergcockpit.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ergcockpit.core.control.HrLimitSource
import de.ergcockpit.core.control.LimiterState
import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutStep
import de.ergcockpit.core.engine.LinkState
import de.ergcockpit.core.engine.MarkerKind
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.sim.SimArtifact
import de.ergcockpit.core.workout.PlayerStatus
import de.ergcockpit.data.AppSettings
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.ride.RideController
import org.koin.compose.koinInject

/** Live-Cockpit: alles Wichtige ohne Scrollen, große Ziffern, große Tasten. */
@Composable
fun CockpitScreen(onMenu: () -> Unit) {
    val controller: RideController = koinInject()
    val devices: DeviceManager = koinInject()
    val settingsStore: SettingsStore = koinInject()
    val workout by controller.workout.collectAsStateWithLifecycle()
    val state by controller.state.collectAsStateWithLifecycle()
    val chart by controller.chart.collectAsStateWithLifecycle()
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

    var confirmStop by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val athlete = remember(settings) { settings.athlete() }
    val player = state.player
    val elapsed = player?.totalElapsedS ?: 0
    val plan = remember(current, athlete, player?.stepIndex, player?.stepDurationS, elapsed / 5) {
        planFrom(current, athlete, elapsed, player?.stepIndex ?: 0, player?.elapsedInStepS ?: 0, player?.stepDurationS)
    }

    // Anordnung nach Fenstergröße: breit (Querformat), schmal (Hochformat) und schmal + niedrig (halbe Breite
    // im Splitscreen). Reicht die Höhe für die festen Teile nicht, wird die Seite scrollbar statt abgeschnitten.
    val layout = LocalWindowLayout.current
    val narrow = layout.narrow
    val tight = narrow && layout.short
    val scrolls = layout.height < (if (narrow) SCROLL_BELOW_NARROW else SCROLL_BELOW_WIDE)
    val gap = if (tight) 6.dp else 8.dp

    // Bemerkung zum Abschnitt: erscheint von selbst zu Beginn und kurz vor dem Wechsel; ein Druck auf die
    // Intervallanzeige hält sie fest, ein Druck auf die Bemerkung blendet sie für diesen Abschnitt aus.
    var notePinned by remember { mutableStateOf(false) }
    var noteDismissedAt by remember { mutableStateOf(-1) }
    val note = cockpitNote(current, state, settings, notePinned, noteDismissedAt)

    // Tasten 1–4 einer angeschlossenen (Bluetooth-)Tastatur setzen Marken wie das Menü der Taste „Marke“
    val keyFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { keyFocus.requestFocus() } }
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
                .padding(horizontal = if (narrow) 8.dp else 12.dp, vertical = gap)
                .then(if (scrolls) Modifier.verticalScroll(rememberScrollState()) else Modifier),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            TopBar(current, state, trainerState, heartState, ecgActive, accepted == false && trainerInfo?.supportsErg != false, devices, narrow, onMenu)
            Box(if (scrolls) Modifier.fillMaxWidth().height(CHART_HEIGHT_SCROLLING) else Modifier.weight(1f).fillMaxWidth()) {
                Panel(Modifier.fillMaxSize(), padding = 6.dp) {
                    RideChart(chart, plan, elapsed, athlete, if (state.hrPlusActive) state.hrLimitBpm else null, Modifier.fillMaxSize())
                }
                if (note != null) {
                    NoteBanner(note, tight, Modifier.align(Alignment.TopCenter)) {
                        notePinned = false
                        noteDismissedAt = player?.stepIndex ?: -1
                    }
                }
            }
            IntervalHud(state, settings, narrow, tight, hasNote = stepHasNote(player?.step) || current.description.isNotBlank()) {
                notePinned = !notePinned
                noteDismissedAt = -1
            }
            if (narrow) {
                // zwei Reihen mit je zwei Kacheln: gleiche Kachelbreite wie im Querformat
                val tileHeight = if (tight) 84.dp else 118.dp
                val valueSize = if (tight) 44.sp else 58.sp
                Row(Modifier.fillMaxWidth().height(tileHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    PowerTile(state, valueSize)
                    HeartTile(state, valueSize)
                }
                Row(Modifier.fillMaxWidth().height(tileHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    CadenceTile(state, valueSize)
                    DfaTile(state, valueSize)
                }
            } else {
                Row(Modifier.fillMaxWidth().height(128.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PowerTile(state, 60.sp)
                    HeartTile(state, 60.sp)
                    CadenceTile(state, 60.sp)
                    DfaTile(state, 60.sp)
                }
            }
            SecondaryStrip(state, narrow, tight)
            ControlBar(state, settings, controller, narrow, tight, onStop = { if (state.status == PlayerStatus.READY) controller.stop() else confirmStop = true })
        }
        if (flash.value > 0f) Box(Modifier.fillMaxSize().background(flashColor.copy(alpha = flash.value)))
    }

    if (confirmStop) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Fahrt beenden?") },
            text = { Text("Beenden schließt die Aufzeichnung ab und speichert sie als FIT-Datei. Verwerfen löscht sie, ohne etwas zu speichern oder hochzuladen.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStop = false
                    controller.stop()
                }) { Text("Beenden und speichern") }
            },
            dismissButton = {
                Row {
                    // Verwerfen braucht zwei Drücke, damit keine echte Einheit versehentlich verloren geht
                    TextButton(onClick = {
                        if (confirmDiscard) {
                            confirmDiscard = false
                            confirmStop = false
                            controller.discard()
                        } else {
                            confirmDiscard = true
                        }
                    }) { Text(if (confirmDiscard) "Wirklich verwerfen" else "Verwerfen", color = Palette.Error) }
                    TextButton(onClick = { confirmStop = false }) { Text("Weiterfahren") }
                }
            },
        )
    } else if (confirmDiscard) {
        confirmDiscard = false
    }
}

@Composable
private fun TopBar(
    workout: Workout,
    state: RideState,
    trainer: LinkState,
    heart: LinkState,
    ecgActive: Boolean,
    commandRejected: Boolean,
    devices: DeviceManager,
    narrow: Boolean,
    onMenu: () -> Unit,
) {
    val player = state.player
    val simButtons: @Composable () -> Unit = {
        SimButton("HF-Spike") { devices.inject(SimArtifact.SPIKE) }
        SimButton("Aussetzer") { devices.inject(SimArtifact.MISSED_BEAT) }
        SimButton("Funkloch") { devices.inject(SimArtifact.DROPOUT) }
        var pedaling by remember { mutableStateOf(devices.simulatedPedaling) }
        SimButton(if (pedaling) "Tretpause" else "Treten") {
            pedaling = !pedaling
            devices.simulatedPedaling = pedaling
        }
    }
    val badges: @Composable () -> Unit = {
        DeviceBadge("Trainer", Palette.link(trainer), state.trainerFresh || trainer != LinkState.CONNECTED)
        DeviceBadge("Gurt", Palette.link(heart), state.heartFresh || heart != LinkState.CONNECTED)
        DeviceBadge("EKG", if (ecgActive) Palette.Ok else Palette.TextDim, true)
    }
    if (narrow) {
        // schmal: Zeit und Gerätestatus haben Vorrang, der Workout-Name füllt den Rest
        Column {
            Row(Modifier.fillMaxWidth().height(36.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onMenu) { Icon(Icons.Rounded.Menu, contentDescription = "Übersicht") }
                // Zeit, Schritt und Name teilen sich die Restbreite und kürzen mit „…“; Geräte, Akku und Uhrzeit
                // bleiben immer ganz sichtbar (im Splitscreen schob die starre Schrittanzeige sie sonst über den Rand)
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (player != null) {
                        Text(formatDuration(player.totalElapsedS), style = numberStyle(20.sp), maxLines = 1, softWrap = false)
                        Text(
                            "  ${player.stepIndex + 1}/${player.stepCount}" + (player.totalRemainingS?.let { " · noch ${formatDuration(it)}" } ?: ""),
                            color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        workout.name, Modifier.weight(1f).padding(start = 10.dp), color = Palette.TextDim,
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                badges()
                SystemStatus(Modifier.padding(start = 10.dp, end = 4.dp))
            }
            if (devices.isSimulated || commandRejected) {
                Row(Modifier.fillMaxWidth().height(36.dp).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                    if (commandRejected) {
                        Text("Trainer bestätigt Soll nicht", color = Palette.Warn, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                        Spacer(Modifier.width(12.dp))
                    }
                    if (devices.isSimulated) simButtons()
                }
            }
        }
        return
    }
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onMenu) { Icon(Icons.Rounded.Menu, contentDescription = "Übersicht") }
        // Linker Block nimmt den ganzen freien Platz, damit Geräte, Akku und Uhrzeit bündig am rechten Rand stehen
        // (vorher weight(3f, fill = false) + Spacer weight(1f): der ungenutzte Anteil blieb leer, Status rutschte zur Mitte)
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(workout.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(16.dp))
            if (player != null) {
                Text("Schritt ${player.stepIndex + 1}/${player.stepCount}", color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false)
                Spacer(Modifier.width(16.dp))
                Text(formatDuration(player.totalElapsedS), style = numberStyle(20.sp), maxLines = 1, softWrap = false)
                player.totalRemainingS?.let { Text("  noch ${formatDuration(it)}", color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, softWrap = false) }
            }
        }
        Spacer(Modifier.width(12.dp))
        if (devices.isSimulated) {
            simButtons()
            Spacer(Modifier.width(8.dp))
        }
        if (commandRejected) {
            Text("Trainer bestätigt Soll nicht", color = Palette.Warn, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            Spacer(Modifier.width(12.dp))
        }
        badges()
        // Das Cockpit läuft im Vollbild ohne Statusleiste: Uhrzeit und Akkustand dezent ganz rechts
        SystemStatus(Modifier.padding(start = 14.dp, end = 6.dp))
    }
}

/** Bemerkung, die über dem Diagramm eingeblendet wird. */
private data class CockpitNote(val title: String, val text: String, val detail: String? = null)

/** Sekunden, die eine Bemerkung zu Beginn eines Abschnitts von selbst sichtbar bleibt */
private const val NOTE_SECONDS = 15

/** so viele Sekunden vor dem Wechsel wird die Bemerkung des nächsten Abschnitts angekündigt */
private const val NOTE_PREVIEW_SECONDS = 10

private val SCROLL_BELOW_NARROW = 600.dp
private val SCROLL_BELOW_WIDE = 470.dp
private val CHART_HEIGHT_SCROLLING = 130.dp

private fun stepHasNote(step: WorkoutStep?): Boolean = step != null && (!step.text.isNullOrBlank() || !step.section.isNullOrBlank())

/**
 * Wählt die Bemerkung, die gerade gezeigt wird: vor dem Start das Ziel des Workouts, zu Beginn eines
 * Abschnitts dessen Bemerkung aus Intervals.icu samt Blocküberschrift, kurz vor dem Wechsel die des
 * nächsten Abschnitts. Festgehalten ([pinned]) bleibt die Bemerkung des laufenden Abschnitts stehen.
 */
private fun cockpitNote(workout: Workout, state: RideState, settings: AppSettings, pinned: Boolean, dismissedAtStep: Int): CockpitNote? {
    val player = state.player ?: return null
    val step = player.step
    val goal = workout.description.trim().takeIf { it.isNotEmpty() }
    if (state.status == PlayerStatus.FINISHED) return null
    if (state.status == PlayerStatus.READY) {
        if (dismissedAtStep == player.stepIndex && !pinned) return null
        return goal?.let { CockpitNote("Ziel des Workouts", it) }
    }
    val remaining = player.remainingInStepS
    val next = player.nextStep
    if (state.status == PlayerStatus.RUNNING && remaining != null && remaining <= NOTE_PREVIEW_SECONDS && next != null) {
        val title = listOfNotNull("Gleich", next.section?.takeIf { it != step?.section }).joinToString(" · ")
        return CockpitNote(title, next.text?.takeIf { it.isNotBlank() } ?: next.name, "${stepTarget(next, settings)} · ${formatDuration(next.durationS)}")
    }
    if (step == null) return null
    val starting = player.elapsedInStepS < NOTE_SECONDS && dismissedAtStep != player.stepIndex
    if (!pinned && !starting) return null
    if (!stepHasNote(step)) return if (pinned) goal?.let { CockpitNote("Ziel des Workouts", it) } else null
    return CockpitNote(
        title = step.section?.takeIf { it.isNotBlank() } ?: "Bemerkung",
        text = step.text?.takeIf { it.isNotBlank() } ?: step.name,
        detail = if (pinned) goal else null,
    )
}

@Composable
private fun NoteBanner(note: CockpitNote, tight: Boolean, modifier: Modifier, onDismiss: () -> Unit) {
    Column(
        modifier
            .padding(8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(Palette.SurfaceHigh.copy(alpha = 0.94f))
            .border(1.dp, Palette.Accent.copy(alpha = 0.6f), RoundedCornerShape(12.dp))
            .clickable(onClick = onDismiss)
            .padding(horizontal = 14.dp, vertical = if (tight) 6.dp else 10.dp),
    ) {
        Text(note.title.uppercase(), style = MaterialTheme.typography.labelMedium, color = Palette.Accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            note.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
            maxLines = if (tight) 2 else 3, overflow = TextOverflow.Ellipsis,
        )
        if (note.detail != null) {
            Text(note.detail, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim, maxLines = if (tight) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SimButton(text: String, onClick: () -> Unit) {
    Text(
        text,
        Modifier
            .padding(horizontal = 3.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(Palette.SurfaceHigh)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        style = MaterialTheme.typography.labelMedium,
        color = Palette.Text,
    )
}

/** @param fresh `false`: verbunden, aber es kommen gerade keine Werte */
@Composable
private fun DeviceBadge(label: String, color: Color, fresh: Boolean) {
    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        StatusDot(if (fresh) color else Palette.Warn)
        Spacer(Modifier.width(5.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.TextDim)
    }
}

private fun stepTarget(step: WorkoutStep, settings: AppSettings): String {
    val parts = ArrayList<String>()
    val from = step.targetW(0.0, settings.ftpW)
    val to = step.targetW(step.durationS.toDouble(), settings.ftpW)
    when {
        from == null -> parts += "freie Fahrt"
        step.isRamp && to != null -> parts += "${formatNumber(from)} → ${formatNumber(to)} W"
        else -> parts += "${formatNumber(from)} W"
    }
    if (step.cadenceLow != null || step.cadenceHigh != null) {
        parts += listOfNotNull(step.cadenceLow, step.cadenceHigh).distinct().joinToString("–") + " rpm"
    }
    if (step.hrHighBpm != null) parts += "HF bis ${step.hrHighBpm}"
    return parts.joinToString(" · ")
}

@Composable
private fun IntervalHud(state: RideState, settings: AppSettings, narrow: Boolean, tight: Boolean, hasNote: Boolean, onToggleNote: () -> Unit) {
    val player = state.player
    val step = player?.step
    val next = player?.nextStep
    val title = when (state.status) {
        PlayerStatus.READY -> "Bereit – ${step?.name ?: ""}"
        PlayerStatus.PAUSED -> "Pausiert – ${step?.name ?: ""}"
        PlayerStatus.FINISHED -> "Beendet"
        PlayerStatus.RUNNING -> step?.name ?: ""
    }
    val timeColor = if ((player?.remainingInStepS ?: 99) <= 5 && state.status == PlayerStatus.RUNNING) Palette.Warn else Palette.Text
    val time = formatDuration(player?.remainingInStepS ?: player?.elapsedInStepS)
    // Ein Druck auf die Intervallanzeige hält die Bemerkung des Abschnitts fest bzw. blendet sie wieder aus
    val panel = Modifier.fillMaxWidth().height(if (!narrow) 80.dp else if (tight) 94.dp else 102.dp).clickable(enabled = hasNote, onClick = onToggleNote)
    Panel(panel, padding = if (narrow) 8.dp else 10.dp) {
        if (narrow) {
            // schmal: Name und Ziel links, Restzeit rechts, der nächste Abschnitt in einer eigenen Zeile
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (step != null) Text(stepTarget(step, settings), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(time, Modifier.padding(start = 10.dp), style = numberStyle(if (tight) 34.sp else 40.sp, FontWeight.Bold, timeColor), maxLines = 1, softWrap = false)
            }
            Text(
                when {
                    next != null -> "Danach: ${next.name} · ${stepTarget(next, settings)} · ${formatDuration(next.durationS)}"
                    step != null -> "letzter Schritt"
                    else -> ""
                },
                color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        } else {
            Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1.3f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (step != null) Text(stepTarget(step, settings), color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(time, Modifier.weight(1f), textAlign = TextAlign.Center, style = numberStyle(40.sp, FontWeight.Bold, timeColor), maxLines = 1, softWrap = false)
                Column(Modifier.weight(1.3f), horizontalAlignment = Alignment.End) {
                    if (next != null) {
                        Text("Danach: ${next.name}", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${stepTarget(next, settings)} · ${formatDuration(next.durationS)}", color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else if (step != null) {
                        Text("letzter Schritt", color = Palette.TextDim, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        val duration = player?.stepDurationS
        LinearProgressIndicator(
            progress = { if (player != null && duration != null && duration > 0) (player.elapsedInStepS.toFloat() / duration).coerceIn(0f, 1f) else 0f },
            modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)),
            color = Palette.Accent,
            trackColor = Palette.Outline,
            drawStopIndicator = {},
        )
    }
}

@Composable
private fun RowScope.Tile(
    label: String,
    value: String,
    unit: String,
    valueColor: Color,
    lines: List<Pair<String, Color>>,
    valueSize: TextUnit,
    borderColor: Color = Palette.Outline,
) {
    Row(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            // leicht in der Farbe des Messwerts hinterlegt; eine Warnfarbe am Rand hat Vorrang
            .valueSurface(valueColor, strength = 0.13f, shape = RoundedCornerShape(14.dp), border = borderColor.takeIf { it != Palette.Outline })
            .padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        // Messwert und Beschriftung behalten ihre Breite; die Zusatzzeilen teilen sich den Rest und werden
        // notfalls gekürzt, statt den Messwert zu verdrängen.
        Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween) {
            // Das kleine α bleibt klein: als Großbuchstabe sähe es wie ein lateinisches A aus
            Text(label.uppercase().replace('Α', 'α'), style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, maxLines = 1, softWrap = false)
            Row(verticalAlignment = Alignment.Bottom) {
                Text(value, style = numberStyle(valueSize, FontWeight.Bold, valueColor), maxLines = 1, softWrap = false)
                if (unit.isNotEmpty()) {
                    Text(
                        " $unit", style = MaterialTheme.typography.titleMedium, color = Palette.TextDim, maxLines = 1, softWrap = false,
                        modifier = Modifier.padding(bottom = (valueSize.value / 6).dp),
                    )
                }
            }
        }
        Column(
            Modifier.weight(1f).fillMaxHeight().padding(start = 8.dp, top = 2.dp),
            horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            for ((text, color) in lines) {
                Text(text, style = numberStyle(15.sp, FontWeight.Medium, color), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun RowScope.PowerTile(state: RideState, valueSize: TextUnit) {
    val lines = ArrayList<Pair<String, Color>>()
    state.targetW?.let { lines += "Soll $it W" to Palette.Target }
    val reduction = state.hrReductionW + state.dfaReductionW
    if (reduction > 0) lines += "Drossel −$reduction W" to Palette.HeartRate
    if (reduction < 0) lines += "Anhebung +${-reduction} W" to Palette.HeartRate
    val bias = state.player
    if (bias != null && (bias.biasPercent != 0.0 || bias.biasWatts != 0.0)) {
        val parts = listOfNotNull(
            bias.biasPercent.takeIf { it != 0.0 }?.let { "%+.0f %%".format(it) },
            bias.biasWatts.takeIf { it != 0.0 }?.let { "%+.0f W".format(it) },
        )
        lines += "Bias ${parts.joinToString(" ")}" to Palette.TextDim
    }
    state.power3sW?.let { lines += "3 s ${formatNumber(it)} W" to Palette.TextDim }
    if (state.softStartActive) lines += "Sanftanlauf" to Palette.Accent
    Tile("Leistung", formatInt(state.powerW), "W", Palette.zone(state.powerZone), lines, valueSize)
}

/** Überschrift der HF-Grenzen-Taste: zeigt, woher die Grenze stammt. */
private fun hrLimitTitle(state: RideState, short: Boolean = false): String = when (state.hrLimitSource) {
    HrLimitSource.ZONE -> if (short) "HF Z${state.hrLimitZone ?: "?"}" else "HF Zone ${state.hrLimitZone ?: "?"}"
    HrLimitSource.WORKOUT -> "HF Plan"
    HrLimitSource.MANUAL -> "HF fest"
    HrLimitSource.NO_LIMIT -> "HF Auto"
    HrLimitSource.RECOVERY -> if (short) "HF Z1" else "HF Zone 1"
}

private fun hrLimitValue(state: RideState, settings: AppSettings): String = when (state.hrLimitSource) {
    HrLimitSource.ZONE, HrLimitSource.WORKOUT -> {
        val offset = settings.hrLimitOffsetBpm
        if (offset == 0) "${state.hrLimitBpm} bpm" else "${state.hrLimitBpm} (${if (offset > 0) "+" else "−"}${kotlin.math.abs(offset)})"
    }
    HrLimitSource.MANUAL -> "${state.hrLimitBpm} bpm"
    HrLimitSource.NO_LIMIT -> "keine"
    HrLimitSource.RECOVERY -> "ruht"
}

private fun limiterText(state: LimiterState): String = when (state) {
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

@Composable
private fun RowScope.HeartTile(state: RideState, valueSize: TextUnit) {
    val lines = ArrayList<Pair<String, Color>>()
    if (state.hrPlusEnabled) {
        // kurze Texte: Die Kachel ist im Hochformat und im Splitscreen nur gut 250 dp breit
        lines += when (state.hrLimitSource) {
            HrLimitSource.ZONE -> "HR+ ${state.hrLimitBpm} · Z${state.hrLimitZone ?: "?"}"
            HrLimitSource.WORKOUT -> "HR+ ${state.hrLimitBpm} · Plan"
            HrLimitSource.MANUAL -> "HR+ ${state.hrLimitBpm} fest"
            HrLimitSource.NO_LIMIT -> "HR+ frei"
            HrLimitSource.RECOVERY -> "HR+ ruht"
        } to Palette.HeartRate
        val status = when {
            state.hrPlusActive -> limiterText(state.hrPlusState)
            state.hrLimitSource == HrLimitSource.NO_LIMIT -> "keine Grenze"
            state.hrLimitSource == HrLimitSource.RECOVERY -> "Zone 1: ERG"
            else -> "Schritt: aus"
        }
        lines += status to (if (state.hrReductionW != 0) Palette.HeartRate else Palette.TextDim)
    } else {
        lines += "HR+ aus" to Palette.TextDim
    }
    state.smoothedHr?.let { lines += "Ø 8 s ${formatNumber(it)}" to Palette.TextDim }
    if (state.filteredRecently) lines += "gefiltert" to Palette.Warn
    Tile(
        "Herzfrequenz", formatInt(state.heartRate), "bpm", Palette.zone(state.hrZone), lines, valueSize,
        borderColor = if (state.hrReductionW != 0) Palette.HeartRate else Palette.Outline,
    )
}

@Composable
private fun RowScope.CadenceTile(state: RideState, valueSize: TextUnit) {
    val lines = ArrayList<Pair<String, Color>>()
    val step = state.player?.step
    if (step?.cadenceLow != null || step?.cadenceHigh != null) {
        lines += ("Ziel " + listOfNotNull(step.cadenceLow, step.cadenceHigh).distinct().joinToString("–")) to Palette.Cadence
    }
    // Atmung hat einen festen Platz vor der Geschwindigkeit: bei Kadenzziel wird notfalls km/h gekürzt, nicht die
    // Atmung. Die Engine hält den letzten gültigen Wert 15 s; danach „–“ statt einer verschwindenden Zeile.
    lines += "Atmung ${state.respirationRate?.let { "${formatNumber(it)}/min" } ?: "–"}" to Palette.TextDim
    lines += "${formatNumber(state.speedKmh, 1)} km/h" to Palette.TextDim
    Tile("Kadenz", formatInt(state.cadenceRpm), "rpm", Palette.Cadence, lines, valueSize)
}

@Composable
private fun RowScope.DfaTile(state: RideState, valueSize: TextUnit) {
    val lines = ArrayList<Pair<String, Color>>()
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
    when (quality) {
        null -> if (trend.isNotEmpty()) lines += trend to Palette.TextDim
        Alpha1Quality.GOOD -> if (trend.isNotEmpty()) lines += trend to Palette.TextDim
        Alpha1Quality.LIMITED -> lines += (reason?.shortText() ?: quality.label) to Palette.TextDim
        Alpha1Quality.INVALID -> lines += (reason?.shortText() ?: quality.label) to Palette.Warn
    }
    if (state.dfaGuardEnabled) lines += "Wächter ${limiterText(state.dfaGuardState)}" to (if (state.dfaReductionW > 0) Palette.HeartRate else Palette.TextDim)
    val valueColor = when (quality) {
        Alpha1Quality.GOOD -> Palette.dfa(state.alpha1)
        Alpha1Quality.LIMITED -> Palette.dfa(state.alpha1).copy(alpha = 0.5f)
        else -> Palette.TextDim
    }
    Tile("DFA α1", if (quality == Alpha1Quality.INVALID) "–" else formatNumber(state.alpha1, 2), "", valueColor, lines, valueSize)
}

/**
 * Nebenwerte als Raster gleich breiter Kacheln, damit jeder Wert vollständig sichtbar ist: quer 2 × 6,
 * hoch 3 × 4, auf halber Breite (Splitscreen) 2 × 6 mit der Bezeichnung über dem Wert.
 */
@Composable
private fun SecondaryStrip(state: RideState, narrow: Boolean, tight: Boolean) {
    val all = listOf(
        "Distanz" to "${formatNumber(state.distanceKm, 2)} km",
        "Ø Leistung" to "${formatNumber(state.avgPowerW)} W",
        "NP" to "${formatNumber(state.normalizedPowerW)} W",
        "IF" to formatNumber(state.intensityFactor, 2),
        "TSS" to formatNumber(state.tss),
        "Arbeit" to "${formatNumber(state.workKj)} kJ",
        "Pw:Hr" to (state.decouplingPct?.let { "${formatNumber(it, 1)} %" } ?: "–"),
        "Runde ${state.lapIndex + 1}" to formatDuration(state.lapElapsedS),
        "10 s" to "${formatNumber(state.power10sW)} W",
        "Fahrzeit" to formatDuration(state.player?.totalElapsedS),
        "HR+ aktiv" to formatDuration(state.throttledSeconds),
        "EKG" to "${state.snapshotCount}",
    )
    // Eng (Splitscreen): Bezeichnung über dem Wert, damit alle zwölf Werte in zwei Zeilen passen.
    val columns = if (narrow && !tight) 4 else 6
    val gap = if (tight) 4.dp else 6.dp
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        for (row in all.chunked(columns)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                for ((label, value) in row) {
                    if (tight) StackedStatChip(label, value, Modifier.weight(1f)) else StatChip(label, value, Modifier.weight(1f), compact = false)
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun StackedStatChip(label: String, value: String, modifier: Modifier) {
    Column(
        modifier
            .height(40.dp)
            .valueSurface(Palette.Accent, strength = 0.06f, shape = RoundedCornerShape(10.dp))
            .padding(horizontal = 6.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(value, style = numberStyle(14.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun StatChip(label: String, value: String, modifier: Modifier, compact: Boolean) {
    Row(
        modifier
            .height(if (compact) 30.dp else 34.dp)
            .valueSurface(Palette.Accent, strength = 0.06f, shape = RoundedCornerShape(10.dp))
            .padding(horizontal = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, Modifier.weight(1f, fill = false).padding(end = 6.dp), style = MaterialTheme.typography.labelMedium,
            color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.weight(0.001f))
        Text(value, style = numberStyle(if (compact) 14.sp else 16.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ControlBar(state: RideState, settings: AppSettings, controller: RideController, narrow: Boolean, tight: Boolean, onStop: () -> Unit) {
    val running = state.status == PlayerStatus.RUNNING
    val started = state.status != PlayerStatus.READY
    val startStop: @Composable RowScope.() -> Unit = {
        when (state.status) {
            PlayerStatus.READY -> BigButton(1.5f, "Start", Icons.Rounded.PlayArrow, Palette.Ok, Color(0xFF04210F)) { controller.start() }
            PlayerStatus.RUNNING -> BigButton(1.5f, "Pause", Icons.Rounded.Pause, Palette.Power, Color(0xFF2A1F00)) { controller.pause() }
            else -> BigButton(1.5f, "Weiter", Icons.Rounded.PlayArrow, Palette.Ok, Color(0xFF04210F)) { controller.resume() }
        }
        BigButton(1.0f, if (started) "Stopp" else "Zurück", Icons.Rounded.Stop, Palette.SurfaceHigh, Palette.Error, stacked = true, onClick = onStop)
        BigButton(0.7f, null, Icons.Rounded.SkipPrevious, Palette.SurfaceHigh, Palette.Text, enabled = started) { controller.skipBack() }
        BigButton(0.7f, null, Icons.Rounded.SkipNext, Palette.SurfaceHigh, Palette.Text, enabled = started) { controller.skipForward() }
    }
    val duration: @Composable RowScope.(Float) -> Unit = { weight ->
        Stepper(weight, "Dauer", "± 1 min", onMinus = { controller.adjustStep(-60) }, onPlus = { controller.adjustStep(60) })
    }
    val biasPercent: @Composable RowScope.(Float) -> Unit = { weight ->
        Stepper(weight, "Bias", "± 1 %", onMinus = { controller.adjustBiasPercent(-1.0) }, onPlus = { controller.adjustBiasPercent(1.0) }, onCenter = { controller.resetBias() })
    }
    val biasWatts: @Composable RowScope.(Float) -> Unit = { weight ->
        Stepper(weight, "Bias", "± 5 W", onMinus = { controller.adjustBiasWatts(-5.0) }, onPlus = { controller.adjustBiasWatts(5.0) }, onCenter = { controller.resetBias() })
    }
    // HR+ mit einem Druck ein und aus: an = Herzfrequenz an der Grenze halten, aus = reine ERG-Leistung
    val hrPlus: @Composable RowScope.() -> Unit = {
        BigButton(
            1.1f, if (state.hrPlusEnabled) "HR+ an" else "HR+ aus", Icons.Rounded.Favorite,
            if (state.hrPlusEnabled) Palette.HeartRate else Palette.SurfaceHigh,
            if (state.hrPlusEnabled) Color(0xFF2B0508) else Palette.Text, stacked = true,
        ) { controller.toggleHrPlus() }
    }
    // Mitte: zwischen Zonen-Automatik und fester Grenze wechseln; ± verstellt Korrektur bzw. feste Grenze
    val hrLimit: @Composable RowScope.(Float) -> Unit = { weight ->
        Stepper(
            weight, hrLimitTitle(state, short = !narrow || tight), hrLimitValue(state, settings),
            onMinus = { controller.adjustHrLimit(-1) }, onPlus = { controller.adjustHrLimit(1) },
            onCenter = { controller.toggleHrLimitMode() },
            accent = if (state.hrPlusEnabled) Palette.HeartRate else Palette.TextDim,
        )
    }
    val lapAndEcg: @Composable RowScope.() -> Unit = {
        BigButton(0.9f, "Runde", Icons.Rounded.Flag, Palette.SurfaceHigh, Palette.Text, enabled = running, stacked = true) { controller.lap() }
        BigButton(0.9f, "EKG", Icons.Rounded.MonitorHeart, Palette.SurfaceHigh, Palette.Text, enabled = state.ecgFresh, stacked = true) { controller.markEcg() }
        MarkerButton(0.9f, state, controller)
    }

    if (narrow) {
        // schmal: drei Reihen, damit jede Taste eine Fingerbreite behält
        val rowHeight = if (tight) 52.dp else 62.dp
        val gap = if (tight) 6.dp else 8.dp
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                startStop()
                hrPlus()
                lapAndEcg()
            }
            if (tight) {
                // halbe Breite im Querformat: die Höhe ist knapp, deshalb alle vier Stufentasten in einer Reihe –
                // so bleibt dem Diagramm und den Hinweisen genug Platz
                Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    duration(1f)
                    hrLimit(1.15f)
                    biasPercent(1f)
                    biasWatts(1f)
                }
            } else {
                Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    duration(1f)
                    hrLimit(1f)
                }
                Row(Modifier.fillMaxWidth().height(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    biasPercent(1f)
                    biasWatts(1f)
                }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().height(66.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            startStop()
            // Die HF-Grenze trägt den längsten Text und bekommt deshalb etwas mehr Platz
            duration(1.45f)
            biasPercent(1.45f)
            biasWatts(1.45f)
            hrPlus()
            hrLimit(1.8f)
            lapAndEcg()
        }
    }
}

@Composable
private fun RowScope.BigButton(
    weight: Float,
    label: String?,
    icon: ImageVector,
    background: Color,
    content: Color,
    enabled: Boolean = true,
    stacked: Boolean = false,
    onClick: () -> Unit,
) {
    val tint = if (enabled) content else Palette.Outline
    val shape = Modifier
        .weight(weight)
        .fillMaxHeight()
        .clip(RoundedCornerShape(14.dp))
        .background(if (enabled) background else Palette.Surface)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(horizontal = 6.dp)
    if (stacked && label != null) {
        // Schmale Taste: Symbol über der Beschriftung, damit das Wort nicht abgeschnitten wird
        Column(shape, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, contentDescription = null, tint = tint)
            Text(label, color = tint, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        }
    } else {
        Row(shape, horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = label, tint = tint)
            if (label != null) {
                Spacer(Modifier.width(4.dp))
                Text(label, color = tint, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** Die Marken in der Reihenfolge von Menü und Tasten 1–4; das Metronom zeigt, was ein Druck auslöst. */
private fun markerChoices(state: RideState): List<MarkerKind> = listOf(
    MarkerKind.SIGH, MarkerKind.BREATH_HOLD, MarkerKind.DRINK,
    if (state.metronomeOn) MarkerKind.METRONOME_OFF else MarkerKind.METRONOME_ON,
)

/** Taste „Marke“: öffnet die Auswahl Seufzer, Atem anhalten, Trinken, Metronom an/aus (auch Tasten 1–4). */
@Composable
private fun RowScope.MarkerButton(weight: Float, state: RideState, controller: RideController) {
    val enabled = state.status == PlayerStatus.RUNNING || state.status == PlayerStatus.PAUSED
    var open by remember { mutableStateOf(false) }
    val tint = if (enabled) Palette.Text else Palette.Outline
    Box(Modifier.weight(weight).fillMaxHeight()) {
        Column(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(14.dp))
                .background(if (enabled) Palette.SurfaceHigh else Palette.Surface)
                .clickable(enabled = enabled) { open = true }
                .padding(horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Rounded.Bookmark, contentDescription = null, tint = tint)
            Text("Marke", color = tint, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for (kind in markerChoices(state)) {
                DropdownMenuItem(
                    text = { Text("${kind.key}   ${kind.label}", style = MaterialTheme.typography.titleMedium) },
                    onClick = {
                        open = false
                        controller.mark(kind)
                    },
                )
            }
        }
    }
}

/** Zweigeteilte Taste: links −, rechts +, die Mitte zeigt den Wert und kann eine eigene Funktion tragen. */
@Composable
private fun RowScope.Stepper(
    weight: Float,
    title: String,
    value: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onCenter: (() -> Unit)? = null,
    accent: Color = Palette.Text,
) {
    Row(
        Modifier.weight(weight).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(Palette.SurfaceHigh),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onMinus), contentAlignment = Alignment.Center) {
            Text("−", style = numberStyle(28.sp, FontWeight.Bold))
        }
        Column(
            Modifier.weight(2.1f).fillMaxHeight().then(if (onCenter != null) Modifier.clickable(onClick = onCenter) else Modifier),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium, color = accent, maxLines = 1, softWrap = false)
            Text(value, style = numberStyle(15.sp, FontWeight.SemiBold), maxLines = 1, softWrap = false)
        }
        Box(Modifier.weight(1f).fillMaxHeight().clickable(onClick = onPlus), contentAlignment = Alignment.Center) {
            Text("+", style = numberStyle(28.sp, FontWeight.Bold))
        }
    }
}
