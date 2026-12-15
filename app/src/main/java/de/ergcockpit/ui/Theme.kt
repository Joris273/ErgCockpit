package de.ergcockpit.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ergcockpit.core.domain.DfaBand
import de.ergcockpit.core.engine.LinkState
import java.util.Locale

/** Farben der App: dunkler Grund, kräftige Signalfarben nur für Messwerte und Zustände. */
object Palette {
    val Background = Color(0xFF0B0E13)
    val Surface = Color(0xFF141A22)
    val SurfaceHigh = Color(0xFF1C2430)
    val Outline = Color(0xFF2A3442)
    val Text = Color(0xFFF2F5F8)
    val TextDim = Color(0xFF9AA7B5)

    val Accent = Color(0xFF2DD4BF)
    val Power = Color(0xFFFFC53D)
    val HeartRate = Color(0xFFFF5D6C)
    val Target = Color(0xFF7FA6D9)
    val Cadence = Color(0xFF7CC4FF)
    val Alpha = Color(0xFF2DD4BF)
    val Ok = Color(0xFF41D17A)
    val Warn = Color(0xFFFF8A3D)
    val Error = Color(0xFFFF5252)

    private val Zones = listOf(
        Color(0xFF7D8793), Color(0xFF4C9BFF), Color(0xFF41D17A), Color(0xFFFFD23D),
        Color(0xFFFF8A3D), Color(0xFFFF5252), Color(0xFFC56BFF),
    )

    /** Farbe einer Leistungs- oder HF-Zone (1-basiert) */
    fun zone(zone: Int?): Color = if (zone == null) TextDim else Zones[(zone - 1).coerceIn(0, Zones.lastIndex)]

    fun dfa(alpha1: Double?): Color = when (alpha1?.let { DfaBand.of(it) }) {
        DfaBand.AEROBIC -> Ok
        DfaBand.TRANSITION -> Color(0xFFFFD23D)
        DfaBand.THRESHOLD -> Warn
        DfaBand.SEVERE -> Error
        null -> TextDim
    }

    fun link(state: LinkState): Color = when (state) {
        LinkState.CONNECTED -> Ok
        LinkState.CONNECTING, LinkState.RECONNECTING -> Warn
        LinkState.DISCONNECTED -> TextDim
    }
}

/** Tabellenziffern: alle Ziffern gleich breit, damit Messwerte beim Wechsel nicht springen. */
private const val TABULAR = "tnum"

fun numberStyle(size: TextUnit, weight: FontWeight = FontWeight.SemiBold, color: Color = Palette.Text) =
    TextStyle(fontSize = size, fontWeight = weight, color = color, fontFeatureSettings = TABULAR, lineHeight = size * 1.05f)

private val AppTypography = Typography().let { base ->
    base.copy(
        bodyLarge = base.bodyLarge.copy(fontFeatureSettings = TABULAR),
        bodyMedium = base.bodyMedium.copy(fontFeatureSettings = TABULAR),
        bodySmall = base.bodySmall.copy(fontFeatureSettings = TABULAR),
        labelLarge = base.labelLarge.copy(fontFeatureSettings = TABULAR),
        labelMedium = base.labelMedium.copy(fontFeatureSettings = TABULAR),
        labelSmall = base.labelSmall.copy(fontFeatureSettings = TABULAR),
        titleMedium = base.titleMedium.copy(fontFeatureSettings = TABULAR),
        titleLarge = base.titleLarge.copy(fontFeatureSettings = TABULAR),
    )
}

@Composable
fun ErgCockpitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Color(0xFF00201C),
            primaryContainer = Color(0xFF12453F),
            onPrimaryContainer = Color(0xFFB9F5EC),
            secondary = Palette.Power,
            onSecondary = Color(0xFF2A1F00),
            secondaryContainer = Palette.SurfaceHigh,
            onSecondaryContainer = Palette.Text,
            tertiary = Palette.HeartRate,
            background = Palette.Background,
            onBackground = Palette.Text,
            surface = Palette.Surface,
            onSurface = Palette.Text,
            surfaceVariant = Palette.SurfaceHigh,
            onSurfaceVariant = Palette.TextDim,
            surfaceContainer = Palette.Surface,
            surfaceContainerHigh = Palette.SurfaceHigh,
            surfaceContainerHighest = Palette.SurfaceHigh,
            surfaceContainerLow = Palette.Surface,
            outline = Palette.Outline,
            outlineVariant = Palette.Outline,
            error = Palette.Error,
        ),
        typography = AppTypography,
    ) {
        // Ohne umschließendes Surface wäre die Standard-Textfarbe Schwarz
        CompositionLocalProvider(LocalContentColor provides Palette.Text, content = content)
    }
}

// ---------- Formatierung ----------

