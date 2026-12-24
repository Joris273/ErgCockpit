package de.ergcockpit.core.sound

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceBankTest {

    private fun bank(vararg texts: String) = VoiceBank(texts.mapIndexed { i, t -> VoiceBank.Clip(t, i * 100, 100, 1000 + i) })

    private fun VoiceBank.texts(sentence: String) = parts(sentence)?.map { it.clip.text }

    @Test
    fun `Ansage zerfaellt an den Satzzeichen, der laengste Baustein zuerst`() {
        val b = bank("Gleich geht's los:", "4 Minuten,", "4 Minuten", "280 Watt.", "30,", "Gleich:", "Gleich 8", "Gleich 8 Intervalle:", "30 Sekunden,")
        assertEquals(listOf("Gleich geht's los:", "4 Minuten,", "280 Watt."), b.texts("Gleich geht's los: 4 Minuten, 280 Watt."))
        // ohne eigenen Baustein für „4 Minuten 30“ setzt sich die Dauer aus zweien zusammen
        assertEquals(listOf("Gleich geht's los:", "4 Minuten", "30,", "280 Watt."), b.texts("Gleich geht's los: 4 Minuten 30, 280 Watt."))
        assertEquals(listOf("Gleich 8 Intervalle:", "30 Sekunden,", "280 Watt."), b.texts("Gleich 8 Intervalle: 30 Sekunden, 280 Watt."))
    }

    @Test
    fun `fehlt die passende Betonung, gilt derselbe Wortlaut mit anderem Satzzeichen`() {
        val b = bank("Pause:", "15 Sekunden,", "2 Minuten")
        assertEquals(listOf("Pause:", "15 Sekunden,"), b.texts("Pause: 15 Sekunden."))
        // ein Baustein, der nahtlos weitergeht, passt nicht ans Satzende
        assertNull(b.texts("Pause: 2 Minuten."))
    }

    @Test
    fun `ein nicht aufgenommener Teil verwirft die ganze Ansage`() {
        val b = bank("Weiter:", "20 Minuten,", "200 Watt.")
        assertNull(b.parts("Weiter: 20 Minuten, 1200 Watt."))
        assertNull(b.durationMs("Weiter: 21 Minuten, 200 Watt."))
        assertNull(b.parts(""))
        assertNull("leeres Verzeichnis", bank().parts("Weiter: 20 Minuten."))
    }

    @Test
    fun `Dauer ist die Summe der Aufnahmen und Pausen, nach der letzten keine`() {
        val b = bank("Gleich 8 Intervalle:", "30 Sekunden,", "330 Watt.", "Pause:", "15 Sekunden,", "150 Watt.")
        val expected = 1000 + 1001 + 1002 + 1003 + 1004 + 1005 +
            2 * VoiceBank.PAUSE_COLON_MS + 2 * VoiceBank.PAUSE_COMMA_MS + VoiceBank.PAUSE_SENTENCE_MS
        assertEquals(expected.toLong(), b.durationMs("Gleich 8 Intervalle: 30 Sekunden, 330 Watt. Pause: 15 Sekunden, 150 Watt."))
        assertEquals(0, b.parts("Pause: 15 Sekunden, 150 Watt.")!!.last().pauseMs)
        // ohne Satzzeichen geht es nahtlos weiter
        val c = bank("4 Minuten", "30,", "280 Watt.")
        assertEquals(listOf(0, VoiceBank.PAUSE_COMMA_MS, 0), c.parts("4 Minuten 30, 280 Watt.")!!.map { it.pauseMs })
    }

    @Test
    fun `Verzeichnis lesen`() {
        val b = VoiceBank.parse(sequenceOf("# Kommentar", "", "Halbzeit!\t0\t4711\t612", "Los!\t4711\t2000\t430"))
        assertEquals(2, b.size)
        assertEquals(VoiceBank.Clip("Los!", 4711, 2000, 430), b.parts("Los!")!!.single().clip)
        assertThrows(IllegalArgumentException::class.java) { VoiceBank.parse(sequenceOf("Los!\t4711")) }
    }

    @Test
    fun `geschaetzte Dauer folgt den gesprochenen Zahlwoertern`() {
        assertEquals("zweihundertdreiundachtzig", SpeechEstimate.numberWord(283))
        assertEquals("einhunderteins", SpeechEstimate.numberWord(101))
        assertEquals("einundzwanzig", SpeechEstimate.numberWord(21))
        assertEquals("eintausendzweihundert", SpeechEstimate.numberWord(1200))
        assertEquals("sechzehn", SpeechEstimate.numberWord(16))
        assertTrue(SpeechEstimate.ms("283 Watt.") > SpeechEstimate.ms("200 Watt."))
        assertTrue(SpeechEstimate.ms("123456789012345678901 Watt.") > 0)
    }

    @Test
    fun `geschaetzte Dauer trifft die gemessene der Google-Stimme und liegt eher darueber`() {
        // gemessen mit synthesizeToFile, Stimme de-DE-language, Sprechtempo 1,1 (Serie noch im früheren Wortlaut)
        val measured = mapOf(
            "Gleich geht's los: 4 Minuten, 280 Watt." to 4314,
            "Gleich Erholung: 2 Minuten, 150 Watt." to 4155,
            "Gleich Intervall 2 von 5: 4 Minuten, 283 Watt, Trittfrequenz 65." to 7829,
            "Gleich: 8 mal 30 Sekunden, 330 Watt. Pause: 15 Sekunden, 150 Watt." to 8563,
            "Gleich Ausfahren: 10 Minuten, 163 Watt, fallend auf 113 Watt, Trittfrequenz 85." to 9018,
            "Weiter: 20 Minuten, 200 Watt." to 3761,
            "Noch zehn Sekunden – gleich geschafft!" to 2831,
            "Halbzeit!" to 999,
            "Los!" to 705,
            "Serie geschafft!" to 1328,
            "Herzfrequenz an der Grenze – Leistung wird reduziert." to 3898,
            "Gleich Intervall 12 von 15: 1 Minute 30, 377 Watt, Trittfrequenz 100." to 8363,
        )
        for ((text, ms) in measured) {
            val delta = SpeechEstimate.ms(text) - ms
            assertTrue("„$text“: ${delta} ms", delta in -250..700)
        }
    }
}
