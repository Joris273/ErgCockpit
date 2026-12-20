package de.ergcockpit.plan

import de.ergcockpit.dyn.Py
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * Python-Verhalten für Zeichenketten, Zahlen und Daten, soweit [Py] es nicht abdeckt.
 * Nur innerhalb des Moduls `plan`.
 */
internal object PyText {

    private val FLOAT_RE = Regex("""[+-]?((\d(_?\d)*)(\.(\d(_?\d)*)?)?|\.\d(_?\d)*)([eE][+-]?\d(_?\d)*)?""")
    private val SPECIAL_FLOAT_RE = Regex("""[+-]?(inf|infinity|nan)""", RegexOption.IGNORE_CASE)
    private val INT_RE = Regex("""[+-]?\d(_?\d)*""")
    private val DATE_RE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val DATETIME_RE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})T(\d{1,2}):(\d{1,2}):(\d{1,2})""")

    /** `str.isspace()` für ein Codepoint. */
    fun isSpace(cp: Int): Boolean = when (cp) {
        0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x1C, 0x1D, 0x1E, 0x1F, 0x20, 0x85, 0xA0, 0x1680,
        0x2028, 0x2029, 0x202F, 0x205F, 0x3000 -> true
        else -> cp in 0x2000..0x200A
    }

    /** `str.strip()` ohne Argument. */
    fun strip(s: String): String {
        var start = 0
        var end = s.length
        while (start < end) {
            val cp = s.codePointAt(start)
            if (!isSpace(cp)) break
            start += Character.charCount(cp)
        }
        while (end > start) {
            val cp = s.codePointBefore(end)
            if (!isSpace(cp)) break
            end -= Character.charCount(cp)
        }
        return s.substring(start, end)
    }

    /** `str.split()` ohne Argument. */
    fun split(s: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            if (isSpace(cp)) {
                if (sb.isNotEmpty()) {
                    out.add(sb.toString())
                    sb.setLength(0)
                }
            } else {
                sb.appendCodePoint(cp)
            }
            i += Character.charCount(cp)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    /** Vergleich zweier Zeichenketten nach Codepoints, wie Python es tut. */
    fun cmp(a: String, b: String): Int {
        var i = 0
        var j = 0
        while (i < a.length && j < b.length) {
            val ca = a.codePointAt(i)
            val cb = b.codePointAt(j)
            if (ca != cb) return if (ca < cb) -1 else 1
            i += Character.charCount(ca)
            j += Character.charCount(cb)
        }
        val restA = i < a.length
        val restB = j < b.length
        return when {
            restA && !restB -> 1
            !restA && restB -> -1
            else -> 0
        }
    }

    /** `len(s)` in Codepoints. */
    fun len(s: String): Int = s.codePointCount(0, s.length)

    /** `s[:n]` in Codepoints (n >= 0). */
    fun prefix(s: String, n: Int): String {
        if (n >= len(s)) return s
        return s.substring(0, s.offsetByCodePoints(0, n))
    }

    /** `s[a:b]` in Codepoints (a, b >= 0). */
    fun slice(s: String, a: Int, b: Int): String {
        val total = len(s)
        val from = minOf(a, total)
        val to = minOf(b, total)
        if (to <= from) return ""
        return s.substring(s.offsetByCodePoints(0, from), s.offsetByCodePoints(0, to))
    }

    /** `list[:n]` für eine Liste (auch negative n wie in Python). */
    fun <T> head(list: List<T>, n: Int): List<T> = if (n >= 0) list.take(n) else list.dropLast(-n)

    /** `float(text)` mit Python-Grammatik. Liefert null bei ungültiger Eingabe. */
    fun parseFloat(text: String): Double? {
        val t = strip(text)
        if (SPECIAL_FLOAT_RE.matches(t)) {
            val negative = t.startsWith("-")
            val value = if (t.lowercase().contains("nan")) Double.NaN else Double.POSITIVE_INFINITY
            return if (negative && value.isInfinite()) Double.NEGATIVE_INFINITY else value
        }
        if (!FLOAT_RE.matches(t)) return null
        return t.replace("_", "").toDouble()
    }

    /** `int(text)` für Zeichenketten. Liefert null bei ungültiger Eingabe oder Überlauf. */
    fun parseInt(text: String): Long? {
        val t = strip(text)
        if (!INT_RE.matches(t)) return null
        return t.replace("_", "").toLongOrNull()
    }

    /** `safe_cast(v, float)` aus intervals_analysis: None, bool, nicht endlich → null. */
    fun safeFloat(v: Any?): Double? {
        val d: Double = when (v) {
            null, is Boolean -> return null
            is Double -> v
            is Number -> v.toDouble()
            is String -> parseFloat(v) ?: return null
            else -> return null
        }
        return if (d.isFinite()) d else null
    }

    /** `safe_cast(v, int)` aus intervals_analysis. */
    fun safeInt(v: Any?): Long? = when (v) {
        null, is Boolean -> null
        is Long -> v
        is Double -> if (v.isFinite()) v.toLong() else null
        is Number -> v.toLong()
        is String -> parseInt(v)
        else -> null
    }

    /** `a or b` mit Python-Wahrheitswert. */
    fun or(a: Any?, b: Any?): Any? = if (Py.truthy(a)) a else b

    /** `str(v or "")`. */
    fun strOrEmpty(v: Any?): String = if (Py.truthy(v)) Py.str(v) else ""

    /** Ob ein Zahlenwert truthy ist (nicht null und ungleich 0). */
    fun truthyDouble(d: Double?): Boolean = d != null && d != 0.0

    /** Ob ein Ganzzahlwert truthy ist. */
    fun truthyLong(l: Long?): Boolean = l != null && l != 0L

    /** `datetime.strptime(s, "%Y-%m-%d").date()` für die gängigen Formen; sonst null. */
    fun parseIsoDate(s: String): LocalDate? {
        val m = DATE_RE.matchEntire(s) ?: return null
        return try {
            LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        } catch (ex: java.time.DateTimeException) {
            null
        }
    }

    /** `datetime.strptime(s, "%Y-%m-%dT%H:%M:%S")`; sonst null. */
    fun parseIsoDateTime(s: String): LocalDateTime? {
        val m = DATETIME_RE.matchEntire(s) ?: return null
        val g = m.groupValues
        return try {
            LocalDateTime.of(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].toInt())
        } catch (ex: java.time.DateTimeException) {
            null
        }
    }

    /** `f"{n:02d}"`. */
    fun pad2(n: Long): String = String.format(java.util.Locale.ROOT, "%02d", n)
}
