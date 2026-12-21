package de.ergcockpit.core.dsp.robust

/**
 * Alle Parameter der robusten DFA-α1-Auswertung an einer Stelle. Die Werte stammen unverändert aus dem
 * Prototyp `robust_dfa.py` (Auftrag vom 20.12.2026); dort fest im Code stehende Zahlen sind hier benannt.
 * Am 21.12.2026 in beiden geändert: [rhythmBeatsMin] 2,5 → 2,0.
 * Laut Prototyp sind alle Schwellen Startwerte, die an eigenen Daten zu kalibrieren sind.
 */
data class RobustDfaConfig(
    // ---- 1. Artefakte (vereinfacht nach Lipponen & Tarvainen 2019)
    /** Fenster des lokalen Medians in Schlägen */
    val artifactMedianBeats: Int = 11,
    /** Fenster der laufenden Quartilsabweichung in Schlägen */
    val artifactQdBeats: Int = 91,
    /** Schwelle = max(k · Quartilsabweichung, minRel · lokaler Median) */
    val artifactK: Double = 5.2,
    val artifactMinRel: Double = 0.12,

    // ---- 2. Einbrüche (langsame RR-Auslenkung über 10–30 s)
    /** gleitender Mittelwert, der die Atemschwankung wegglättet */
    val transientSlowBeats: Int = 9,
    /** laufender Median als Basislinie (~70 s) */
    val transientBaseBeats: Int = 121,
    /** Fenster der MAD (~3 min), damit ein Ereignis seine eigene Schwelle nicht anhebt */
    val transientScaleBeats: Int = 301,
    val transientK: Double = 4.0,
    val transientMinMs: Double = 25.0,
    /** Rand um eine erkannte Episode in Schlägen */
    val transientMarginBeats: Int = 10,
    /** Faktor MAD → Standardabweichung bei Normalverteilung */
    val madToSigma: Double = 1.4826,

    // ---- 3. DFA
    val boxSizeMin: Int = 4,
    val boxSizeMax: Int = 16,
    /** weniger behaltene Boxen je Größe → kein Wert */
    val minBoxes: Int = 8,

    // ---- Atemdominanz
    /** gleitender Mittelwert, der vor der Spektralanalyse abgezogen wird */
    val rhythmDetrendBeats: Int = 15,
    /** untersuchtes Band in Zyklen je Schlag (Perioden 2–16 Schläge) */
    val rhythmBandLow: Double = 1.0 / 16.0,
    val rhythmBandHigh: Double = 0.5,
    /** halbe Breite um die Spitze in Zyklen je Schlag */
    val rhythmPeakHalfWidth: Double = 0.03,
    /** weniger Frequenzstützstellen im Band → kein Wert */
    val rhythmMinBins: Int = 5,

    // ---- Fensterauswertung
    val windowSeconds: Double = 120.0,
    val stepSeconds: Double = 5.0,
    /** weniger Schläge im Fenster → Fenster entfällt */
    val minBeatsPerWindow: Int = 100,
    /** darüber ungültig */
    val maxArtifactPct: Double = 5.0,
    /** darüber eingeschränkt */
    val warnArtifactPct: Double = 3.0,
    /** zu viele Schläge ausgeschlossen → ungültig */
    val maxExcludedPct: Double = 40.0,
    /** regelmäßige Schwingung bestimmt das Signal → eingeschränkt */
    val rhythmDominanceWarn: Double = 0.35,
    /**
     * App (nicht im Prototyp): ab dieser Dominanz sagt α1 nichts mehr über die Belastung und wird grau gezeigt.
     * In der Simulation macht eine Dominanz von 0,5 aus einem wahren α1 von 1,0 etwa 0,78, eine von 0,6 etwa 0,69.
     * Die Qualität bleibt „eingeschränkt“ (FIT-Feld unverändert).
     */
    val rhythmDominanceUnreliable: Double = 0.50,
    /**
     * Kleinste Periode, die sich mit einem Wert je Schlag abtasten lässt. Bis 21.12.2026 galt 2,5: schnelle Atmung
     * mit 2,4–2,5 Schlägen je Atemzug blieb unerkannt, solche Fenster galten zu Unrecht als „gut“.
     */
    val rhythmBeatsMin: Double = 2.0,
    val rhythmBeatsMax: Double = 8.0,
    /** log-log-Gerade weniger linear → eingeschränkt */
    val minR2: Double = 0.90,

    // ---- App (nicht im Prototyp): Zuordnung der Fenster zu den Sekundenwerten
    /**
     * So lange gilt ein Fensterwert für die folgenden Sekunden (Anzeige, Diagramm, FIT-Record); danach ohne
     * Wert, etwa bei Gurtausfall. Drei Fensterschritte, damit ein einzelnes fehlendes Fenster keine Lücke reißt.
     */
    val holdSeconds: Double = 15.0,
) {
    /**
     * Wie viele Folgeschläge ein Schlag braucht, bis alle zentrierten Fenster, die ihn betreffen, vollständig
     * sind (Artefakt-Median + Quartilsabweichung + Paarregel, dann Einbruch-Glättung, Basislinie und MAD).
     * Erst danach ist sein Wert endgültig und gleicht der Auswertung der ganzen Aufzeichnung.
     */
    val settleBeats: Int
        get() = artifactMedianBeats / 2 + artifactQdBeats / 2 + 1 +
            transientSlowBeats / 2 + transientBaseBeats / 2 + transientScaleBeats / 2
}

