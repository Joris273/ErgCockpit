package de.ergcockpit.core.dsp.robust

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** DFA α1 eines Fensters mit Güte der log-log-Geraden und Anteil der genutzten Boxen. */
data class DfaFit(val alpha1: Double, val r2: Double, val usedFraction: Double)

/** Periode (Schläge je Zyklus) und Dominanz (0–1) der stärksten regelmäßigen Schwingung. */
data class Rhythm(val beatsPerCycle: Double, val dominance: Double)

/**
 * Ergebnis eines Auswertefensters. Nach außen gehen nur [alpha1] und [quality] samt [reasons]; die übrigen
 * Größen dienen der Qualitätsbewertung und der Prüfung gegen den Prototyp.
 *
 * @param tEndS Fensterende als aufsummierte RR-Zeit seit dem ersten Schlag
 * @param lastBeat Index des letzten Schlags im Fenster
 * @param alpha1 robuster Wert oder `null`, wenn er nicht berechenbar ist
 */
data class AlphaWindow(
    val tEndS: Double,
    val lastBeat: Int,
    val alpha1: Double?,
    val quality: Alpha1Quality,
    val reasons: List<QualityReason>,
    val artifactPct: Double,
    val excludedPct: Double,
    val rhythm: Rhythm?,
    val r2: Double,
) {
    /** Wert für Anzeige und Export: bei „ungültig“ keiner */
    val exportedAlpha1: Double? get() = alpha1.takeIf { quality != Alpha1Quality.INVALID }

    /** der Atemrhythmus bestimmt das Signal; solche Fenster steuern nichts und zählen in keiner Schwellenschätzung */
    val rhythmDominates: Boolean get() = reasons.any { it is QualityReason.RhythmDominates }

    /** der Atemrhythmus ist so stark, dass α1 nichts über die Belastung sagt (graue Anzeige) */
    val rhythmUnreliable: Boolean get() = reasons.any { it is QualityReason.RhythmDominates && it.unreliable }
}

/** Auswertung einer ganzen Aufzeichnung. */
class RobustDfaResult(
    /** aufsummierte RR-Zeit am Ende jedes Schlags in s */
    val timesS: DoubleArray,
    val artifacts: BooleanArray,
    val transients: BooleanArray,
    val windows: List<AlphaWindow>,
)

/**
 * Robuste DFA-α1-Auswertung (Port von `robust_dfa.py`):
 * 1. Artefakte/Extraschläge über die Abweichung vom lokalen Median,
 * 2. kurze HF-Einbrüche über die langsame RR-Komponente,
 * 3. DFA α1 (Boxen 4–16, nicht überlappend, linear trendbereinigt) mit Box-Ausschluss statt Glättung,
 * dazu je Fenster die Atemdominanz und eine Qualitätsbewertung.
 *
 * Laufende Fenster sind zentriert und an den Rändern gekürzt wie im Prototyp. Jede Stufe kann ab einem
 * Startindex rechnen ([from]); Werte davor bleiben unverändert. So rechnet [RobustDfaStream] während der
 * Fahrt nur den Teil neu, den neue Schläge noch verändern können.
 */
object RobustDfa {

    // ------------------------------------------------------------------ Eingabe

    /** Gültiges RR-Intervall für die Auswertung (wie die `hrv`-Nachrichten der FIT-Datei). */
    fun isUsable(rrMs: Double): Boolean = rrMs.isFinite() && rrMs > 0.0 && rrMs < 65_000.0

    /**
     * Rundet auf ganze Millisekunden, wie die FIT-Datei RR speichert (Sekunden mit Skalierung 1000). So
     * liefert die Auswertung einer exportierten Datei dieselben Werte wie die App.
     */
    fun quantize(rrMs: Double): Double = Math.round(rrMs).toDouble()

    // ------------------------------------------------------------------ Hilfsfunktionen

    /** Zentrierter laufender Median über [win] Werte, gekürzte Ränder (`_rolling(x, win, np.median)`). */
    fun rollingMedian(x: DoubleArray, win: Int, out: DoubleArray, from: Int = 0, n: Int = x.size) =
        rollingSorted(x, win, out, from, n) { s, len -> median(s, len) }

