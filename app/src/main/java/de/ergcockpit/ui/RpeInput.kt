package de.ergcockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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

/** Zehn Felder 1–10 von grün nach rot; die gewählte Stufe ist gefüllt, ihre Bedeutung steht darunter. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun RpeSelector(selected: Int?, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (rpe in 1..10) {
                val color = rpeColor(rpe)
                val active = rpe == selected
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (active) color else Palette.SurfaceHigh)
                        .border(2.dp, color, RoundedCornerShape(10.dp))
                        .clickable { onSelect(rpe) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text("$rpe", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = if (active) Palette.Background else Palette.Text)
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
