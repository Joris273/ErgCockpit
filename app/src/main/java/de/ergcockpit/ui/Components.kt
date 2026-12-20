package de.ergcockpit.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Button as MaterialButton
import androidx.compose.material3.FilledTonalButton as MaterialTonalButton
import androidx.compose.material3.TextButton as MaterialTextButton

/*
 * Tasten der App in der Formensprache des Cockpits: gerundetes Rechteck statt Pille, Flächen ohne Rahmen, Farbe nur
 * für die eine Hauptaktion. Die Funktionen heißen wie ihre Vorbilder aus Material 3, damit jede Aufrufstelle
 * unverändert bleibt – die Bildschirme importieren die Material-Tasten deshalb bewusst NICHT, sondern nutzen diese
 * hier aus dem eigenen Paket. Wer eine Material-Taste importiert, bekommt wieder die Pillenform.
 */

private val ButtonShape = RoundedCornerShape(Radius.Inner)
private val ButtonPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)

/** Hauptaktion eines Bereichs: grün wie „Start“ im Cockpit. */
@Composable
fun Button(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = ButtonPadding, content: @Composable RowScope.() -> Unit) {
    MaterialButton(
        onClick, modifier, enabled, ButtonShape,
        ButtonDefaults.buttonColors(
            containerColor = Palette.Accent, contentColor = Palette.OnOk,
            disabledContainerColor = Palette.SurfaceHigh, disabledContentColor = Palette.TextFaint,
        ),
        contentPadding = contentPadding, content = content,
    )
}

/** Gewöhnliche Aktion: helle Fläche, weiße Schrift – wie die Tasten der Cockpit-Leiste. */
@Composable
fun FilledTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = ButtonPadding, content: @Composable RowScope.() -> Unit) {
    MaterialTonalButton(
        onClick, modifier, enabled, ButtonShape,
        ButtonDefaults.filledTonalButtonColors(
            containerColor = Palette.SurfaceTop, contentColor = Palette.Text,
            disabledContainerColor = Palette.SurfaceHigh, disabledContentColor = Palette.TextFaint,
        ),
        contentPadding = contentPadding, content = content,
    )
}

/** Nebenaktion: zart grün getönte Fläche statt eines Rahmens, damit sie auf jeder Karte sichtbar bleibt. */
@Composable
fun OutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = ButtonPadding, content: @Composable RowScope.() -> Unit) {
    MaterialTonalButton(
        onClick, modifier, enabled, ButtonShape,
        ButtonDefaults.filledTonalButtonColors(
            containerColor = Palette.tinted(Palette.Accent, 0.16f), contentColor = Palette.Accent,
            disabledContainerColor = Palette.SurfaceHigh, disabledContentColor = Palette.TextFaint,
        ),
        contentPadding = contentPadding, content = content,
    )
}

/** Unauffällige Aktion ohne Fläche (Abbrechen, Löschen, „mehr …“). */
@Composable
fun TextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, contentPadding: PaddingValues = ButtonPadding, content: @Composable RowScope.() -> Unit) {
    MaterialTextButton(onClick, modifier, enabled, ButtonShape, contentPadding = contentPadding, content = content)
}

/**
 * Kennzahlen in gleich breiten Spalten, linksbündig je Spalte. Die Spaltenzahl folgt der Breite und wird so gewählt,
 * dass alle Zeilen gleich voll sind (zwölf Werte stehen als 6 + 6 oder 4 + 4 + 4, nie als 8 + 4) – solange dafür
 * höchstens die Hälfte der möglichen Spalten geopfert wird; bei einer Primzahl an Werten bleibt eine Restzeile.
 */
@Composable
fun StatGrid(modifier: Modifier = Modifier, minCell: Dp = 86.dp, gap: Dp = 12.dp, rowGap: Dp = 10.dp, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val n = measurables.size
        if (n == 0) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gapPx = gap.roundToPx()
        val minCellPx = minCell.roundToPx()
        // ohne feste Breite (waagerechtes Scrollen) stehen alle Werte in einer Zeile
        val width = if (constraints.hasBoundedWidth) constraints.maxWidth else n * minCellPx + (n - 1) * gapPx
        val fit = ((width + gapPx) / (minCellPx + gapPx)).coerceIn(1, n)
        val cols = (fit downTo 1).firstOrNull { n % it == 0 && it * 2 > fit } ?: fit
        val cell = (width - gapPx * (cols - 1)) / cols
        val placeables = measurables.map { it.measure(Constraints(maxWidth = cell)) }
        val rows = placeables.chunked(cols)
        val heights = rows.map { row -> row.maxOf { it.height } }
        val height = heights.sum() + rowGap.roundToPx() * (rows.size - 1)
        layout(width, height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
            var y = 0
            rows.forEachIndexed { r, row ->
                row.forEachIndexed { c, p -> p.placeRelative(c * (cell + gapPx), y) }
                y += heights[r] + rowGap.roundToPx()
            }
        }
    }
}