    /** Zentrierte laufende Quartilsabweichung (Q3 − Q1) / 2 mit linearer Interpolation wie `np.percentile`. */
    fun rollingQd(x: DoubleArray, win: Int, out: DoubleArray, from: Int = 0, n: Int = x.size) =
        rollingSorted(x, win, out, from, n) { s, len -> (percentile(s, len, 75.0) - percentile(s, len, 25.0)) / 2.0 }

    private inline fun rollingSorted(x: DoubleArray, win: Int, out: DoubleArray, from: Int, n: Int, stat: (DoubleArray, Int) -> Double) {
        if (from >= n) return
        val h = win / 2
        val buf = DoubleArray(win + 1)
        var len = 0
        var lo = max(0, from - h)
        var hi = min(n - 1, from + h)
        for (k in lo..hi) len = insert(buf, len, x[k])
        out[from] = stat(buf, len)
        for (i in from + 1 until n) {
            val newLo = max(0, i - h)
            val newHi = min(n - 1, i + h)
            while (lo < newLo) { len = remove(buf, len, x[lo]); lo++ }
            while (hi < newHi) { hi++; len = insert(buf, len, x[hi]) }
            out[i] = stat(buf, len)
        }
    }

    private fun insert(buf: DoubleArray, len: Int, v: Double): Int {
        var pos = lowerBound(buf, len, v)
        System.arraycopy(buf, pos, buf, pos + 1, len - pos)
        buf[pos] = v
        return len + 1
    }

    private fun remove(buf: DoubleArray, len: Int, v: Double): Int {
        val pos = lowerBound(buf, len, v)
        System.arraycopy(buf, pos + 1, buf, pos, len - pos - 1)
        return len - 1
    }

    private fun lowerBound(buf: DoubleArray, len: Int, v: Double): Int {
        var a = 0
        var b = len
        while (a < b) {
            val m = (a + b) ushr 1
            if (buf[m] < v) a = m + 1 else b = m
        }
        return a
    }

    private fun median(s: DoubleArray, len: Int): Double {
        val mid = len / 2
        return if (len % 2 == 1) s[mid] else 0.5 * (s[mid - 1] + s[mid])
    }

    /** `np.percentile` (Methode „linear“) auf einem sortierten Feld. */
    private fun percentile(s: DoubleArray, len: Int, q: Double): Double {
        val pos = q / 100.0 * (len - 1)
        val lo = floor(pos).toInt()
        val hi = min(lo + 1, len - 1)
        val t = pos - lo
        val a = s[lo]
        val b = s[hi]
        // wie numpy._lerp: oberhalb der Mitte vom oberen Wert aus rechnen
        return if (t >= 0.5) b - (b - a) * (1.0 - t) else a + (b - a) * t
    }

    /** Zentrierter gleitender Mittelwert mit Randfortsetzung (`_moving_average`, `np.pad(mode="edge")`). */
    fun movingAverage(x: DoubleArray, win: Int, out: DoubleArray, from: Int = 0, size: Int = x.size) {
        val pad = win / 2
        for (i in max(0, from) until size) {
            var sum = 0.0
            for (j in 0 until win) {
                val k = (i - pad + j).coerceIn(0, size - 1)
                sum += x[k] / win
            }
            out[i] = sum
        }
    }

    // ------------------------------------------------------------------ 1. Artefakte

    /** Zwischenwerte der Artefakt-Erkennung, damit sie fortgeschrieben werden kann. */
    class ArtifactState(n: Int) {
        val median = DoubleArray(n)
        val deviation = DoubleArray(n)
        val qd = DoubleArray(n)
        val raw = BooleanArray(n)
        val marked = BooleanArray(n)

        /** Kopie mit größerer Kapazität (für den wachsenden Strom) */
        fun grown(capacity: Int) = ArtifactState(capacity).also {
            median.copyInto(it.median); deviation.copyInto(it.deviation); qd.copyInto(it.qd)
            raw.copyInto(it.raw); marked.copyInto(it.marked)
        }
    }

