package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn

/**
 * Lädt die Referenzdaten aus `src/test/resources/golden` (erzeugt von `tools/make_golden.py`).
 * Sentinel-Texte `@@nan`, `@@inf`, `@@-inf` werden beim Laden zu Gleitkommazahlen.
 */
internal object Golden {

    fun text(name: String): String {
        val stream = Golden::class.java.classLoader.getResourceAsStream("golden/$name")
            ?: throw AssertionError("Referenzdatei fehlt: golden/$name")
        return stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    }

    fun load(name: String): Any? = revive(Dyn.parse(text(name)))

    /** Macht aus dem JSON-Modell Eingaben mit echten Gleitkommawerten (NaN, Unendlich) und frische Kopien. */
    fun revive(v: Any?): Any? = when (v) {
        is String -> when (v) {
            "@@nan" -> Double.NaN
            "@@inf" -> Double.POSITIVE_INFINITY
            "@@-inf" -> Double.NEGATIVE_INFINITY
            else -> v
        }
        is Map<*, *> -> LinkedHashMap<String, Any?>().also { m -> for ((k, x) in v) m[k as String] = revive(x) }
        is List<*> -> ArrayList<Any?>(v.size).also { l -> for (x in v) l.add(revive(x)) }
        else -> v
    }

    /** Vergleicht erwartete Referenzwerte mit einem Ergebnis, typgenau und in Schlüsselreihenfolge. */
    fun assertSameValue(name: String, expectedRaw: Any?, actual: Any?) {
        val expected = Dyn.stringify(revive(expectedRaw), 1)
        val got = Dyn.stringify(actual, 1)
        if (expected != got) throw AssertionError("$name: ${firstDiff(expected, got)}")
    }

    /** Vergleicht zwei Texte zeichengleich; bei Abweichung die erste abweichende Zeile. */
    fun assertSameText(name: String, expected: String, actual: String) {
        if (expected != actual) throw AssertionError("$name: ${firstDiff(expected, actual)}")
    }

    fun firstDiff(expected: String, actual: String): String {
        val e = expected.split("\n")
        val a = actual.split("\n")
        for (i in 0 until maxOf(e.size, a.size)) {
            val el = e.getOrNull(i)
            val al = a.getOrNull(i)
            if (el != al) return "Zeile ${i + 1} weicht ab\n  erwartet: $el\n  erhalten: $al"
        }
        return "identisch"
    }
}
