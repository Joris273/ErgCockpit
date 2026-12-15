package de.ergcockpit.plan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Einzelfälle der Zielauflösung und Schrittlogik; Erwartungswerte aus der Python-Fassung. */
class TrainingPlanRulesTest {

    private val refs: Map<String, Double?> = mapOf(
        "ftp" to 250.0, "lthr" to 165.0, "max_hr" to null, "threshold_speed" to null,
    )

    @Test
    fun `Prozent einer Herzfrequenz wird kaufmaennisch gerundet`() {
        // 70 % von 165 ergibt rechnerisch 115,5 und wird zu 116.
        val t = TrainingPlan.formatStepTargets(
            mapOf("duration" to 600L, "hr" to mapOf("units" to "%lthr", "value" to 70L)), refs, emptyMap(),
        )
        assertEquals("70% LTHR", t.relative)
        assertEquals("116 bpm", t.absolute)
    }

    @Test
    fun `Prozent FTP wird in Watt umgerechnet`() {
        val t = TrainingPlan.formatStepTargets(mapOf("power" to mapOf("units" to "%ftp", "value" to 95L)), refs, emptyMap())
        assertEquals("95% FTP", t.relative)
        assertEquals("238 W", t.absolute)
    }

    @Test
    fun `Rampe behaelt die Richtung und zeigt Pfeile`() {
        val t = TrainingPlan.formatStepTargets(
            mapOf("ramp" to true, "power" to mapOf("units" to "%ftp", "start" to 50L, "end" to 70L)), refs, emptyMap(),
        )
        assertEquals("50→70% FTP", t.relative)
        assertEquals("125→175 W", t.absolute)
    }

    @Test
    fun `Zone ohne Grenzen bleibt ohne absolute Angabe`() {
        val t = TrainingPlan.formatStepTargets(mapOf("power" to mapOf("units" to "power_zone", "value" to 2L)), refs, emptyMap())
        assertEquals("Z2", t.relative)
        assertEquals("", t.absolute)
    }

    @Test
    fun `Unbekannte Einheit wird unveraendert ausgegeben`() {
        val t = TrainingPlan.formatStepTargets(
            mapOf("pace" to mapOf("units" to "%xyz", "value" to 110L)), mapOf("threshold_speed" to null), emptyMap(),
        )
        assertEquals("110 %xyz", t.relative)
        assertEquals("", t.absolute)
    }

    @Test
    fun `Intensitaetsstufen nach Prozent FTP`() {
        fun label(percent: Long): Any? = TrainingPlan.flattenWorkoutSteps(
            listOf(mapOf("duration" to 300L, "power" to mapOf("units" to "%ftp", "value" to percent))), refs,
        )[0]["label"]
        assertEquals("Belastung", label(80L))
        assertEquals("Grundlage", label(60L))
        assertEquals("Erholung", label(50L))
    }

    @Test
    fun `Dauer- und Distanzanzeige`() {
        assertEquals("2:30min", TrainingPlan.fmtStepLength(150L))
        assertEquals("1h", TrainingPlan.fmtStepLength(3600L))
        assertEquals("1.50 km", TrainingPlan.fmtStepLength(null, 1500.0))
    }

    @Test
    fun `Nach einem Distanzschritt ist die Startzeit unbekannt`() {
        val rows = TrainingPlan.flattenWorkoutSteps(
            listOf(mapOf("distance" to 1500L, "text" to "frei"), mapOf("duration" to 60L)), refs,
        )
        assertEquals(0L, rows[0]["start_sec"])
        assertNull(rows[1]["start_sec"])
    }

    @Test
    fun `Mitternacht wird nicht als Uhrzeit ausgegeben`() {
        val workout = TrainingPlan.extractPlannedWorkout(
            mapOf("id" to 1L, "start_date_local" to "2026-12-16T00:00:00", "name" to "x"), null,
        )
        assertEquals("", workout["time"])
    }
}
