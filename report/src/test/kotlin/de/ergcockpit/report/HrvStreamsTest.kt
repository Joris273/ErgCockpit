package de.ergcockpit.report

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Gleiche Fälle wie `test_summarize_hrv_streams_*` in der Python-Vorlage. */
class HrvStreamsTest {

    /** α1 fällt linear mit HF und Leistung: 0,75 bei 150 bpm / 250 W (Sekunde 500). */
    private fun streams(n: Int = 600): List<Map<String, Any?>> {
        val alpha = (0 until n).map<Int, Any?> { 1.25 - it / 1000.0 } + listOf(null, 3.0, true)
        val hr = (0 until n).map<Int, Any?> { 100 + it / 10.0 } + listOf(150L, 150L, 150L)
        val watts = (0 until n).map<Int, Any?> { 100 + it * 0.3 } + listOf(250L, 250L, 250L)
        val resp = List<Any?>(10) { null } + listOf(20.0, 22.0, 30.0, 100.0)
        return listOf(
            mapOf("type" to "dfa_a1", "data" to alpha),
            mapOf("type" to "heartrate", "data" to hr),
            mapOf("type" to "watts", "data" to watts),
            mapOf("type" to "respiration", "data" to resp),
        )
    }

    @Test
    fun summaryHasDfaRespirationAndHrvt1() {
        val s = summarizeHrvStreams(streams())
        assertEquals(600L, s["dfa_a1_valid_sec"])
        assertEquals(0.95, s["dfa_a1_avg"])
        assertEquals(500L, s["dfa_a1_above_hrvt1_sec"])
        assertEquals(0L, s["dfa_a1_below_hrvt2_sec"])
        assertEquals(150L, s["hrvt1_hr"])
        assertEquals(250L, s["hrvt1_power"])
        assertEquals(24.0, s["respiration_avg"])
        assertEquals(30.0, s["respiration_max"])
    }

    /** Wie `test_hrvt1_needs_intensity_span_and_clear_decline`: gleichmässige Fahrt oder kein Abfall → keine Schwelle. */
    @Test
    fun hrvt1NeedsIntensitySpanAndClearDecline() {
        val n = 900
        val alpha = (0 until n).map { 0.75 + 0.4 * Math.sin(it * 0.7) }
        val steady = listOf(
            mapOf("type" to "dfa_a1", "data" to alpha),
            mapOf("type" to "heartrate", "data" to (0 until n).map { (100 + it % 7).toLong() }),
            mapOf("type" to "watts", "data" to (0 until n).map { (130 + it % 13).toLong() }),
        )
        var s = summarizeHrvStreams(steady)
        assertEquals(n.toLong(), s["dfa_a1_valid_sec"])
        assertFalse(s.containsKey("hrvt1_hr"))
        assertFalse(s.containsKey("hrvt1_power"))
        val wide = listOf(
            mapOf("type" to "dfa_a1", "data" to alpha),
            mapOf("type" to "heartrate", "data" to (0 until n).map { 100 + it / 15.0 }),
            mapOf("type" to "watts", "data" to (0 until n).map { 100 + it * 0.2 }),
        )
        s = summarizeHrvStreams(wide)
        assertFalse(s.containsKey("hrvt1_hr"))
        assertFalse(s.containsKey("hrvt1_power"))
    }

    @Test
    fun noThresholdWithoutCrossingAndEmptyWithoutData() {
        val above = listOf(
            mapOf("type" to "dfa_a1", "data" to (0 until 400).map { 1.0 + it / 10000.0 }),
            mapOf("type" to "heartrate", "data" to (0 until 400).map { 120 + it / 10.0 }),
        )
        val s = summarizeHrvStreams(above)
        assertEquals(400L, s["dfa_a1_above_hrvt1_sec"])
        assertFalse(s.containsKey("hrvt1_hr"))
        assertTrue(summarizeHrvStreams(listOf(mapOf("type" to "dfa_a1", "data" to List(30) { 0.8 }))).isEmpty())
        assertTrue(summarizeHrvStreams(null).isEmpty())
    }

    @Test
    fun streamTypesDecideTheExtraRequest() {
        assertTrue(wantsHrvStreams(mapOf("stream_types" to listOf("time", "dfa_a1"))))
        assertTrue(wantsHrvStreams(mapOf("stream_types" to listOf("respiration"))))
        assertFalse(wantsHrvStreams(mapOf("stream_types" to listOf("time", "watts"))))
        assertFalse(wantsHrvStreams(emptyMap()))
    }
}
