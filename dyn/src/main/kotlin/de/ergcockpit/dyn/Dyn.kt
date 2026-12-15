package de.ergcockpit.dyn

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Dynamisches Datenmodell für die Portierung der Python-Auswertung: JSON-artige Werte, wie sie
 * Python als `dict`/`list`/`str`/`int`/`float`/`bool`/`None` führt.
 *
 * Zuordnung: Objekt → [LinkedHashMap] (Einfügereihenfolge wie in Python), Liste → [ArrayList],
 * ganze Zahl → [Long], Kommazahl → [Double], dazu [String], [Boolean] und `null`.
 * Die Trennung von [Long] und [Double] ist wichtig, weil Python beide unterschiedlich ausgibt
 * (`250` gegen `250.0`).
 */
typealias Obj = Map<String, Any?>
typealias MutableObj = MutableMap<String, Any?>

/**
 * Ein Wert, den Python als Tupel führt: `json.dumps` schreibt ihn als Liste, und so muss er auch
 * hier in JSON erscheinen, damit ein gespeicherter Stand wieder gelesen werden kann.
 */
interface JsonTuple {
    fun jsonList(): List<Any?>
}

object Dyn {

    private val json = Json { isLenient = false }

    /** Liest JSON in das dynamische Modell. Zahlen ohne Punkt und Exponent werden [Long]. */
    fun parse(text: String): Any? = fromElement(json.parseToJsonElement(text))

    private fun fromElement(e: JsonElement): Any? = when (e) {
        is JsonNull -> null
        is JsonObject -> LinkedHashMap<String, Any?>(e.size).also { map -> for ((k, v) in e) map[k] = fromElement(v) }
        is JsonArray -> ArrayList<Any?>(e.size).also { list -> for (v in e) list.add(fromElement(v)) }
        is JsonPrimitive -> when {
            e.isString -> e.content
            e.content == "true" -> true
            e.content == "false" -> false
            else -> {
                val c = e.content
                if (c.none { it == '.' || it == 'e' || it == 'E' }) c.toLongOrNull() ?: c.toDouble() else c.toDouble()
            }
        }
    }

    /**
     * Schreibt das dynamische Modell als JSON. Mit [indent] > 0 eingerückt wie `json.dumps(indent=…)`,
     * sonst kompakt mit den Python-Trennzeichen `", "` und `": "`. Nicht-ASCII-Zeichen bleiben erhalten
     * (entspricht `ensure_ascii=False`). `NaN` und unendliche Werte werden zu `null`.
     */
    fun stringify(value: Any?, indent: Int = 0): String = StringBuilder().also { write(it, value, indent, 0) }.toString()

    private fun write(sb: StringBuilder, v: Any?, indent: Int, level: Int) {
        when (v) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (v) "true" else "false")
            is String -> quote(sb, v)
            is Double -> if (v.isFinite()) sb.append(Py.str(v)) else sb.append("null")
            is Float -> write(sb, v.toDouble(), indent, level)
            is Number -> sb.append(v.toLong())
            is JsonTuple -> write(sb, v.jsonList(), indent, level)
            is Map<*, *> -> {
                if (v.isEmpty()) {
                    sb.append("{}")
                    return
                }
                sb.append('{')
                var first = true
                for ((k, item) in v) {
                    if (!first) sb.append(if (indent > 0) "," else ", ")
                    first = false
                    newline(sb, indent, level + 1)
                    quote(sb, k.toString())
                    sb.append(": ")
                    write(sb, item, indent, level + 1)
                }
                newline(sb, indent, level)
                sb.append('}')
            }
            is Iterable<*> -> {
                val items = v.toList()
                if (items.isEmpty()) {
                    sb.append("[]")
                    return
                }
                sb.append('[')
                for ((i, item) in items.withIndex()) {
                    if (i > 0) sb.append(if (indent > 0) "," else ", ")
                    newline(sb, indent, level + 1)
                    write(sb, item, indent, level + 1)
                }
                newline(sb, indent, level)
                sb.append(']')
            }
            // Kein stilles toString(): ein unbekannter Typ würde als Text im Cache landen und beim
            // nächsten Lauf nicht mehr gelesen (so gingen einmal die Zonengrenzen verloren).
            else -> throw IllegalArgumentException("Nicht als JSON darstellbar: ${v::class.qualifiedName}")
        }
    }

    private fun newline(sb: StringBuilder, indent: Int, level: Int) {
        if (indent > 0) {
            sb.append('\n')
            repeat(indent * level) { sb.append(' ') }
        }
    }

    private fun quote(sb: StringBuilder, s: String) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                else -> if (ch < ' ') sb.append("\\u%04x".format(ch.code)) else sb.append(ch)
            }
        }
        sb.append('"')
    }

    // ---------- Zugriff ----------

    /** Tiefe, veränderbare Kopie (entspricht `copy.deepcopy`). */
    fun deepCopy(v: Any?): Any? = when (v) {
        is Map<*, *> -> LinkedHashMap<String, Any?>(v.size).also { m -> for ((k, item) in v) m[k.toString()] = deepCopy(item) }
        is List<*> -> ArrayList<Any?>(v.size).also { l -> for (item in v) l.add(deepCopy(item)) }
        else -> v
    }

    @Suppress("UNCHECKED_CAST")
    fun obj(v: Any?): Obj? = v as? Map<String, Any?>

    @Suppress("UNCHECKED_CAST")
    fun list(v: Any?): List<Any?>? = v as? List<Any?>
}

