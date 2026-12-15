package de.ergcockpit.report

import de.ergcockpit.dyn.Py
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Python-Nachbildungen, die nur dieses Modul braucht (Slicing, int()/float()-Casts,
 * Formatierung mit `:02d`, `:+.1f`, `//` und `%`). Gemeinsame Basis liegt in [Py] aus `dyn`.
 */
/**
 * Python-`sum()` über Fließkommazahlen in CPython 3.12: Neumaier-kompensiert, in Listenreihenfolge.
 * Eine naive Summe weicht sonst in der letzten Stelle ab und verschiebt Rundungen wie 1,285 → 1,28/1,29.
 */
internal fun Iterable<Double>.sumPy(): Double {
    var f = 0.0
    var c = 0.0
    for (x in this) {
        val t = f + x
        c += if (Math.abs(f) >= Math.abs(x)) (f - t) + x else (x - t) + f
        f = t
    }
    return if (c != 0.0 && c.isFinite()) f + c else f
}

internal object RPy {

    /** Python-Slicing `seq[a:b]` mit Klemmung auf die Länge; leer, wenn `b <= a`. */
    fun <T> slice(seq: List<T>?, from: Int, to: Int): List<T> {
        if (seq == null) return emptyList()
        val n = seq.size
        val a = from.coerceIn(0, n)
        val b = to.coerceIn(0, n)
        return if (b <= a) emptyList() else seq.subList(a, b)
    }

    /** `_is_num(v) and v > 0`. */
    fun isPos(v: Any?): Boolean = Py.isNum(v) && Py.num(v)!! > 0

    /** Gültige Zahl als Double oder null. */
    fun num(v: Any?): Double? = Py.num(v)

    /** Python-Schreibweise eines Strings für `float(s)` (kein `1.5f`, kein `1_000`). */
    private val floatRegex = Regex("""^\s*[+-]?((\d+\.?\d*|\.\d+)([eE][+-]?\d+)?|inf|infinity|nan)\s*$""", RegexOption.IGNORE_CASE)
    private val intRegex = Regex("""^\s*[+-]?\d+\s*$""")

    /**
     * `cast(val)` aus `safe_cast`/`num` für `int`: None/bool/nicht konvertierbar → null.
     * Kommazahlen werden abgeschnitten (`int(3.7) == 3`), Strings wie in Python geparst.
     */
    fun safeInt(v: Any?): Long? = when (v) {
        null, is Boolean -> null
        is Long -> v
        is Int -> v.toLong()
        is Double -> if (v.isFinite()) v.toLong() else null
        is Float -> if (v.isFinite()) v.toLong() else null
        // Python: int("3.5") wirft ValueError, also kein Umweg über float.
        is String -> if (intRegex.matches(v)) v.trim().toLongOrNull() else null
        else -> null
    }

    /** `round(v, nd)` für beliebige Zahlen des Modells: Ganzzahl bleibt Ganzzahl (Python `round(int, n)` → int). */
    fun roundAny(v: Any?, nd: Int): Any? = when (v) {
        is Long -> v
        is Double -> Py.round(v, nd)
        else -> v
    }

    /** `a - b` mit Python-Typregel: nur Ganzzahl − Ganzzahl bleibt Ganzzahl, sonst Double. */
    fun subAny(a: Any?, b: Any?): Any? {
        if (a is Long && b is Long) return a - b
        return Py.num(a)!! - Py.num(b)!!
    }

    /** `float(v)` mit Endlichkeitsprüfung; null bei None, bool und nicht konvertierbaren Werten. */
    fun safeFloat(v: Any?): Double? = when (v) {
        null, is Boolean -> null
        is Long -> v.toDouble()
        is Int -> v.toDouble()
        is Double -> if (v.isFinite()) v else null
        is Float -> if (v.isFinite()) v.toDouble() else null
        is String -> if (floatRegex.matches(v)) v.trim().toDoubleOrNull()?.takeIf { it.isFinite() } else null
        else -> null
    }

    /** Geschwindigkeit (m/s) → Pace (Sekunden pro km); null bei 0 oder ungültig. */
    fun speedToPace(speed: Any?): Long? {
        val s = if (Py.isNum(speed)) Py.num(speed)!! else return null
        return if (s > 0) Py.round(1000.0 / s) else null
    }

    /** `f"{secs}s" if secs < 60 else f"{secs // 60}min"`. */
    fun fmtDuration(secs: Long): String = if (secs < 60) "${secs}s" else "${floorDiv(secs, 60)}min"

