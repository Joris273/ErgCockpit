package de.ergcockpit.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.shape.RoundedCornerShape
import de.ergcockpit.data.SettingsStore
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.ergcockpit.postride.DriveStatus
import de.ergcockpit.postride.PostRideCoordinator
import org.koin.compose.koinInject

private fun openInBrowser(context: Context, address: String) {
    val url = Uri.parse(address)
    try {
        CustomTabsIntent.Builder().build().launchUrl(context, url)
    } catch (e: ActivityNotFoundException) {
        context.startActivity(Intent(Intent.ACTION_VIEW, url))
    }
}

private fun driveText(status: DriveStatus): String = when (status) {
    DriveStatus.NO_CLIENT -> "Google Drive: kein OAuth-Client hinterlegt"
    DriveStatus.DISCONNECTED -> "Google Drive: nicht verbunden"
    DriveStatus.WAITING -> "Google Drive: Anmeldung läuft im Browser …"
    DriveStatus.CONNECTED -> "Google Drive: verbunden"
    DriveStatus.EXPIRED -> "Google Drive: Anmeldung abgelaufen – neu verbinden"
}

/**
 * Der Knopf „Nach dem Training“ mit Fortschritt und Ergebnis. Im breiten Fenster eine Zeile (Knopf, Text,
 * Aktionen); im schmalen ([narrow]) stehen die Knöpfe in einer Zeile und der Text kurz darunter, damit die
 * Workout-Liste auch bei halber Breite ihre Höhe behält. Ein Druck auf das Ergebnis klappt die Einzelheiten auf.
 */
@Composable
fun PostRidePanel(notify: (String) -> Unit, narrow: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val coordinator: PostRideCoordinator = koinInject()
    val state by coordinator.state.collectAsStateWithLifecycle()
    val drive by coordinator.drive.collectAsStateWithLifecycle()
    var expanded by remember { mutableStateOf(false) }

    val mainButton: @Composable () -> Unit = {
        if (state.running) {
            OutlinedButton(onClick = { coordinator.cancel() }) { Text("Abbrechen") }
        } else {
            Button(onClick = { coordinator.run() }) { Text("Nach dem Training") }
        }
    }
    val status: @Composable (Modifier) -> Unit = { place ->
        Column(place.clickable(enabled = !state.running && state.details.isNotEmpty()) { expanded = !expanded }) {
            when {
                state.running -> {
                    Text(state.status, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(
                        progress = { state.progress },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        color = Palette.Accent, trackColor = Palette.SurfaceHigh,
                    )
                }
                state.summary.isNotEmpty() -> {
                    Text(
                        state.summary, color = if (state.error) Palette.Warn else Palette.Text,
                        maxLines = if (expanded) Int.MAX_VALUE else 2, overflow = TextOverflow.Ellipsis,
                    )
                    Hint(
                        formatDateTime(state.finishedMs) + " · " + driveText(drive) +
                            if (state.details.isNotEmpty() && !expanded) " · antippen für Einzelheiten" else "",
                    )
                }
                narrow -> Hint("Berichte für die Trainingsanalyse erzeugen. " + driveText(drive) + ".")
                else -> {
                    Text("Auswertung für die Trainingsanalyse", fontWeight = FontWeight.SemiBold)
                    Hint("Holt die letzten 7 Tage, Verlauf und Trainingsplan von Intervals.icu und legt die Berichte in Google Drive ab. " + driveText(drive) + ".")
                }
            }
        }
    }
    val actions: @Composable () -> Unit = {
        if (!state.running) {
            when (drive) {
                DriveStatus.DISCONNECTED, DriveStatus.EXPIRED ->
                    TextButton(onClick = { coordinator.connectDrive({ openInBrowser(context, it) }, notify) }) { Text("Drive verbinden") }
                DriveStatus.WAITING -> TextButton(onClick = { coordinator.cancelConnect() }) { Text("Anmeldung abbrechen") }
                else -> Unit
            }
            state.quickMarkdown?.takeIf { it.length <= SHARE_LIMIT }?.let { text ->
                TextButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Quick-Export (letzte 7 Tage)")
                        .putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, "Quick-Export teilen")) }
                }) { Text("Teilen") }
            }
        }
    }

    Panel(modifier.fillMaxWidth(), padding = if (narrow) 10.dp else 14.dp) {
        if (narrow) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                mainButton()
                Spacer(Modifier.weight(1f))
                actions()
            }
            status(Modifier.fillMaxWidth().padding(top = 4.dp))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                mainButton()
                status(Modifier.weight(1f))
                actions()
            }
        }
        if (expanded && !state.running) {
            Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                for (line in state.details) Hint(line)
            }
        }
    }
}