/** Nachbildungen von Python-Verhalten, soweit es die Ausgabe beeinflusst. */
object Py {

    /** `isinstance(v, (int, float)) and not isinstance(v, bool)` und endlich. */
    fun isNum(v: Any?): Boolean = when (v) {
        is Boolean -> false
        is Double -> v.isFinite()
        is Float -> v.isFinite()
        is Number -> true
        else -> false
    }

    /** Zahl als [Double] oder `null`, wenn [v] keine gültige Zahl ist. */
    fun num(v: Any?): Double? = if (isNum(v)) (v as Number).toDouble() else null

    /** Wahrheitswert wie in Python: `None`, `False`, 0, leere Zeichenkette und leere Sammlung sind falsch. */
    fun truthy(v: Any?): Boolean = when (v) {
        null -> false
        is Boolean -> v
        is Double -> v != 0.0
        is Float -> v != 0f
        is Number -> v.toLong() != 0L
        is String -> v.isNotEmpty()
        is Collection<*> -> v.isNotEmpty()
        is Map<*, *> -> v.isNotEmpty()
        else -> true
    }

    /**
     * `round(x, ndigits)` für float: rundet den exakten Binärwert, Halbe zur geraden Ziffer. Wie in Python
     * behält ein negativer Wert, der auf null rundet, sein Vorzeichen (`round(-0.04, 1)` ist `-0.0`).
     */
    fun round(x: Double, ndigits: Int): Double {
        if (!x.isFinite()) return x
        val rounded = BigDecimal(x).setScale(ndigits, RoundingMode.HALF_EVEN).toDouble()
        return if (rounded == 0.0 && (x < 0 || 1.0 / x < 0)) -0.0 else rounded
    }

    /** `round(x)` ohne Stellenangabe: ganze Zahl, Halbe zur geraden Zahl (2,5 → 2; 3,5 → 4). */
    fun round(x: Double): Long = BigDecimal(x).setScale(0, RoundingMode.HALF_EVEN).toLong()

    /** `int(x)`: schneidet zur Null hin ab. */
    fun int(x: Double): Long = x.toLong()

    /** `f"{x:.{decimals}f}"`. Wie in Python behält ein negativer Wert sein Vorzeichen, auch wenn er auf null rundet. */
    fun fixed(x: Double, decimals: Int): String {
        val s = BigDecimal(x).setScale(decimals, RoundingMode.HALF_EVEN).toPlainString()
        val negative = x < 0 || (x == 0.0 && 1.0 / x < 0)
        return if (negative && !s.startsWith("-")) "-$s" else s
    }

    /** `f"{x:.{decimals}f}"` für beliebige Zahlen des dynamischen Modells. */
    fun fixed(x: Number, decimals: Int): String = fixed(x.toDouble(), decimals)

    /**
     * `str(v)` für die Werte des dynamischen Modells: `None`, `True`/`False`, ganze Zahlen ohne Punkt,
     * Kommazahlen in der kürzesten eindeutigen Schreibweise mit mindestens einer Nachkommastelle
     * (`250.0`, `0.1`, `1e-05`, `1e+16`).
     */
    fun str(v: Any?): String = when (v) {
        null -> "None"
        is Boolean -> if (v) "True" else "False"
        is Double -> floatStr(v)
        is Float -> floatStr(v.toDouble())
        is Number -> v.toLong().toString()
        else -> v.toString()
    }

    private fun floatStr(x: Double): String {
        if (x.isNaN()) return "nan"
        if (x.isInfinite()) return if (x > 0) "inf" else "-inf"
        if (x == 0.0) return if (1.0 / x < 0) "-0.0" else "0.0"
        val shortest = BigDecimal(java.lang.Double.toString(x)) // kürzeste eindeutige Dezimaldarstellung
        val abs = Math.abs(x)
        if (abs >= 1e-4 && abs < 1e16) {
            val plain = shortest.stripTrailingZeros().toPlainString()
            return if (plain.contains('.')) plain else "$plain.0"
        }
        // Exponentialschreibweise wie repr(): Mantisse ohne überflüssige Nullen, Exponent mindestens zweistellig
        val stripped = shortest.stripTrailingZeros()
        val digits = stripped.unscaledValue().abs().toString()
        val exponent = digits.length - 1 - stripped.scale()
        val mantissa = if (digits.length == 1) digits else digits[0] + "." + digits.substring(1)
        val sign = if (x < 0) "-" else ""
        val expSign = if (exponent < 0) "-" else "+"
        return "$sign${mantissa}e$expSign${Math.abs(exponent).toString().padStart(2, '0')}"
    }
}