    /** Sekunden in lesbares Format: `1:15h` oder `45min`. */
    fun formatDuration(secs: Any?): String {
        val s = Py.num(secs) ?: return "0min"
        if (s <= 0) return "0min"
        val total = s.toLong()
        val m = floorDiv(total, 60)
        val h = floorDiv(m, 60)
        val mm = floorMod(m, 60)
        if (h > 0) return "$h:${pad2(mm)}h"
        return "${mm}min"
    }

    /** Sekunden in Zeit-Offset: `12:30` oder `1:15:20`. */
    fun formatTimeOffset(secs: Any?): String {
        val s = Py.num(secs) ?: return "00:00"
        if (s < 0) return "00:00"
        val total = s.toLong()
        val m = floorDiv(total, 60)
        val sec = floorMod(total, 60)
        val h = floorDiv(m, 60)
        val mm = floorMod(m, 60)
        return if (h > 0) "$h:${pad2(mm)}:${pad2(sec)}" else "${pad2(mm)}:${pad2(sec)}"
    }

    // ---------- Formatierung ----------

    /** `f"{n:02d}"` für ganze Zahlen (auch negativ: `-5` → `-5`). */
    fun pad2(n: Long): String {
        val neg = n < 0
        val digits = Math.abs(n).toString().padStart(2, '0')
        return if (neg) "-$digits" else digits
    }

    fun pad2(n: Int): String = pad2(n.toLong())

    /** `f"{x:.{d}f}"` (Bankers-Rundung auf den exakten Binärwert, Vorzeichen bei -0 erhalten). */
    fun fixed(x: Double, d: Int): String = Py.fixed(x, d)

    /** `f"{x:+.{d}f}"`: Vorzeichen immer, auch bei 0 (`+0.0`). */
    fun signedFixed(x: Double, d: Int): String {
        val s = Py.fixed(x, d)
        return if (s.startsWith("-")) s else "+$s"
    }

    /** `f"{x:.{d}f}"` für Zahlen des dynamischen Modells. */
    fun fixedAny(x: Any?, d: Int): String = fixed(Py.num(x) ?: throw IllegalArgumentException("keine Zahl: $x"), d)

    /** Python `//` für ganze Zahlen (Abrundung gegen −∞). */
    fun floorDiv(a: Long, b: Long): Long = Math.floorDiv(a, b)

    fun floorMod(a: Long, b: Long): Long = Math.floorMod(a, b)

    /**
     * Python `a // b` für Fließkommazahlen (CPython `_float_div_mod`): über fmod, damit
     * Rundungsfehler wie bei `floor(a / b)` nicht zu einem falschen Band führen.
     */
    fun pyFloorDiv(a: Double, b: Double): Double {
        var mod = a % b
        var div = (a - mod) / b
        if (mod != 0.0) {
            if ((b < 0) != (mod < 0)) {
                mod += b
                div -= 1.0
            }
        }
        var floordiv: Double
        if (div != 0.0) {
            floordiv = Math.floor(div)
            if (div - floordiv > 0.5) floordiv += 1.0
        } else {
            floordiv = Math.copySign(0.0, a / b)
        }
        return floordiv
    }

    /** Python `%` für Fließkommazahlen (Vorzeichen des Divisors). */
    fun modD(a: Double, b: Double): Double {
        val r = a % b
        return if (r != 0.0 && (r < 0) != (b < 0)) r + b else r
    }

    /** `round(x, nd)` für Double; NaN/Inf bleiben unverändert. */
    fun round(x: Double, nd: Int): Double = Py.round(x, nd)

    /** `round(x)` → ganze Zahl. */
    fun roundInt(x: Double): Long = Py.round(x)

    /** `int(round(x))` mit Long-Ergebnis. */
    fun intRound(x: Double): Long = Py.round(x)

    /** `int(x)` für Double, Abschneiden zur Null. */
    fun truncInt(x: Double): Long = x.toLong()

    /** Sortierbare Schlüsselreihenfolge wie `sorted(hist.items(), key=int(prefix))`. */
    fun sortBandKeys(hist: Map<String, Long>): LinkedHashMap<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        hist.entries.sortedBy { it.key.substringBefore('-').toLong() }.forEach { out[it.key] = it.value }
        return out
    }

    /** Sicheres Runden auf `nd` Nachkommastellen für Double-Summen (BigDecimal, Halbe gerade). */
    fun bigRound(x: Double, nd: Int): Double = BigDecimal(x).setScale(nd, RoundingMode.HALF_EVEN).toDouble()
}