/** Einstellungen der Google-Drive-Anbindung: verbinden, Zielordner wählen und prüfen, eigenen OAuth-Client hinterlegen. */
@Composable
fun DriveSettingsPanel(notify: (String) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val coordinator: PostRideCoordinator = koinInject()
    val store: SettingsStore = koinInject()
    val scope = rememberCoroutineScope()
    val drive by coordinator.drive.collectAsStateWithLifecycle()
    val folder by coordinator.folder.collectAsStateWithLifecycle()
    val s by store.settings.collectAsStateWithLifecycle()
    var ownClient by remember(drive) { mutableStateOf(coordinator.hasOwnClient) }
    val narrow = LocalWindowLayout.current.narrow

    Panel(modifier.fillMaxWidth()) {
        SectionTitle("Google Drive (Nach dem Training)")
        Hint(
            "Die Berichte überschreiben im Zielordner die gleichnamigen Dateien – derselbe Ordner wie in der App „Intervalls AI“, " +
                "damit NotebookLM immer den neuesten Stand sieht, egal mit welcher App exportiert wurde.",
            Modifier.padding(bottom = 6.dp),
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Hint(driveText(drive), Modifier.weight(1f), color = if (drive == DriveStatus.CONNECTED) Palette.Ok else Palette.TextDim)
            when (drive) {
                DriveStatus.CONNECTED -> TextButton(onClick = { coordinator.disconnectDrive() }) { Text("Trennen") }
                DriveStatus.WAITING -> TextButton(onClick = { coordinator.cancelConnect() }) { Text("Abbrechen") }
                DriveStatus.NO_CLIENT -> Unit
                else -> Button(onClick = { coordinator.connectDrive({ openInBrowser(context, it) }, notify) }) { Text("Verbinden") }
            }
        }

        // Zielordner wie in der Python-App: Name, optional eine feste Ordner-ID (hat Vorrang)
        UmbruchReihe(narrow, Modifier.padding(top = 6.dp), zeilenAbstand = 6.dp) {
            CommitField(
                "Ordnername", s.driveFolderName,
                { v -> scope.launch { store.update { it.copy(driveFolderName = v.trim().ifEmpty { "NotebookLM_Intervals" }) } } },
                if (narrow) Modifier.fillMaxWidth() else Modifier.fillMaxWidth(0.5f).padding(end = 6.dp),
                valid = { it.isNotBlank() },
            )
            CommitField(
                "Ordner-ID (optional)", s.driveFolderId,
                { v -> scope.launch { store.update { it.copy(driveFolderId = v.trim()) } } },
                Modifier.fillMaxWidth(),
            )
        }
        Hint(
            "Die Ordner-ID steht in der Drive-Adresse hinter …/folders/ oder in der App „Intervalls AI“ unter Einstellungen. " +
                "Ist sie leer, wird nach dem Namen gesucht. Ein fehlender Ordner wird nie still neu angelegt.",
            Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = drive == DriveStatus.CONNECTED && !folder.checking, onClick = { coordinator.checkFolder() }) {
                Text(if (folder.checking) "Prüfe …" else "Ordner prüfen")
            }
            if (folder.missing && drive == DriveStatus.CONNECTED) {
                TextButton(onClick = { coordinator.createFolder() }) { Text("Ordner „${s.driveFolderName}“ neu anlegen") }
            }
        }
        if (folder.lines.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth().padding(top = 6.dp)
                    .valueSurface(if (folder.ok) Palette.Ok else Palette.Warn, strength = 0.08f, shape = RoundedCornerShape(10.dp))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                for ((i, line) in folder.lines.withIndex()) {
                    Hint(line, color = if (i == 0) (if (folder.ok) Palette.Ok else Palette.Warn) else Palette.TextDim)
                }
            }
        }
        CommitField(
            if (ownClient) "Eigenen OAuth-Client ersetzen (client_secret.json)" else "Eigener OAuth-Client (Inhalt der client_secret.json)", "",
            { text ->
                val problem = coordinator.setClientJson(text)
                notify(problem ?: "OAuth-Client übernommen – Google Drive bitte neu verbinden")
                ownClient = coordinator.hasOwnClient
            },
            Modifier.fillMaxWidth().padding(top = 6.dp), secret = true,
        )
        if (ownClient) {
            TextButton(onClick = {
                coordinator.setClientJson("")
                ownClient = false
                notify("Eigener OAuth-Client entfernt")
            }) { Text("Eigenen OAuth-Client entfernen") }
        }
        Hint("Nur nötig, wenn die App ohne hinterlegten Client gebaut wurde oder ein anderes Google-Projekt genutzt werden soll (Typ „Desktop-App“).")
    }
}

/** längere Texte passen nicht zuverlässig in eine Teilen-Absicht */
private const val SHARE_LIMIT = 200_000
