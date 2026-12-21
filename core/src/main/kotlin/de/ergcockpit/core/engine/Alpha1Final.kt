package de.ergcockpit.core.engine

import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.AlphaMarks
import de.ergcockpit.core.dsp.robust.AlphaWindow
import de.ergcockpit.core.dsp.robust.RobustDfa
import de.ergcockpit.core.dsp.robust.RobustDfaConfig
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow
import de.ergcockpit.core.metrics.DfaPoint

/**
 * Finale α1-Werte einer Fahrt aus ihren gespeicherten Schlägen. Die Schlagfolge ist genau die der
 * `hrv`-Nachrichten in der FIT-Datei; die Auswertung der Datei (Kommandozeile `:core:robustDfa`) liefert
 * daher dieselben Fenster wie die App.
 */
object Alpha1Final {

    /** Schläge so, wie [de.ergcockpit.core.fit.FitExporter] sie schreibt: zeitlich sortiert, bis zum letzten Sample, gültig. */
    fun fitBeats(beats: List<RrBeat>, samples: List<RideSample>): List<RrBeat> {
        val lastMs = samples.lastOrNull()?.timeMs ?: return emptyList()
        return beats.sortedBy { it.timeMs }.filter { it.timeMs <= lastMs && RobustDfa.isUsable(it.rrMs) }
    }

    /** Fenster und Markierungen einer Fahrt. */
    class Analysis(val windows: List<TimedAlphaWindow>, val marks: AlphaMarks)

    /** Vollständige Auswertung: Fenster mit der Wanduhrzeit ihres letzten Schlags, dazu Einbrüche und Extraschläge. */
    fun analysis(beats: List<RrBeat>, samples: List<RideSample>, cfg: RobustDfaConfig = RobustDfaConfig()): Analysis {
        val seq = fitBeats(beats, samples)
        val rr = DoubleArray(seq.size) { RobustDfa.quantize(seq[it].rrMs) }
        val wall = LongArray(seq.size) { seq[it].timeMs }
        val res = RobustDfa.analyse(rr, cfg)
        return Analysis(
            res.windows.map { TimedAlphaWindow(wall[it.lastBeat], it) },
            AlphaMarks.of(res.artifacts, res.transients, wall, rr),
        )
    }

    /** Alle Fenster der Fahrt mit der Wanduhrzeit ihres letzten Schlags. */
    fun windows(beats: List<RrBeat>, samples: List<RideSample>, cfg: RobustDfaConfig = RobustDfaConfig()): List<TimedAlphaWindow> =
        analysis(beats, samples, cfg).windows

    /** Sekundenwerte mit den finalen α1-Werten und ihrer Qualität (ersetzt alle bisherigen). */
    fun apply(samples: List<RideSample>, beats: List<RrBeat>, cfg: RobustDfaConfig = RobustDfaConfig()): List<RideSample> {
        val lookup = WindowLookup(windows(beats, samples, cfg), cfg)
        return samples.map { s -> lookup.at(s.timeMs).let { w -> s.copy(alpha1 = w?.exportedAlpha1, alpha1Quality = w?.quality) } }
    }

    /**
     * `true` für eine Fahrt aus der Zeit vor der robusten Auswertung (vor dem 20.12.2026): sie hat α1-Werte,
     * aber nirgends eine Qualität. Die robuste Auswertung schreibt zu jedem α1 eine Qualität; solche Fahrten
     * werden aus ihren Schlägen neu gerechnet ([apply]).
     */
    fun isLegacy(samples: List<RideSample>, beats: List<RrBeat>): Boolean =
        beats.isNotEmpty() && samples.any { it.alpha1 != null } && samples.none { it.alpha1Quality != null }
}

/**
 * Fenster je Sekunde einer Fahrt, aufbereitet für Schwellenschätzung und Anzeige der Analyse.
 *
 * @param windows finale Fenster aus [Alpha1Final.analysis]
 */
class AlphaSeconds(private val samples: List<RideSample>, windows: List<TimedAlphaWindow>, cfg: RobustDfaConfig = RobustDfaConfig()) {

    private val perSecond: List<AlphaWindow?> = WindowLookup(windows, cfg).let { lookup -> samples.map { lookup.at(it.timeMs) } }

    /** Punkte für die Schwellenschätzung (30-s-Mittel) ohne Sekunden, in denen der Atemrhythmus dominiert */
    val points: List<DfaPoint>

    /** Abschnitte von 30 s, die nur wegen des Atemrhythmus herausfallen */
    val rhythmSkipped: Int

    init {
        val out = ArrayList<DfaPoint>()
        var skipped = 0
        var from = 0
        while (from + POINT_S <= samples.size) {
            val valid = (from until from + POINT_S).filter {
                perSecond[it]?.exportedAlpha1 != null && samples[it].heartRate != null && samples[it].powerW != null
            }
            val usable = valid.filterNot { perSecond[it]!!.rhythmDominates }
            if (usable.size >= MIN_VALID_S) {
                out += DfaPoint(
                    hr = usable.map { samples[it].heartRate!!.toDouble() }.average(),
                    powerW = usable.map { samples[it].powerW!!.toDouble() }.average(),
                    alpha1 = usable.map { perSecond[it]!!.exportedAlpha1!! }.average(),
                )
            } else if (valid.size >= MIN_VALID_S) {
                skipped++
            }
            from += POINT_S
        }
        points = out
        rhythmSkipped = skipped
    }

    /**
     * `true`, wenn in mindestens der Hälfte der Sekunden mit α1 der Atemrhythmus so stark ist, dass der Mittelwert
     * des Bereichs nichts über die Belastung sagt.
     */
    fun unreliable(from: Int = 0, to: Int = samples.size): Boolean {
        val valid = perSecond.subList(from.coerceIn(0, perSecond.size), to.coerceIn(from.coerceIn(0, perSecond.size), perSecond.size))
            .filter { it?.exportedAlpha1 != null }
        return valid.isNotEmpty() && valid.count { it!!.rhythmUnreliable } * 2 >= valid.size
    }

    private companion object {
        const val POINT_S = 30
        const val MIN_VALID_S = 20
    }
}

/**
 * Ordnet Zeitpunkten in aufsteigender Folge das jüngste Fenster zu, das bis dahin geendet hat, solange es
 * nicht älter als [RobustDfaConfig.holdSeconds] ist. Die Fensterliste darf zwischen den Aufrufen wachsen.
 */
class WindowLookup(private val windows: List<TimedAlphaWindow>, cfg: RobustDfaConfig) {
    private val holdMs = (cfg.holdSeconds * 1000).toLong()
    private var k = -1

    fun at(timeMs: Long): AlphaWindow? {
        while (k + 1 < windows.size && windows[k + 1].wallEndMs <= timeMs) k++
        if (k < 0) return null
        val w = windows[k]
        return w.window.takeIf { timeMs - w.wallEndMs <= holdMs }
    }
}
