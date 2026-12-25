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

    /**
     * Vorlauf vor einem All-out: Der ERG-Modus ist schon aus, der Fahrer rollt weiter, und die App misst den eingelegten
     * Gang. Er zählt zum Einfahren bzw. zur Erholung.
     */
    LEAD_IN(false),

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
 * @param gradePct Steigung am Anfang des Schritts in %; vor einem All-out ersetzt sie der Vorlauf durch die zum Gang passende
 * @param expectedW grobe Erwartung für Vorschau, Signalton und Startsteigung – nie ein Soll
 * @param cadenceRpm Trittfrequenz, bei der [expectedW] anliegen soll
 */
@Serializable
data class FreeLoad(val gradePct: Double, val expectedW: Int, val cadenceRpm: Int? = null)

/** Plausible FTP in Watt; gilt für Testergebnisse und für Werte aus Intervals.icu. */
val PLAUSIBLE_FTP_W: IntRange = 50..700
