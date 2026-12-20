package de.ergcockpit.core.dsp.robust

import de.ergcockpit.core.fit.FitRrReader
import java.io.File
import java.util.Locale
import kotlin.system.exitProcess

/**
 * Kommandozeile: wertet die `hrv`-Nachrichten einer FIT-Datei mit demselben Code aus wie die App und
 * schreibt eine CSV (Semikolon, ein Fenster je Zeile).
 *
 * Aufruf über Gradle: `gradlew :core:robustDfa -Pfit=<datei.fit> [-Pcsv=<ausgabe.csv>]`
 */
object RobustDfaCli {

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.isEmpty()) {
            System.err.println("Aufruf: robustDfa <datei.fit> [ausgabe.csv]")
            exitProcess(2)
        }
        val fit = File(args[0])
        val out = File(args.getOrNull(1) ?: (fit.path.substringBeforeLast('.') + "_dfa.csv"))
        val rr = FitRrReader.read(fit).filter(RobustDfa::isUsable).map(RobustDfa::quantize).toDoubleArray()
        val result = RobustDfa.analyse(rr)
        out.writeText(csv(result.windows), Charsets.UTF_8)
        println("${rr.size} Schläge, ${result.windows.size} Fenster -> $out")
    }

    /** CSV wie der Prototyp, aber mit nur einem α1 (leer, wenn nicht berechenbar). */
    fun csv(windows: List<AlphaWindow>): String = buildString {
        append("t_end_s;a1;qualitaet;artefakte_pct;ausgeschlossen_pct;rhythmus_schlaege;rhythmus_dominanz;fit_r2;gruende\n")
        for (w in windows) {
            val cells = listOf(
                "%.0f".format(Locale.US, w.tEndS),
                w.alpha1?.let { "%.3f".format(Locale.US, it) } ?: "",
                w.quality.label,
                "%.1f".format(Locale.US, w.artifactPct),
                "%.1f".format(Locale.US, w.excludedPct),
                w.rhythm?.let { "%.2f".format(Locale.US, it.beatsPerCycle) } ?: "",
                w.rhythm?.let { "%.2f".format(Locale.US, it.dominance) } ?: "",
                if (w.r2.isFinite()) "%.3f".format(Locale.US, w.r2) else "",
                w.reasons.joinToString(" | ") { it.text() },
            )
            append(cells.joinToString(";")).append('\n')
        }
    }
}