    /** Markiert Schläge, die stark vom lokalen Median abweichen; ein Extraschlag nimmt seinen langen Partner mit. */
    fun detectArtifacts(rr: DoubleArray, cfg: RobustDfaConfig = RobustDfaConfig()): BooleanArray {
        val st = ArtifactState(rr.size)
        detectArtifacts(rr, cfg, st, 0)
        return st.marked
    }

    /** Rechnet die Artefakt-Erkennung ab Index [from] neu; Werte davor müssen in [st] schon stehen. */
    fun detectArtifacts(rr: DoubleArray, cfg: RobustDfaConfig, st: ArtifactState, from: Int, n: Int = rr.size) {
        rollingMedian(rr, cfg.artifactMedianBeats, st.median, from, n)
        for (i in from until n) st.deviation[i] = rr[i] - st.median[i]
        val qdFrom = max(0, from - cfg.artifactQdBeats / 2)
        rollingQd(st.deviation, cfg.artifactQdBeats, st.qd, qdFrom, n)
        for (i in qdFrom until n) {
            val th = max(cfg.artifactK * st.qd[i], cfg.artifactMinRel * st.median[i])
            st.raw[i] = abs(st.deviation[i]) > th
        }
        // kurz-lang-Paar: der Partner wird mitmarkiert (Auswahl auf den unveränderten Markierungen)
        val markFrom = max(0, qdFrom - 1)
        for (i in markFrom until n) st.marked[i] = st.raw[i]
        for (i in markFrom until n - 1) {
            if (st.raw[i] && st.deviation[i] < 0 && st.deviation[i + 1] > 0) st.marked[i + 1] = true
        }
        if (markFrom > 0 && st.raw[markFrom - 1] && st.deviation[markFrom - 1] < 0 && st.deviation[markFrom] > 0) {
            st.marked[markFrom] = true
        }
    }

    /**
     * Ersetzt markierte Schläge durch lineare Interpolation über den Index (`np.interp`), ab [from].
     * @return erster neu geschriebener Index (≤ [from], damit angeschnittene Lücken ganz neu gefüllt werden)
     */
    fun interpolate(rr: DoubleArray, marked: BooleanArray, out: DoubleArray, from: Int = 0, n: Int = rr.size): Int {
        var start = max(0, from)
        // ab dem letzten unmarkierten Schlag vor [from] beginnen, damit Lücken vollständig neu gefüllt werden
        while (start > 0 && marked[start]) start--
        var prevGood = -1
        for (k in start - 1 downTo 0) if (!marked[k]) { prevGood = k; break }
        var i = start
        while (i < n) {
            if (!marked[i]) {
                out[i] = rr[i]
                prevGood = i
                i++
                continue
            }
            var next = i
            while (next < n && marked[next]) next++
            for (k in i until next) {
                out[k] = when {
                    prevGood < 0 && next >= n -> rr[k]
                    prevGood < 0 -> rr[next]
                    next >= n -> rr[prevGood]
                    else -> {
                        val t = (k - prevGood).toDouble() / (next - prevGood)
                        rr[prevGood] + t * (rr[next] - rr[prevGood])
                    }
                }
            }
            i = next
        }
        return start
    }

    // ------------------------------------------------------------------ 2. Einbrüche

    /** Zwischenwerte der Einbruch-Erkennung. */
    class TransientState(n: Int) {
        val slow = DoubleArray(n)
        val base = DoubleArray(n)
        val deviation = DoubleArray(n)
        val absDeviation = DoubleArray(n)
        val mad = DoubleArray(n)
        val threshold = DoubleArray(n)
        val mask = BooleanArray(n)

        /** Kopie mit größerer Kapazität (für den wachsenden Strom) */
        fun grown(capacity: Int) = TransientState(capacity).also {
            slow.copyInto(it.slow); base.copyInto(it.base); deviation.copyInto(it.deviation)
            absDeviation.copyInto(it.absDeviation); mad.copyInto(it.mad); threshold.copyInto(it.threshold)
            mask.copyInto(it.mask)
        }
    }

    /** Markiert Schläge in kurzen, kräftigen Auslenkungen der langsamen RR-Komponente. */
    fun detectTransients(rr: DoubleArray, cfg: RobustDfaConfig = RobustDfaConfig()): BooleanArray {
        val st = TransientState(rr.size)
        detectTransients(rr, cfg, st, 0)
        return st.mask
    }

