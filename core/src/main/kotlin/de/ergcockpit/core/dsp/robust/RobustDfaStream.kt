package de.ergcockpit.core.dsp.robust

import kotlin.math.abs
import kotlin.math.max

/** Fensterergebnis mit der Wanduhrzeit seines letzten Schlags. */
data class TimedAlphaWindow(val wallEndMs: Long, val window: AlphaWindow)

/**
 * Laufende robuste DFA-α1-Auswertung während der Fahrt, zweistufig:
 *
 * - **vorläufig** ([provisional]): für jedes neue Fensterende sofort berechnet, kausal, mit Ausschluss der
 *   Artefakte und der bis jetzt erkannten Einbrüche (am Ende der Reihe noch unvollständig, weil die
 *   Einbruch-Erkennung Folgeschläge braucht). Dient der Kachel und dem DFA-Wächter.
 * - **final** ([finals]): sobald genügend Folgeschläge da sind, dass sich keine Zwischengröße im Fenster
 *   mehr ändern kann. Dann ist das Fenster bitgleich mit [RobustDfa.analyse] über die ganze Aufzeichnung.
 *
 * Neue Schläge rechnen nur den Teil neu, den sie über die zentrierten Fenster noch erreichen.
 * Nach dem letzten Schlag schließt [finish] alle offenen Fenster wie die Gesamtauswertung ab.
 *
 * Nicht threadsicher; alle Aufrufe aus einem Thread.
 */
class RobustDfaStream(val cfg: RobustDfaConfig = RobustDfaConfig(), initialCapacity: Int = 4096) {

    private var capacity = max(initialCapacity, 16)
    private var rr = DoubleArray(capacity)
    private var t = DoubleArray(capacity)
    private var wall = LongArray(capacity)
    private var rrI = DoubleArray(capacity)
    private var art = RobustDfa.ArtifactState(capacity)
    private var trans = RobustDfa.TransientState(capacity)
    private var accMs = 0.0

    /** Zahl der aufgenommenen Schläge */
    var size: Int = 0
        private set

    /** Schläge, die schon in alle Zwischengrößen eingerechnet sind */
    private var processed = 0

    /** nächstes Fenster (Index i von te = Länge + i·Schritt) ohne vorläufigen Wert */
    private var nextProvisional = 0

    /** nächstes noch nicht finale Fenster */
    private var nextFinal = 0

    private val _finals = ArrayList<TimedAlphaWindow>()
    private val _pending = ArrayList<Pair<Int, TimedAlphaWindow>>()

    /** alle finalen Fenster in zeitlicher Folge */
    val finals: List<TimedAlphaWindow> get() = _finals

    /** vorläufige Fenster, die noch nicht final sind (für den gedimmten Ausläufer im Diagramm) */
    val pending: List<TimedAlphaWindow> get() = _pending.map { it.second }

    /** jüngstes vorläufiges Fenster oder `null` */
    var provisional: TimedAlphaWindow? = null
        private set

    /**
     * Nimmt einen Schlag auf. Unbrauchbare Intervalle (siehe [RobustDfa.isUsable]) werden verworfen,
     * alle anderen auf ganze Millisekunden gerundet wie in der FIT-Datei.
     *
     * @return `true`, wenn der Schlag aufgenommen wurde
     */
    fun add(rrMs: Double, wallMs: Long): Boolean {
        if (!RobustDfa.isUsable(rrMs)) return false
        if (size == capacity) grow()
        val q = RobustDfa.quantize(rrMs)
        rr[size] = q
        accMs += q
        t[size] = accMs / 1000.0
        wall[size] = wallMs
        size++
        return true
    }

    /**
     * Schreibt die Zwischengrößen fort, berechnet vorläufige Werte für neue Fensterenden und schließt
     * Fenster ab, die sich nicht mehr ändern können.
     *
     * @return die dabei final gewordenen Fenster
     */
    fun update(): List<TimedAlphaWindow> {
        if (size == 0) return emptyList()
        refresh()
        provisionals()
        return finalize(lastStable())
    }

    /** Schließt alle offenen Fenster ab (Fahrtende); danach gleicht [finals] der Gesamtauswertung. */
    fun finish(): List<TimedAlphaWindow> {
        if (size == 0) return emptyList()
        refresh()
        return finalize(Int.MAX_VALUE)
    }

    /**
     * Einbrüche und Extraschläge nach aktuellem Stand (am Ende noch vorläufig) für die Diagramm-Markierung.
     * Rechnet die Zwischengrößen nach, falls seit [update] Schläge dazugekommen sind.
     */
    fun marks(): AlphaMarks {
        if (size == 0) return AlphaMarks.EMPTY
        refresh()
        return AlphaMarks.of(art.marked, trans.mask, wall, rr, size)
    }

