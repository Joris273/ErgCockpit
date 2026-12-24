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
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import de.ergcockpit.R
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
import androidx.compose.ui.unit.isSpecified
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import de.ergcockpit.core.domain.DfaBand
import de.ergcockpit.core.engine.LinkState
import java.util.Locale

/**
 * Farben der App: ruhiger, dunkler Grund ohne Rahmen; Flächen heben sich nur durch Helligkeit ab. Farbe tragen
 * allein Messwerte, Zustände und die eine Haupttaste – alles andere bleibt neutral.
 */
object Palette {
    val Background = Color(0xFF0B0F15)
    /** Karten */
    val Surface = Color(0xFF191E26)
    /** Tasten und hervorgehobene Flächen */
    val SurfaceHigh = Color(0xFF232932)
    /** Tasten auf Tasten (± in einer Stufentaste) */
    val SurfaceTop = Color(0xFF313843)
    /** Trennlinien und leere Spuren von Balken */
    val Outline = Color(0xFF2B323C)
    val Text = Color(0xFFF5F7FA)
    val TextDim = Color(0xFFAAB4C5)
    val TextFaint = Color(0xFF8691A3) // ≥ 4,5 : 1 auf Hintergrund und Karten (Befund N9)

    val Accent = Color(0xFF4CD08A)
    val Power = Color(0xFFFFC857)
    val HeartRate = Color(0xFFFF7A85)
    val Target = Color(0xFF8FB0E0)
    val Cadence = Color(0xFF7CC4FF)
    val Alpha = Color(0xFF45D9C4)
    val Ok = Color(0xFF4CD08A)
    val Warn = Color(0xFFFF9F45)
    val Error = Color(0xFFFF6B6B)
    /** Schrift und Symbol auf rot getönten Tasten (Beenden, Verwerfen): ≥ 4,8 : 1 bis Tönung 0,42 (Befund N3 c) */
    val ErrorOnTint = Color(0xFFFFC2C2)
    val Transition = Color(0xFFFFD257)

    /** Schrift auf den kräftigen Tasten (Start, Pause, Ausbelastung) */
    val OnOk = Color(0xFF04210F)
    val OnPower = Color(0xFF2A1F00)
    val OnError = Color(0xFF330606)

    private val Zones = listOf(
        Color(0xFF7F8CA3), Color(0xFF58A6FF), Color(0xFF4CD08A), Color(0xFFFFD257),
        Color(0xFFFF9F45), Color(0xFFFF6B6B), Color(0xFFC58BFF),
    )

    /** Farbe einer Leistungs- oder HF-Zone (1-basiert) */
    fun zone(zone: Int?): Color = if (zone == null) TextDim else Zones[(zone - 1).coerceIn(0, Zones.lastIndex)]

    fun dfa(alpha1: Double?): Color = when (alpha1?.let { DfaBand.of(it) }) {
        DfaBand.AEROBIC -> Ok
        DfaBand.TRANSITION -> Transition
        DfaBand.THRESHOLD -> Warn
        DfaBand.SEVERE -> Error
        null -> TextDim
    }

    /** Fläche in einer Signalfarbe getönt (aktive Taste, Zonenmarke) */
    fun tinted(color: Color, strength: Float = 0.24f, base: Color = SurfaceHigh): Color = lerp(base, color, strength)

    fun link(state: LinkState): Color = when (state) {
        LinkState.CONNECTED -> Ok
        LinkState.CONNECTING, LinkState.RECONNECTING -> Warn
        LinkState.DISCONNECTED -> TextDim
    }
}

/** Tabellenziffern: alle Ziffern gleich breit, damit Messwerte beim Wechsel nicht springen. */
private const val TABULAR = "tnum"

/** Schrift der App: Figtree (SIL OFL 1.1, siehe licenses/Figtree-OFL.txt) als variable Schrift in fünf Stärken. */
@OptIn(ExperimentalTextApi::class)
private fun figtree(weight: FontWeight) =
    Font(R.font.figtree, weight = weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

val AppFont = FontFamily(
    figtree(FontWeight.Normal), figtree(FontWeight.Medium), figtree(FontWeight.SemiBold),
    figtree(FontWeight.Bold), figtree(FontWeight.ExtraBold),
)

fun numberStyle(size: TextUnit, weight: FontWeight = FontWeight.SemiBold, color: Color = Palette.Text): TextStyle {
    val safe = safeTextSize(size)
    return TextStyle(fontFamily = AppFont, fontSize = safe, fontWeight = weight, color = color, fontFeatureSettings = TABULAR, lineHeight = safe * 1.05f)
}

/**
 * Schriftgröße aus Layoutmaßen nie kleiner als [MIN_TEXT_SP]: In sehr schmalen Fenstern (Splitscreen, Schwebefenster)
 * werden berechnete Größen sonst null oder negativ, und Compose bricht mit „lineHeight can't be negative“ ab (Befund H1).
 */
fun safeTextSize(size: TextUnit): TextUnit =
    if (size.isSpecified && (size.value.isNaN() || size.value < MIN_TEXT_SP)) MIN_TEXT_SP.sp else size

const val MIN_TEXT_SP = 1f

/**
 * Einzeilige Beschriftung, die bei Platzmangel (große Systemschrift, große Anzeige, schmales Fenster) zuerst
 * die Schrift bis auf [MIN_FIT_FRACTION] verkleinert und erst danach mit „…“ kürzt (Befund M15).
 */
@Composable
fun FitText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Unspecified,
) {
    val max = safeTextSize(style.fontSize.takeIf { it.isSpecified } ?: 14.sp)
    val min = safeTextSize(max * MIN_FIT_FRACTION)
    BasicText(
        text, modifier,
        style = style.copy(textAlign = textAlign),
        overflow = TextOverflow.Ellipsis, softWrap = false, maxLines = 1,
        autoSize = TextAutoSize.StepBased(minFontSize = min, maxFontSize = max, stepSize = 0.5.sp),
    )
}