    /** Rechnet die Einbruch-Erkennung ab Index [from] neu; die Episodenmaske wird immer ganz gebildet. */
    fun detectTransients(rr: DoubleArray, cfg: RobustDfaConfig, st: TransientState, from: Int, n: Int = rr.size) {
        val slowFrom = max(0, from - cfg.transientSlowBeats / 2)
        movingAverage(rr, cfg.transientSlowBeats, st.slow, slowFrom, n)
        val baseFrom = max(0, slowFrom - cfg.transientBaseBeats / 2)
        rollingMedian(st.slow, cfg.transientBaseBeats, st.base, baseFrom, n)
        for (i in baseFrom until n) {
            st.deviation[i] = st.slow[i] - st.base[i]
            st.absDeviation[i] = abs(st.deviation[i])
        }
        val madFrom = max(0, baseFrom - cfg.transientScaleBeats / 2)
        rollingMedian(st.absDeviation, cfg.transientScaleBeats, st.mad, madFrom, n)
        for (i in madFrom until n) st.threshold[i] = max(cfg.transientK * (st.mad[i] * cfg.madToSigma), cfg.transientMinMs)
        buildMask(st, cfg.transientMarginBeats, n)
    }

    private fun buildMask(st: TransientState, margin: Int, n: Int) {
        java.util.Arrays.fill(st.mask, 0, n, false)
        val dev = st.deviation
        val th = st.threshold
        for (i in 0 until n) {
            if (abs(dev[i]) <= th[i] || st.mask[i]) continue
            var a = i
            while (a > 0 && abs(dev[a - 1]) > th[a - 1] / 2) a--
            var b = i
            while (b < n - 1 && abs(dev[b + 1]) > th[b + 1] / 2) b++
            for (k in max(0, a - margin)..min(n - 1, b + margin)) st.mask[k] = true
        }
    }

    // ------------------------------------------------------------------ 3. DFA

    /** DFA α1 mit Box-Ausschluss: Boxen mit einem markierten Schlag gehen nicht in F(n) ein. */
    fun dfaAlpha1(rr: DoubleArray, exclude: BooleanArray?, cfg: RobustDfaConfig = RobustDfaConfig()): DfaFit {
        val size = rr.size
        var mean = 0.0
        var count = 0
        for (i in 0 until size) if (exclude == null || !exclude[i]) { mean += rr[i]; count++ }
        mean /= count
        val y = DoubleArray(size)
        var acc = 0.0
        for (i in 0 until size) { acc += rr[i] - mean; y[i] = acc }

        val sizes = cfg.boxSizeMin..cfg.boxSizeMax
        val logN = DoubleArray(sizes.count())
        val logF = DoubleArray(sizes.count())
        var used = 0
        var total = 0
        for ((idx, n) in sizes.withIndex()) {
            val boxes = size / n
            total += boxes
            var kept = 0
            var ssr = 0.0
            for (b in 0 until boxes) {
                val start = b * n
                if (exclude != null && (start until start + n).any { exclude[it] }) continue
                kept++
                ssr += residualSumOfSquares(y, start, n)
            }
            used += kept
            if (kept < cfg.minBoxes) return DfaFit(Double.NaN, Double.NaN, used.toDouble() / max(total, 1))
            logN[idx] = ln(n.toDouble())
            logF[idx] = ln(sqrt(ssr / (kept.toDouble() * n)))
        }
        val (slope, intercept) = lineFit(logN, logF)
        val my = logF.average()
        var ssRes = 0.0
        var ssTot = 0.0
        for (i in logN.indices) {
            val r = logF[i] - (slope * logN[i] + intercept)
            ssRes += r * r
            ssTot += (logF[i] - my) * (logF[i] - my)
        }
        return DfaFit(slope, 1.0 - ssRes / ssTot, used.toDouble() / total)
    }

    private fun residualSumOfSquares(y: DoubleArray, start: Int, n: Int): Double {
        var sumX = 0.0
        var sumY = 0.0
        var sumXY = 0.0
        var sumXX = 0.0
        for (i in 0 until n) {
            val v = y[start + i]
            sumX += i
            sumY += v
            sumXY += i * v
            sumXX += i.toDouble() * i
        }
        val b = (n * sumXY - sumX * sumY) / (n * sumXX - sumX * sumX)
        val a = (sumY - b * sumX) / n
        var ssr = 0.0
        for (i in 0 until n) {
            val r = y[start + i] - (a + b * i)
            ssr += r * r
        }
        return ssr
    }

