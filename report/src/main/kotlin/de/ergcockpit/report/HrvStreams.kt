package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py

/*
 * HRV-Streams: DFA α1 und Atemfrequenz (Python: `summarize_hrv_streams` und Umgebung in
 * `intervals_analysis.py`). Intervals.icu berechnet beides nicht selbst: DFA α1 kommt aus dem
 * FIT-Entwicklerfeld „Alpha1“, die Atemfrequenz aus dem Aufzeichnungsgerät. Welche Streams eine
 * Einheit hat, steht in `stream_types`. Summen laufen wie in Python von links nach rechts, damit
 * die Ergebnisse bitgleich sind.
 */

val HRV_STREAM_TYPES = listOf("dfa_a1", "respiration")
const val HRV_STREAM_REQUEST = "dfa_a1,respiration,heartrate,watts"
const val DFA_HRVT1 = 0.75
const val DFA_HRVT2 = 0.5
const val HRV_MIN_SAMPLES = 60
const val HRVT1_MIN_SAMPLES = 300

// Eine Schwelle lässt sich nur aus einer Einheit schätzen, die die Intensität deutlich verändert (Stufen/Rampe):
// Spanne P10–P90 der x-Werte und ein klarer Abfall von α1 (Python HRVT1_MIN_SPAN_HR/_W, HRVT1_MAX_R).
const val HRVT1_MIN_SPAN_HR = 15.0
const val HRVT1_MIN_SPAN_W = 40.0
const val HRVT1_MAX_R = -0.5

/** True, wenn die Einheit laut `stream_types` DFA α1 oder Atemfrequenz hat. */
fun wantsHrvStreams(activity: Map<String, Any?>?): Boolean {
    val types = activity?.get("stream_types") as? List<*> ?: return false
    return HRV_STREAM_TYPES.any { it in types }
}

/**
 * x-Wert (HF oder Watt), bei dem die Regressionsgerade α1 = a + b·x die 0,75 schneidet; `null` ohne
 * genug Paare, ohne Überstreichen der Schwelle, bei zu geringer Intensitätsspanne (P10–P90 < [minSpan], etwa
 * eine gleichmässige Erholungsfahrt), ohne klaren Abfall (Korrelation > [HRVT1_MAX_R]), bei nicht fallender
 * Gerade oder ausserhalb der Messwerte.
 */
internal fun hrvt1Estimate(alphas: List<Double?>, xs: List<Any?>, lower: Double, minSpan: Double): Long? {
    val px = ArrayList<Double>()
    val py = ArrayList<Double>()
    for (i in 0 until minOf(alphas.size, xs.size)) {
        val a = alphas[i] ?: continue
        val x = Py.num(xs[i]) ?: continue
        if (x > lower) {
            px.add(x)
            py.add(a)
        }
    }
    if (px.size < HRVT1_MIN_SAMPLES) return null
    if (!(py.min() < DFA_HRVT1 && DFA_HRVT1 < py.max())) return null
    val n = px.size
    val sorted = px.sorted()
    if (sorted[(0.9 * (n - 1)).toInt()] - sorted[(0.1 * (n - 1)).toInt()] < minSpan) return null
    var sumX = 0.0
    for (x in px) sumX += x
    var sumY = 0.0
    for (y in py) sumY += y
    val meanX = sumX / n
    val meanY = sumY / n
    var sxx = 0.0
    var sxy = 0.0
    for (i in 0 until n) sxx += (px[i] - meanX) * (px[i] - meanX)
    for (i in 0 until n) sxy += (px[i] - meanX) * (py[i] - meanY)
    var syy = 0.0
    for (y in py) syy += (y - meanY) * (y - meanY)
    if (sxx <= 0 || syy <= 0) return null
    if (sxy / Math.sqrt(sxx * syy) > HRVT1_MAX_R) return null
    val slope = sxy / sxx
    if (slope >= 0) return null
    val xAt = meanX + (DFA_HRVT1 - meanY) / slope
    if (!(px.min() <= xAt && xAt <= px.max())) return null
    return Py.round(xAt)
}

/**
 * Kennzahlen aus den Streams `dfa_a1` und `respiration` (eine Probe je Sekunde): α1-Mittel, gültige Zeit,
 * Zeit über HRVT1 und unter HRVT2, HF/Leistung am Schnitt mit 0,75; Atemfrequenz Mittel und Maximum.
 */
fun summarizeHrvStreams(streams: Any?): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val list = streams as? List<*> ?: return out
    val streamMap = LinkedHashMap<String, Any?>()
    for (item in list) {
        val s = Dyn.obj(item) ?: continue
        val type = s["type"] as? String ?: continue
        streamMap[type] = s["data"]
    }
    val dfa = streamMap["dfa_a1"] as? List<*>
    if (dfa != null) {
        val alphas = dfa.map { v -> Py.num(v)?.takeIf { it > 0 && it <= 2.0 } }
        val valid = alphas.filterNotNull()
        if (valid.size >= HRV_MIN_SAMPLES) {
            var sum = 0.0
            for (a in valid) sum += a
            out["dfa_a1_avg"] = Py.round(sum / valid.size, 2)
            out["dfa_a1_valid_sec"] = valid.size.toLong()
            out["dfa_a1_above_hrvt1_sec"] = valid.count { it > DFA_HRVT1 }.toLong()
            out["dfa_a1_below_hrvt2_sec"] = valid.count { it < DFA_HRVT2 }.toLong()
            (streamMap["heartrate"] as? List<*>)?.let { hr ->
                hrvt1Estimate(alphas, hr, 40.0, HRVT1_MIN_SPAN_HR)?.let { out["hrvt1_hr"] = it }
            }
            (streamMap["watts"] as? List<*>)?.let { watts ->
                hrvt1Estimate(alphas, watts, 20.0, HRVT1_MIN_SPAN_W)?.let { out["hrvt1_power"] = it }
            }
        }
    }
    val resp = streamMap["respiration"] as? List<*>
    if (resp != null) {
        val rates = resp.mapNotNull { v -> Py.num(v)?.takeIf { it >= 4 && it <= 80 } }
        if (rates.size >= 3) {
            var sum = 0.0
            for (r in rates) sum += r
            out["respiration_avg"] = Py.round(sum / rates.size, 1)
            out["respiration_max"] = Py.round(rates.max(), 1)
        }
    }
    return out
}
