package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py
import org.junit.Assert.assertEquals
import org.junit.Test

/** Python-Verhalten der Zahlen- und Textwerkzeuge, gegen CPython 3.12 geprüft. */
class HelpersGoldenTest {

    @Test
    fun `Zahlen- und Textwerkzeuge verhalten sich wie in Python`() {
        val cases = Golden.load("helpers_cases.json") as List<*>
        var checked = 0
        for (raw in cases) {
            val case = Dyn.obj(raw)!!
            val fn = case["fn"] as String
            val input = Golden.revive(case["input"])
            val expected = case["expected"]
            val label = "$fn($input)"
            val actual: String? = when (fn) {
                "float" -> PyText.parseFloat(input as String)?.let { Py.str(it) }
                "int" -> PyText.parseInt(input as String)?.let { Py.str(it) }
                "safe_float" -> PyText.safeFloat(input)?.let { Py.str(it) } ?: "None"
                "safe_int" -> PyText.safeInt(input)?.let { Py.str(it) } ?: "None"
                "fmt_pace" -> PlanAnalysis.fmtPace(PlanAnalysis.speedToPace(input))
                "format_duration" -> PlanAnalysis.formatDuration((input as Number).toLong())
                "round0" -> Py.str(Py.round(input as Double))
                "round2" -> Py.str(Py.round(input as Double, 2))
                "fixed" -> Py.fixed(input as Double, (case["decimals"] as Number).toInt())
                else -> throw AssertionError("Unbekannte Funktion $fn")
            }
            if (fn == "safe_float" || fn == "safe_int") {
                assertEquals(label, expected, actual)
            } else {
                assertEquals(label, expected as String?, actual)
            }
            checked++
        }
        assertEquals(cases.size, checked)
    }

    @Test
    fun `Leerraum und Zeilenteilung wie str_strip und str_split`() {
        assertEquals("a b", PyText.split(" a \t b\n").joinToString(" "))
        assertEquals("x", PyText.strip("  x　"))
        assertEquals(0, PyText.cmp("abc", "abc"))
        assertEquals(-1, PyText.cmp("ab", "abc"))
        // U+1F3C3 (Surrogatpaar) ist größer als U+E000; ein UTF-16-Vergleich würde es umdrehen.
        assertEquals(1, PyText.cmp("🏃", ""))
    }
}