    /** Ausgleichsgerade y = slope · x + intercept (`np.polyfit(x, y, 1)`). */
    private fun lineFit(x: DoubleArray, y: DoubleArray): Pair<Double, Double> {
        val mx = x.average()
        val my = y.average()
        var sxy = 0.0
        var sxx = 0.0
        for (i in x.indices) {
            sxy += (x[i] - mx) * (y[i] - my)
            sxx += (x[i] - mx) * (x[i] - mx)
        }
        val slope = sxy / sxx
        return slope to (my - slope * mx)
    }

    // ------------------------------------------------------------------ Atemdominanz

    /** Stärkste regelmäßige Schwingung im Bereich der DFA-Boxen; `null`, wenn das Band zu schmal ist. */
    fun rhythmMetrics(rr: DoubleArray, exclude: BooleanArray?, cfg: RobustDfaConfig = RobustDfaConfig()): Rhythm? {
        val n = rr.size
        val ma = DoubleArray(n)
        movingAverage(rr, cfg.rhythmDetrendBeats, ma)
        val x = DoubleArray(n) { if (exclude != null && exclude[it]) 0.0 else rr[it] - ma[it] }
        val mean = x.average()
        for (i in 0 until n) x[i] -= mean
        if (n > 1) for (i in 0 until n) x[i] *= 0.5 - 0.5 * cos(2.0 * PI * i / (n - 1))

        val step = 1.0 / n
        var bins = 0
        var peakPower = -1.0
        var peakFreq = Double.NaN
        val power = DoubleArray(n / 2 + 1)
        for (k in 0..n / 2) {
            val f = k * step
            if (f < cfg.rhythmBandLow || f > cfg.rhythmBandHigh) continue
            // DFT-Koeffizient über eine Drehrekursion (statt cos/sin je Schlag); Rundungsfehler ~n·1e-16
            var re = 0.0
            var im = 0.0
            val w = 2.0 * PI * k / n
            val cw = cos(w)
            val sw = sin(w)
            var c = 1.0
            var s = 0.0
            for (j in 0 until n) {
                re += x[j] * c
                im -= x[j] * s
                val cNext = c * cw - s * sw
                s = s * cw + c * sw
                c = cNext
            }
            power[k] = re * re + im * im
            bins++
            if (power[k] > peakPower) { peakPower = power[k]; peakFreq = f }
        }
        if (bins < cfg.rhythmMinBins) return null
        var near = 0.0
        var band = 0.0
        for (k in 0..n / 2) {
            val f = k * step
            if (f < cfg.rhythmBandLow || f > cfg.rhythmBandHigh) continue
            band += power[k]
            if (abs(f - peakFreq) <= cfg.rhythmPeakHalfWidth) near += power[k]
        }
        return Rhythm(1.0 / peakFreq, near / band)
    }

    // ------------------------------------------------------------------ Fensterauswertung