/** Qualität eines Fensters; [code] ist der Wert im FIT-Feld `Alpha1Quality`. */
enum class Alpha1Quality(val code: Int, val label: String) {
    INVALID(0, "ungültig"),
    LIMITED(1, "eingeschränkt"),
    GOOD(2, "gut"),
}

/** Gründe für die Qualitätsbewertung (Texte wie im Prototyp). */
sealed class QualityReason {
    abstract fun text(): String

    /** Kurzform für die Kachel (passt in eine Zeile) */
    open fun shortText(): String = text()

    data object TooManyExcluded : QualityReason() {
        override fun text() = "zu viele Artefakte/ausgeschlossene Schläge"
        override fun shortText() = "zu viele Artefakte"
    }

    /**
     * Nicht im Prototyp (der hier [TooManyExcluded] nennt): Das Fenster ist sauber, hat aber zu wenige Schläge für
     * [RobustDfaConfig.minBoxes] Boxen der größten Länge, also HF unter etwa 64 /min.
     */
    data object TooFewBeats : QualityReason() {
        override fun text() = "zu wenige Schläge im Fenster (HF zu niedrig)"
        override fun shortText() = "HF zu niedrig"
    }

    data object ArtifactsElevated : QualityReason() {
        override fun text() = "Artefaktanteil erhöht"
        override fun shortText() = "Artefakte erhöht"
    }

    /**
     * @param beatsPerCycle Periode der dominierenden Schwingung in Schlägen
     * @param unreliable die Schwingung ist so stark, dass α1 nichts mehr über die Belastung sagt
     *   ([RobustDfaConfig.rhythmDominanceUnreliable])
     */
    data class RhythmDominates(val beatsPerCycle: Double, val unreliable: Boolean = false) : QualityReason() {
        /** Periode mit einer Nachkommastelle, gerundet wie Python (`{:.1f}`: halbe Stelle zur geraden Ziffer) */
        val roundedBeats: String
            get() = java.math.BigDecimal(beatsPerCycle).setScale(1, java.math.RoundingMode.HALF_EVEN).toPlainString()

        override fun text() = "Atemrhythmus dominiert (~${roundedBeats.replace('.', ',')} Schläge/Zyklus)"
        override fun shortText() = "Atemrhythmus ~${roundedBeats.replace('.', ',')}"
    }

    data object NonlinearFit : QualityReason() {
        override fun text() = "log-log-Verlauf nicht linear"
        override fun shortText() = "nicht linear"
    }

    /** kein Mangel: zeigt nur an, dass ein HF-Einbruch aus dem Fenster genommen wurde */
    data object TransientExcluded : QualityReason() {
        override fun text() = "Einbruch ausgeschlossen"
        override fun shortText() = "Einbruch ausgeschl."
    }

    /** `false` nur für reine Hinweise ([TransientExcluded]) */
    val lowersQuality: Boolean get() = this != TransientExcluded
}
