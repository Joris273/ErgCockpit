package de.ergcockpit.core.engine

import de.ergcockpit.core.dsp.RrBeat
import de.ergcockpit.core.dsp.robust.AlphaWindow
import de.ergcockpit.core.dsp.robust.RobustDfa
import de.ergcockpit.core.dsp.robust.RobustDfaConfig
import de.ergcockpit.core.dsp.robust.TimedAlphaWindow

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

    /** Alle Fenster der Fahrt mit der Wanduhrzeit ihres letzten Schlags. */
    fun windows(beats: List<RrBeat>, samples: List<RideSample>, cfg: RobustDfaConfig = RobustDfaConfig()): List<TimedAlphaWindow> {
        val seq = fitBeats(beats, samples)
        val rr = DoubleArray(seq.size) { RobustDfa.quantize(seq[it].rrMs) }
        return RobustDfa.analyse(rr, cfg).windows.map { TimedAlphaWindow(seq[it.lastBeat].timeMs, it) }
    }

    /** Sekundenwerte mit den finalen α1-Werten und ihrer Qualität (ersetzt alle bisherigen). */
    fun apply(samples: List<RideSample>, beats: List<RrBeat>, cfg: RobustDfaConfig = RobustDfaConfig()): List<RideSample> {
        val lookup = WindowLookup(windows(beats, samples, cfg), cfg)
        return samples.map { s -> lookup.at(s.timeMs).let { w -> s.copy(alpha1 = w?.exportedAlpha1, alpha1Quality = w?.quality) } }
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