@Composable
fun FitText(text: String, style: TextStyle, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Unspecified) =
    FitText(AnnotatedString(text), style, modifier, textAlign)

/** so weit verkleinert [FitText] die Schrift, bevor gekürzt wird */
const val MIN_FIT_FRACTION = 0.7f
private fun TextStyle.app() = copy(fontFamily = AppFont, fontFeatureSettings = TABULAR)

private val AppTypography = Typography().let { base ->
    Typography(
        displayLarge = base.displayLarge.app(), displayMedium = base.displayMedium.app(), displaySmall = base.displaySmall.app(),
        headlineLarge = base.headlineLarge.app(), headlineMedium = base.headlineMedium.app(), headlineSmall = base.headlineSmall.app(),
        titleLarge = base.titleLarge.app().copy(fontWeight = FontWeight.Bold),
        titleMedium = base.titleMedium.app().copy(fontWeight = FontWeight.SemiBold),
        titleSmall = base.titleSmall.app().copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = base.bodyLarge.app(), bodyMedium = base.bodyMedium.app(), bodySmall = base.bodySmall.app(),
        labelLarge = base.labelLarge.app().copy(fontWeight = FontWeight.SemiBold),
        labelMedium = base.labelMedium.app().copy(fontWeight = FontWeight.SemiBold),
        labelSmall = base.labelSmall.app().copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Rundungen der App: Karten [Radius.Card], Tasten [Radius.Button], kleine Marken [Radius.Chip]. */
object Radius {
    val Card = 22.dp
    val Button = 18.dp
    val Inner = 14.dp
    val Chip = 9.dp
}

private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun ErgCockpitTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        shapes = AppShapes,
        colorScheme = darkColorScheme(
            primary = Palette.Accent,
            onPrimary = Palette.OnOk,
            primaryContainer = Color(0xFF1C4A34),
            onPrimaryContainer = Color(0xFFC9F5DD),
            secondary = Palette.Power,
            onSecondary = Palette.OnPower,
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
            surfaceContainerHighest = Palette.SurfaceTop,
            surfaceContainerLow = Palette.Surface,
            surfaceContainerLowest = Palette.Background,
            surfaceTint = Color.Transparent,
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
    return if (s >= 3600) "%d:%02d:%02d".format(Locale.GERMANY, s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(Locale.GERMANY, s / 60, s % 60)
}

fun formatNumber(value: Double?, decimals: Int = 0, fallback: String = "–"): String =
    if (value == null || !value.isFinite()) fallback else String.format(Locale.GERMANY, "%.${decimals}f", value)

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
 * Hinterlegung eines Wertes: eine ruhige Fläche, zart in der Farbe des Wertes getönt ([strength] = Anteil der
 * Farbe). Einen Rand gibt es nur als Warnung über [border].
 */
fun Modifier.valueSurface(tint: Color, strength: Float = 0.12f, shape: Shape = RoundedCornerShape(Radius.Card), border: Color? = null): Modifier =
    this
        .clip(shape)
        .background(lerp(Palette.Surface, tint, strength))
        .then(if (border != null) Modifier.border(2.dp, border, shape) else Modifier)

/** Karte: ruhige Fläche ohne Rahmen, großzügig gerundet. Der Grundbaustein aller Bildschirme. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    color: Color = Palette.Surface,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(Radius.Card))
            .background(color)
            .padding(padding),
        content = content,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleMedium, color = Palette.Text, fontWeight = FontWeight.SemiBold)
}

@Composable
fun Hint(text: String, modifier: Modifier = Modifier, color: Color = Palette.TextDim, align: TextAlign? = null) {
    Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = color, textAlign = align)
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
        Switch(
            checked, onCheckedChange = null,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Palette.Accent, checkedThumbColor = Palette.OnOk,
                uncheckedTrackColor = Palette.SurfaceTop, uncheckedThumbColor = Palette.TextDim, uncheckedBorderColor = Color.Transparent,
            ),
        )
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

/** Wertebereich der α1-Achse in allen Diagrammen und in der Cockpit-Leiste (Befund N10). */
object AlphaAxis {
    const val MIN = 0.2f
    const val MAX = 1.6f
}