fun formatDuration(seconds: Int?): String {
    if (seconds == null) return "–:––"
    val s = seconds.coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun formatNumber(value: Double?, decimals: Int = 0, fallback: String = "–"): String =
    if (value == null || value.isNaN()) fallback else String.format(Locale.GERMANY, "%.${decimals}f", value)

fun formatInt(value: Int?, fallback: String = "–"): String = value?.toString() ?: fallback

// ---------- Fenstergröße ----------

/**
 * Größe des App-Fensters. Sie entscheidet über die Anordnung jedes Bildschirms, damit die App im
 * Querformat, im Hochformat und auf halber Breite im Splitscreen bedienbar bleibt.
 */
data class WindowLayout(val width: Dp, val height: Dp) {
    /** schmal: Hochformat oder halbe Breite im Splitscreen – Inhalte stehen untereinander statt nebeneinander */
    val narrow: Boolean get() = width < NARROW_BELOW

    /** niedrig: z. B. die halbe Breite im Querformat – Höhen werden knapper bemessen */
    val short: Boolean get() = height < SHORT_BELOW

    companion object {
        val NARROW_BELOW = 840.dp
        val SHORT_BELOW = 800.dp
    }
}

/** Fenstergröße des laufenden App-Fensters; gesetzt in [AppRoot]. */
val LocalWindowLayout = compositionLocalOf { WindowLayout(1100.dp, 680.dp) }

// ---------- Bausteine ----------

/**
 * Hinterlegung eines Wertes: ein weicher Verlauf in der Farbe des Wertes von oben nach unten und ein
 * dezenter Rand in derselben Farbe. [strength] ist die Deckkraft oben; [border] ersetzt den Rand
 * (z. B. eine Warnfarbe) und wird dann kräftiger gezeichnet.
 */
fun Modifier.valueSurface(tint: Color, strength: Float = 0.12f, shape: Shape = RoundedCornerShape(14.dp), border: Color? = null): Modifier =
    this
        .clip(shape)
        .background(Brush.verticalGradient(listOf(lerp(Palette.Surface, tint, strength), Palette.Surface)))
        .border(if (border != null) 2.dp else 1.dp, border ?: lerp(Palette.Outline, tint, 0.28f), shape)

@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: Dp = 14.dp,
    color: Color = Palette.Surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            // ein Hauch Licht von oben nimmt den Flächen das Flache
            .background(Brush.verticalGradient(listOf(lerp(color, Palette.SurfaceHigh, 0.55f), color)))
            .border(1.dp, Palette.Outline, RoundedCornerShape(14.dp))
            .padding(padding),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, color = Palette.Text, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Palette.TextDim) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color)
}

@Composable
fun StatusDot(color: Color, modifier: Modifier = Modifier, size: Dp = 10.dp) {
    Box(modifier.size(size).clip(CircleShape).background(color))
}

/** Beschriftung links, Wert rechts. */
@Composable
fun KeyValue(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color = Palette.Text) {
    Row(modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = Palette.TextDim)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier, hint: String? = null) {
    // Die ganze Zeile schaltet: mit verschwitzten Fingern ist der kleine Schalter schwer zu treffen
    Row(
        modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            if (hint != null) Hint(hint)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked, onCheckedChange = null)
    }
}

/**
 * Eingabefeld, das erst beim Verlassen oder Bestätigen übernimmt. Solange der Text nicht gültig
 * ist, bleibt der alte Wert erhalten und das Feld zeigt den Fehler an.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CommitField(
    label: String,
    value: String,
    onCommit: (String) -> Unit,
    modifier: Modifier = Modifier,
    suffix: String? = null,
    keyboard: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
    valid: (String) -> Boolean = { true },
) {
    var text by remember(value) { mutableStateOf(value) }
    val focus = LocalFocusManager.current
    val ok = valid(text)

    fun commit() {
        if (ok && text != value) {
            onCommit(text)
            // Geheimnisse nach der Übernahme nicht im Feld stehen lassen
            if (secret) text = ""
        }
    }
    // Wird die Tastatur mit der Zurück-Taste geschlossen, behält das Feld den Fokus: auch dann übernehmen,
    // sonst bleibt z. B. ein frisch eingetippter API-Key unwirksam.
    var focused by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) {
        if (!imeVisible && focused) {
            commit()
            focus.clearFocus()
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = { text = it },
        modifier = modifier.onFocusChanged {
            focused = it.isFocused
            if (!it.isFocused) commit()
        },
        label = { Text(label) },
        suffix = suffix?.let { { Text(it) } },
        singleLine = true,
        isError = !ok,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            commit()
            focus.clearFocus()
        }),
    )
}

@Composable
fun IntField(label: String, value: Int, range: IntRange, onCommit: (Int) -> Unit, modifier: Modifier = Modifier, suffix: String? = null) {
    CommitField(
        label, value.toString(), { onCommit(it.trim().toInt()) }, modifier, suffix, KeyboardType.Number,
        valid = { it.trim().toIntOrNull()?.let { v -> v in range } == true },
    )
}

@Composable
fun DecimalField(
    label: String,
    value: Double,
    range: ClosedFloatingPointRange<Double>,
    onCommit: (Double) -> Unit,
    modifier: Modifier = Modifier,
    suffix: String? = null,
    decimals: Int = 1,
) {
    fun parse(text: String) = text.trim().replace(',', '.').toDoubleOrNull()
    CommitField(
        label, String.format(Locale.GERMANY, "%.${decimals}f", value), { onCommit(parse(it)!!) }, modifier, suffix, KeyboardType.Decimal,
        valid = { parse(it)?.let { v -> v in range } == true },
    )
}

/** Kleine Kennzahl mit Beschriftung darüber, für Zusammenfassungen. */
@Composable
fun Stat(label: String, value: String, modifier: Modifier = Modifier, unit: String? = null, color: Color = Palette.Text) {
    Column(modifier) {
        Text(label.uppercase().replace('Α', 'α'), style = MaterialTheme.typography.labelSmall, color = Palette.TextDim, maxLines = 1)
        Row(verticalAlignment = Alignment.Bottom) {
            Text(value, style = numberStyle(22.sp, color = color), maxLines = 1)
            if (unit != null) Text(" $unit", style = MaterialTheme.typography.labelMedium, color = Palette.TextDim, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}