    // ------------------------------------------------------------------ intern

    private fun refresh() {
        if (processed == size) return
        val n = size
        val artFrom = max(0, processed - cfg.artifactMedianBeats / 2)
        RobustDfa.detectArtifacts(rr, cfg, art, artFrom, n)
        // Markierungen können sich ab hier ändern (Median-, QD-Reichweite und kurz-lang-Paar)
        val markFrom = max(0, artFrom - cfg.artifactQdBeats / 2 - 1)
        val interpFrom = RobustDfa.interpolate(rr, art.marked, rrI, markFrom, n)
        RobustDfa.detectTransients(rrI, cfg, trans, interpFrom, n)
        processed = n
    }

    private fun windowEnd(i: Int): Double = cfg.windowSeconds + i * cfg.stepSeconds

    private fun exists(i: Int): Boolean = windowEnd(i) < t[size - 1] + 1e-9

    private fun provisionals() {
        while (exists(nextProvisional)) {
            val i = nextProvisional++
            if (i < nextFinal) continue
            // Mit der Einbruchmaske nach aktuellem Stand: Ohne sie lag der Live-Wert nach einem HF-Einbruch zwei
            // Minuten lang um 0,3–0,8 über dem finalen Wert (Befund K1). Am Ende der Reihe ist die Maske noch
            // vorläufig; endgültig wird das Fenster erst in [finalize].
            val w = RobustDfa.window(t, rrI, art.marked, trans.mask, windowEnd(i), size, cfg) ?: continue
            val timed = TimedAlphaWindow(wall[w.lastBeat], w)
            _pending += i to timed
            provisional = timed
        }
    }

    /**
     * Letzter Index, bis zu dem die Einbruch-Abweichung und ihre Schwelle endgültig sind, oder −1.
     *
     * Artefaktmarken sind endgültig, solange Median-, QD-Fenster und Paarregel vollständig in den
     * vorhandenen Schlägen liegen. Die Interpolation ist es bis zum letzten unmarkierten dieser Schläge,
     * die langsame Komponente, ihre Basis und die Schwelle je eine halbe Fensterlänge davor.
     */
    private fun lastStable(): Int {
        val markFinal = size - 1 - (cfg.artifactMedianBeats / 2 + cfg.artifactQdBeats / 2 + 1)
        var unmarked = markFinal
        while (unmarked >= 0 && art.marked[unmarked]) unmarked--
        if (unmarked < 0) return -1
        return unmarked - cfg.transientSlowBeats / 2 - cfg.transientBaseBeats / 2 - cfg.transientScaleBeats / 2
    }

    /**
     * Ein Fenster mit letztem Schlag L ist final, wenn es einen endgültigen Ruhepunkt j ≥ L + Rand gibt
     * (|Abweichung| ≤ halbe Schwelle): Keine spätere Einbruch-Episode kann sich über j zurück ausdehnen,
     * keine frühere über j hinaus, also ändert sich die Einbruchmaske bis j − Rand nicht mehr.
     */
    private fun finalize(stable: Int): List<TimedAlphaWindow> {
        val out = ArrayList<TimedAlphaWindow>()
        val all = stable == Int.MAX_VALUE
        var searchFrom = 0
        while (exists(nextFinal)) {
            val i = nextFinal
            val te = windowEnd(i)
            val last = RobustDfa.lastAtOrBefore(t, te, size)
            if (!all && last >= 0) {
                val from = max(searchFrom, last + cfg.transientMarginBeats)
                var j = from
                while (j <= stable && abs(trans.deviation[j]) > trans.threshold[j] / 2) j++
                if (j > stable) break
                searchFrom = from
            }
            nextFinal++
            while (_pending.isNotEmpty() && _pending[0].first <= i) _pending.removeAt(0)
            val w = RobustDfa.window(t, rrI, art.marked, trans.mask, te, size, cfg) ?: continue
            val timed = TimedAlphaWindow(wall[w.lastBeat], w)
            _finals += timed
            out += timed
        }
        if (nextProvisional < nextFinal) nextProvisional = nextFinal
        return out
    }

    private fun grow() {
        val cap = capacity * 2
        rr = rr.copyOf(cap)
        t = t.copyOf(cap)
        wall = wall.copyOf(cap)
        rrI = rrI.copyOf(cap)
        art = art.grown(cap)
        trans = trans.grown(cap)
        capacity = cap
    }
}
