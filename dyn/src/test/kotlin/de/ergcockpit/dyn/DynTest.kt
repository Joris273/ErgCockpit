package de.ergcockpit.dyn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Die erwarteten Werte stammen aus CPython 3.12 (`round`, `str`, f-Strings, `json.dumps`). */
class DynTest {

    @Test
    fun `JSON - ganze Zahlen bleiben Long, Kommazahlen Double, Reihenfolge bleibt erhalten`() {
        val v = Dyn.obj(Dyn.parse("""{"b": 1, "a": 2.0, "c": [1, 2.5, "x", true, null], "d": 1e3, "e": {}}"""))!!
        assertEquals(listOf("b", "a", "c", "d", "e"), v.keys.toList())
        assertEquals(1L, v["b"])
        assertEquals(2.0, v["a"])
        assertEquals(listOf(1L, 2.5, "x", true, null), v["c"])
        assertEquals(1000.0, v["d"])
        assertTrue(Dyn.obj(v["e"])!!.isEmpty())
        assertNull(Dyn.parse("null"))
    }

    @Test
    fun `JSON schreiben wie json_dumps`() {
        val v = linkedMapOf("name" to "Größe \"x\"", "n" to 3L, "f" to 2.0, "list" to listOf(1L, 0.5), "leer" to emptyList<Any?>(), "none" to null)
        assertEquals("""{"name": "Größe \"x\"", "n": 3, "f": 2.0, "list": [1, 0.5], "leer": [], "none": null}""", Dyn.stringify(v))
        assertEquals("{\n  \"a\": [\n    1,\n    2\n  ]\n}", Dyn.stringify(mapOf("a" to listOf(1L, 2L)), indent = 2))
        assertEquals(v.toString(), Dyn.parse(Dyn.stringify(v)).toString())
    }

    @Test
    fun `round mit Stellen rundet den exakten Binaerwert`() {
        assertEquals(2.67, Py.round(2.675, 2), 0.0) // 2.675 liegt binär knapp unter der Mitte
        assertEquals(0.1, Py.round(0.125, 1), 0.0) // exakt darstellbar → zur geraden Ziffer
        assertEquals(0.4, Py.round(0.375, 1), 0.0)
        assertEquals(1.2, Py.round(1.25, 1), 0.0)
        assertEquals(1.4, Py.round(1.35, 1), 0.0)
        assertEquals(-1.2, Py.round(-1.25, 1), 0.0)
        assertEquals(123.5, Py.round(123.456, 1), 0.0)
    }

    @Test
    fun `round ohne Stellen rundet Halbe zur geraden Zahl`() {
        assertEquals(2L, Py.round(2.5))
        assertEquals(4L, Py.round(3.5))
        assertEquals(0L, Py.round(0.5))
        assertEquals(-2L, Py.round(-2.5))
        assertEquals(3L, Py.round(2.5000001))
        assertEquals(-3L, Py.int(-3.9))
        assertEquals(3L, Py.int(3.9))
    }

    @Test
    fun `Festkommaformat wie f-String`() {
        assertEquals("2.67", Py.fixed(2.675, 2))
        assertEquals("0.1", Py.fixed(0.125, 1))
        assertEquals("1.0", Py.fixed(1L, 1))
        assertEquals("250", Py.fixed(249.5, 0))
        assertEquals("250", Py.fixed(250.5, 0))
        assertEquals("-0.5", Py.fixed(-0.5, 1))
        assertEquals("0.00", Py.fixed(0.0, 2))
        assertEquals("-0.0", Py.fixed(-0.04, 1))
        assertEquals("-0", Py.fixed(-0.4, 0))
        assertEquals("1000000.0", Py.fixed(1e6, 1))
    }

    @Test
    fun `str wie in Python`() {
        assertEquals("250", Py.str(250L))
        assertEquals("250.0", Py.str(250.0))
        assertEquals("0.1", Py.str(0.1))
        assertEquals("0.30000000000000004", Py.str(0.1 + 0.2))
        assertEquals("12345678.0", Py.str(12345678.0))
        assertEquals("0.0001", Py.str(0.0001))
        assertEquals("1e-05", Py.str(0.00001))
        assertEquals("1.5e-07", Py.str(1.5e-7))
        assertEquals("1e+16", Py.str(1e16))
        assertEquals("1234567890123456.0", Py.str(1234567890123456.0))
        assertEquals("-2.5", Py.str(-2.5))
        assertEquals("None", Py.str(null))
        assertEquals("True", Py.str(true))
        assertEquals("abc", Py.str("abc"))
    }

    @Test
    fun `Zahlpruefung und Wahrheitswerte`() {
        assertTrue(Py.isNum(1L))
        assertTrue(Py.isNum(1.5))
        assertFalse(Py.isNum(true))
        assertFalse(Py.isNum(Double.NaN))
        assertFalse(Py.isNum("1"))
        assertFalse(Py.isNum(null))
        assertEquals(3.0, Py.num(3L)!!, 0.0)
        assertFalse(Py.truthy(0L))
        assertFalse(Py.truthy(0.0))
        assertFalse(Py.truthy(""))
        assertFalse(Py.truthy(emptyList<Any?>()))
        assertFalse(Py.truthy(emptyMap<String, Any?>()))
        assertFalse(Py.truthy(null))
        assertTrue(Py.truthy("0"))
        assertTrue(Py.truthy(listOf(0L)))
    }

    @Test
    fun `tiefe Kopie ist unabhaengig`() {
        val original = linkedMapOf<String, Any?>("a" to arrayListOf<Any?>(1L, linkedMapOf<String, Any?>("b" to 2L)))
        @Suppress("UNCHECKED_CAST")
        val copy = Dyn.deepCopy(original) as MutableMap<String, Any?>
        @Suppress("UNCHECKED_CAST")
        ((copy["a"] as MutableList<Any?>)[1] as MutableMap<String, Any?>)["b"] = 3L
        assertEquals(2L, Dyn.obj(Dyn.list(original["a"])!![1])!!["b"])
    }
}
