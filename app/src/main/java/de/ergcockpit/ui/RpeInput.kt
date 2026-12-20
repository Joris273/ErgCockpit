package de.ergcockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Bedeutung der RPE-Stufen 1–10 (Skala wie in Intervals.icu, angelehnt an Fosters Session-RPE). */
internal val RPE_LABELS = listOf(
    "sehr leicht", "leicht", "moderat", "etwas schwer", "schwer",
    "schwer +", "sehr schwer", "sehr schwer +", "extrem schwer", "maximal",
)

/** Text einer Stufe, z. B. „7 · sehr schwer“. */
internal fun rpeText(rpe: Int): String = "$rpe · ${RPE_LABELS[(rpe - 1).coerceIn(0, 9)]}"

private fun rpeColor(rpe: Int): Color {
    val f = (rpe - 1) / 9f
    return if (f < 0.5f) lerp(Palette.Ok, Palette.Warn, f * 2f) else lerp(Palette.Warn, Palette.Error, (f - 0.5f) * 2f)
}

private val RpeGap = 6.dp
private val RpeFieldHeight = 48.dp

/** Schmalstes Feld, mit dem noch alle zehn in eine Reihe gehen; darunter zwei Reihen zu je fünf. */
private val RpeFieldMinWidth = 40.dp

/** Breiter werden die Felder nicht, auch wenn die Tafel mehr Platz hat. */
private val RpeFieldMaxWidth = 60.dp

/**
 * Zehn Felder 1–10 von grün nach rot; die gewählte Stufe ist gefüllt, ihre Bedeutung steht darunter.
 * Die Felder teilen sich die Breite gleichmäßig: alle zehn in einer Reihe oder – wenn es dafür zu eng ist –
 * zwei gleich lange Reihen. Ein einzelnes Feld in einer Restzeile gibt es nicht.
 */
@Composable
fun RpeSelector(selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.widthIn(max = RpeFieldMaxWidth * 10 + RpeGap * 9).fillMaxWidth()) {
            val perRow = if (maxWidth >= RpeFieldMinWidth * 10 + RpeGap * 9) 10 else 5
            Column(verticalArrangement = Arrangement.spacedBy(RpeGap)) {
                for (row in (1..10).chunked(perRow)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(RpeGap)) {
                        for (rpe in row) {
                            val color = rpeColor(rpe)
                            val active = rpe == selected
                            // wie die Marken im Cockpit: zart in der Stufenfarbe getönt, die gewählte Stufe voll gefüllt – ohne Rahmen
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(RpeFieldHeight)
                                    .clip(RoundedCornerShape(Radius.Inner))
                                    .background(if (active) color else Palette.tinted(color, 0.2f))
                                    .clickable { onSelect(rpe) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Text("$rpe", style = numberStyle(19.sp, FontWeight.Bold, if (active) Palette.Background else color))
                            }
                        }
                    }
                }
            }
        }
        Hint(selected?.let { rpeText(it) } ?: "1 = sehr leicht … 10 = maximal", color = selected?.let { rpeColor(it) } ?: Palette.TextDim)
    }
}

/** Abfrage nach der Fahrt: Wie anstrengend war das Training? */
@Composable
fun RpeDialog(initial: Int?, onDismiss: () -> Unit, onConfirm: (Int) -> Unit) {
    var choice by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Wie anstrengend war das Training?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Hint("Subjektive Anstrengung (RPE) über die ganze Einheit. Sie geht an Intervals.icu und erscheint in den Berichten in Drive.")
                RpeSelector(choice, { choice = it })
            }
        },
        confirmButton = {
            TextButton(enabled = choice != null, onClick = { choice?.let(onConfirm) }) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Später") } },
    )
}
