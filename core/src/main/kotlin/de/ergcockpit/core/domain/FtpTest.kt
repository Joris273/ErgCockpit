package de.ergcockpit.core.domain

import kotlinx.serialization.Serializable

/** Die beiden FTP-Tests der App. */
enum class FtpTestKind {
    /** RPO 1–12: eine Minute und zwölf Minuten All-out, der anaerobe Anteil wird individuell abgezogen */
    RPO,

    /** Stufentest: Rampe im ERG-Modus bis zur Ausbelastung */
    RAMP,
}

/**
 * Phase eines FTP-Tests, zu der ein Schritt gehört.
 *
 * @property scored Testblock, dessen Leistung ins Ergebnis eingeht. Dauer und Soll liegen dort fest, sonst wäre das
 *   Ergebnis nicht vergleichbar.
 */
@Serializable
enum class TestPhase(val scored: Boolean) {
    WARMUP(false),

    /** 1 min All-out */
    SPRINT(true),
    RECOVERY(false),

    /** 12 min Zeitfahren */
    TRIAL(true),

    /** Stufen der Rampe */
    RAMP(true),
    COOLDOWN(false),
}

/**
 * Freie Fahrt gegen eine Steigung statt ERG: Die Leistung bestimmt allein der Fahrer.
 *
 * @param gradePct Steigung am Anfang des Schritts in %
 * @param expectedW grobe Erwartung für Vorschau, Signalton und Startsteigung – nie ein Soll
 */
@Serializable
data class FreeLoad(val gradePct: Double, val expectedW: Int)

/** Plausible FTP in Watt; gilt für Testergebnisse und für Werte aus Intervals.icu. */
val PLAUSIBLE_FTP_W: IntRange = 50..700
