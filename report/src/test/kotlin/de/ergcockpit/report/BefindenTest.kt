package de.ergcockpit.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Befinden im Erholungs-Kontext: nur gefüllte Felder, Wörter der Readiness-App (synthetische Werte). */
class BefindenTest {

    private val activity = mapOf<String, Any?>("date" to "2026-12-14T07:00:00")

    @Test
    fun ohneBefindenWederSpalteNochSkala() {
        val md = mdWellnessContext(mapOf("2026-12-14" to mapOf("hrv" to 60.0, "sleep_quality" to 2L)), listOf(activity))
        assertEquals("| Datum | Gewicht | Schlaf | HRV | Ruhe-HF | SpO2 | CTL (Fitness) | ATL (Ermüdung) | Form (TSB) | Notiz |", md[1])
        assertEquals("| 2026-12-14 | - | - | 60.0 | - | - | - | - | - | - |", md[3])
        assertFalse(md.any { it.startsWith("Befinden =") })
        assertEquals("\n---\n", md.last())
    }

    @Test
    fun nurGefuellteSpaltenUndSkalaEinmal() {
        val wellness = mapOf(
            "2026-12-13" to mapOf("fatigue" to 1L, "comments" to "locker"),
            "2026-12-14" to mapOf("fatigue" to 3L, "stress" to 2.0, "injury" to 4L, "readiness" to 55.0),
        )
        val md = mdWellnessContext(wellness, listOf(activity))
        assertTrue(md[1].endsWith("| Form (TSB) | Müdigkeit | Stress | Beschwerden | Notiz |"))
        assertEquals("| 2026-12-13 | - | - | - | - | - | - | - | - | 1 – frisch | - | - | locker |", md[3])
        assertEquals("| 2026-12-14 | - | - | - | - | - | - | - | - | 3 – müde | 2 – normal | 4 – verletzt | Readiness: 55.0 |", md[4])
        assertEquals(
            "Befinden = Selbsteinschätzung 1–4, 1 = bestens: Müdigkeit frisch/normal/müde/erschöpft; " +
                "Stress kaum/normal/hoch/sehr hoch; Beschwerden keine/leicht/deutlich/verletzt",
            md[md.size - 2],
        )
        assertEquals(1, md.count { it.startsWith("Befinden =") })
    }

    @Test
    fun wertAusserhalbDerSkalaBleibtRoh() {
        assertEquals("2 – gut", befindenText("mood", 2.0))
        assertEquals("1 – sehr hoch", befindenText("motivation", 1L))
        assertEquals("2.5", befindenText("mood", 2.5))
        assertEquals("9", befindenText("fatigue", 9L))
        assertEquals("2", befindenText("sleep_quality", 2L))
    }

    @Test
    fun injuryWirdUebernommen() {
        assertEquals(1L, extractWellness(mapOf("injury" to 1L))["injury"])
        assertFalse(extractWellness(mapOf("injury" to null)).containsKey("injury"))
    }
}