    /** Bewertet ein Fenster aus den Schlägen [from]..[to] (einschließlich). */
    fun evaluateWindow(
        tEndS: Double,
        rrInterpolated: DoubleArray,
        artifacts: BooleanArray,
        transients: BooleanArray?,
        from: Int,
        to: Int,
        cfg: RobustDfaConfig,
    ): AlphaWindow {
        val len = to - from + 1
        val rr = rrInterpolated.copyOfRange(from, to + 1)
        val excl = BooleanArray(len) { artifacts[from + it] || (transients?.get(from + it) ?: false) }
        val fit = dfaAlpha1(rr, excl, cfg)
        val artPct = 100.0 * (from..to).count { artifacts[it] } / len
        val exPct = 100.0 * excl.count { it } / len
        val rhythm = rhythmMetrics(rr, excl, cfg)
        val reasons = ArrayList<QualityReason>()
        var quality = Alpha1Quality.GOOD
        if (artPct > cfg.maxArtifactPct || exPct > cfg.maxExcludedPct || fit.alpha1.isNaN()) {
            quality = Alpha1Quality.INVALID
            // Ohne Ausschlüsse fehlt der Wert, weil das Fenster zu wenige Schläge für die größte Box hat
            // (unter etwa 64 /min). Der Prototyp nennt auch dann „zu viele Artefakte“; Bewertung und Wert bleiben
            // gleich, nur der Grund stimmt (Befund M5).
            reasons += if (exPct == 0.0 && fit.alpha1.isNaN()) QualityReason.TooFewBeats else QualityReason.TooManyExcluded
        } else {
            if (artPct > cfg.warnArtifactPct) {
                quality = Alpha1Quality.LIMITED
                reasons += QualityReason.ArtifactsElevated
            }
            if (rhythm != null && rhythm.dominance > cfg.rhythmDominanceWarn &&
                rhythm.beatsPerCycle >= cfg.rhythmBeatsMin && rhythm.beatsPerCycle <= cfg.rhythmBeatsMax
            ) {
                quality = Alpha1Quality.LIMITED
                reasons += QualityReason.RhythmDominates(rhythm.beatsPerCycle, rhythm.dominance >= cfg.rhythmDominanceUnreliable)
            }
            if (fit.r2 < cfg.minR2) {
                quality = Alpha1Quality.LIMITED
                reasons += QualityReason.NonlinearFit
            }
            if (transients != null && (from..to).any { transients[it] }) reasons += QualityReason.TransientExcluded
        }
        return AlphaWindow(tEndS, to, fit.alpha1.takeIf { it.isFinite() }, quality, reasons, artPct, exPct, rhythm, fit.r2)
    }

    /** Aufsummierte RR-Zeit am Ende jedes Schlags in s (`np.cumsum(rr) / 1000`). */
    fun cumulativeSeconds(rr: DoubleArray): DoubleArray {
        val t = DoubleArray(rr.size)
        var acc = 0.0
        for (i in rr.indices) { acc += rr[i]; t[i] = acc / 1000.0 }
        return t
    }

    /** Index des letzten Schlags mit t ≤ [value] (−1, wenn keiner). */
    internal fun lastAtOrBefore(t: DoubleArray, value: Double, count: Int = t.size): Int {
        var a = 0
        var b = count
        while (a < b) {
            val m = (a + b) ushr 1
            if (t[m] <= value) a = m + 1 else b = m
        }
        return a - 1
    }

    /** Komplette Auswertung einer Aufzeichnung (`analyse` im Prototyp). [rrMs] fortlaufend, ohne Lücken. */
    fun analyse(rrMs: DoubleArray, cfg: RobustDfaConfig = RobustDfaConfig()): RobustDfaResult {
        val n = rrMs.size
        val t = cumulativeSeconds(rrMs)
        val art = ArtifactState(n).also { detectArtifacts(rrMs, cfg, it, 0) }
        val rrI = DoubleArray(n)
        interpolate(rrMs, art.marked, rrI)
        val trans = TransientState(n).also { detectTransients(rrI, cfg, it, 0) }
        val windows = ArrayList<AlphaWindow>()
        if (n > 0) {
            var i = 0
            while (true) {
                val te = cfg.windowSeconds + i * cfg.stepSeconds
                if (te >= t[n - 1] + 1e-9) break
                window(t, rrI, art.marked, trans.mask, te, n, cfg)?.let { windows += it }
                i++
            }
        }
        return RobustDfaResult(t, art.marked, trans.mask, windows)
    }

    /** Fenster (te − Länge, te] über die ersten [count] Schläge oder `null` bei zu wenig Schlägen. */
    internal fun window(
        t: DoubleArray, rrI: DoubleArray, artifacts: BooleanArray, transients: BooleanArray?,
        te: Double, count: Int, cfg: RobustDfaConfig,
    ): AlphaWindow? {
        val last = lastAtOrBefore(t, te, count)
        val first = lastAtOrBefore(t, te - cfg.windowSeconds, count) + 1
        if (last < 0 || last - first + 1 < cfg.minBeatsPerWindow) return null
        return evaluateWindow(te, rrI, artifacts, transients, first, last, cfg)
    }
}
