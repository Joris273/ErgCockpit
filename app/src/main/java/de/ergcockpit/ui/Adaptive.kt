package de.ergcockpit.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Reiht Bedienelemente waagerecht. Breit (Querformat) bleibt es eine einzige [Row] wie bisher;
 * schmal brechen die Inhalte in weitere Zeilen um, statt abgeschnitten oder überlappt zu werden.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UmbruchReihe(
    schmal: Boolean,
    modifier: Modifier = Modifier,
    abstand: Dp = 0.dp,
    zeilenAbstand: Dp = 0.dp,
    vertikal: Alignment.Vertical = Alignment.Top,
    inhalt: @Composable () -> Unit,
) {
    if (schmal) {
        FlowRow(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(abstand),
            verticalArrangement = Arrangement.spacedBy(zeilenAbstand),
        ) { inhalt() }
    } else {
        Row(
            modifier,
            horizontalArrangement = Arrangement.spacedBy(abstand),
            verticalAlignment = vertikal,
        ) { inhalt() }
    }
}
