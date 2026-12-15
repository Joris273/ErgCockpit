package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py

// Stream-Analyse: Tiefenprüfung, Power-Kurve, NP, Efforts, Pacing, Histogramme, Pace-Analyse.
// Portiert aus intervals_analysis.py (Zeilen 61–444). Streams sind Listen mit Long/Double/null.

/** Liegt die Einheit mit vollständiger Tiefenanalyse vor? */
fun hasFullDepth(act: Any?): Boolean {
    val m = Dyn.obj(act) ?: return false
    if (Py.truthy(m[DEEP_MISSING_FLAG])) return false
    if (Py.truthy(m[DEEP_DONE_FLAG])) return true
    val deep = m["deep_analysis"]?.takeIf { Py.truthy(it) }
    // Python `key in deep`: nur bei dict eine Schlüsselprüfung, sonst gilt nichts als vorhanden.
    val deepMap = Dyn.obj(deep) ?: return false
    return DEEP_STREAM_KEYS.any { deepMap.containsKey(it) }
}

/** Grobe Sport-Kategorie für Profil-/Metrik-Trennung. */
fun sportOf(activityType: Any?): String = if (activityType is String && activityType in RUN_TYPES) "running" else "cycling"

/** Geschwindigkeit (m/s) → Pace (Sekunden pro km). Null bei 0 oder ungültig. */
fun speedToPace(speedMs: Any?): Long? = RPy.speedToPace(speedMs)

/** `fmt_duration`: "45s" bzw. "5min". */
fun fmtDuration(secs: Int): String = RPy.fmtDuration(secs.toLong())

/** Erkennt Outdoor-Einheiten (Rad oder Lauf) ohne echte Intervallstruktur. */
fun isUnstructuredOutdoor(act: Map<String, Any?>, rawIntervals: List<Any?>?): Boolean {
    val type = act["type"]
    if (type is String && (type in OUTDOOR_RIDE_TYPES || type in OUTDOOR_RUN_TYPES)) return true
    val workLaps = (rawIntervals ?: emptyList()).filter { lap ->
        val m = Dyn.obj(lap)
        m != null && (if (m.containsKey("type")) Py.str(m["type"]) else "").uppercase() == "WORK"
    }
    // 0 oder 1 WORK-Lap = die ganze Fahrt als ein Block = keine geplanten Intervalle
    return workLaps.size <= 1
}

/** Fallback: Mean-Max-Power je Dauer per Präfixsummen aus dem Watt-Stream. */
fun computePowerCurve(watts: List<Any?>): LinkedHashMap<String, Any?> {
    val nums = watts.map { w -> if (Py.isNum(w) && Py.num(w)!! >= 0) Py.num(w)!! else 0.0 }
    val n = nums.size
    val prefix = DoubleArray(n + 1)
    for (i in 0 until n) prefix[i + 1] = prefix[i] + nums[i]
    val out = LinkedHashMap<String, Any?>()
    for (d in POWER_CURVE_DURATIONS) {
        if (d > n) continue
        var best = Double.NEGATIVE_INFINITY
        for (i in 0..(n - d)) best = maxOf(best, prefix[i + d] - prefix[i])
        out[fmtDuration(d)] = (best / d).toLong()
    }
    return out
}

/** Aktive Tretzeit vs. Freilauf/Rollen (0 W) für Outdoor-Ausfahrten. Null ohne gültige Werte. */
fun computeCoastingStats(watts: List<Any?>): LinkedHashMap<String, Any?>? {
    val valid = watts.filter { Py.isNum(it) && Py.num(it)!! >= 0 }
    if (valid.isEmpty()) return null
    val total = valid.size.toLong()
    val coasting = valid.count { Py.num(it) == 0.0 }.toLong()
    val pedaling = total - coasting
    return linkedMapOf(
        "total_moving_sec" to total,
        "pedaling_sec" to pedaling,
        "coasting_sec" to coasting,
        "pedaling_pct" to RPy.round((pedaling.toDouble() / total) * 100.0, 1),
        "coasting_pct" to RPy.round((coasting.toDouble() / total) * 100.0, 1),
    )
}

/** Normalized Power (NP) über rollenden 30-s-Fenstern. */
fun calculateNormalizedPower(wattsList: List<Any?>): Long {
    val wClean = wattsList.map { w -> if (Py.isNum(w) && Py.num(w)!! >= 0) Py.num(w)!! else 0.0 }
    val n = wClean.size
    if (n < 30) {
        return if (n > 0) Py.round(wClean.sumPy() / n) else 0L
    }
    val roll = ArrayList<Double>(n - 29)
    var s = wClean.subList(0, 30).sumPy()
    roll.add(s / 30.0)
    for (i in 30 until n) {
        s += wClean[i] - wClean[i - 30]
        roll.add(s / 30.0)
    }
    val sum4 = roll.map { Math.pow(it, 4.0) }.sumPy()
    val npVal = Math.pow(sum4 / roll.size, 0.25)
    return Py.round(npVal)
}

/**
 * Zerlegt eine Einheit in [nSegments] gleichmäßige Phasen (Pacing, Ermüdung, aerobe Entkopplung).
 * Mindestens 240 Stützpunkte, sonst leere Liste.
 */
fun computePacingSegments(
    watts: List<Any?>?,
    hr: List<Any?>? = null,
    cadence: List<Any?>? = null,
    nSegments: Int = 4,
): List<LinkedHashMap<String, Any?>> {
    if (watts.isNullOrEmpty() || watts.size < 240 || nSegments <= 0) return emptyList()

    val n = watts.size
    val step = n / nSegments
    val segments = ArrayList<LinkedHashMap<String, Any?>>()
    var baseEf: Double? = null

    for (i in 0 until nSegments) {
        val start = i * step
        val end = if (i == nSegments - 1) n else (i + 1) * step
        val wSeg = RPy.slice(watts, start, end).filter { Py.isNum(it) && Py.num(it)!! >= 0 }.map { Py.num(it)!! }
        if (wSeg.isEmpty()) continue

        val avgW = Py.round(wSeg.sumPy() / wSeg.size)
        val npW = calculateNormalizedPower(RPy.slice(watts, start, end))

        val hrSeg = RPy.slice(hr, start, end).filter { RPy.isPos(it) }.map { Py.num(it)!! }
        val avgHrExact: Double? = if (hrSeg.isNotEmpty()) hrSeg.sumPy() / hrSeg.size else null
        val avgHr: Long? = avgHrExact?.let { Py.round(it) }

        val cadSeg = RPy.slice(cadence, start, end).filter { RPy.isPos(it) }.map { Py.num(it)!! }
        val avgCad: Long? = if (cadSeg.isNotEmpty()) Py.round(cadSeg.sumPy() / cadSeg.size) else null

        val rawEf: Double? = if (avgHrExact != null && avgHrExact != 0.0 && npW != 0L) npW.toDouble() / avgHrExact else null
        val ef: Double? = rawEf?.let { RPy.round(it, 2) }
        if (i == 0 && rawEf != null && rawEf != 0.0) baseEf = rawEf

        var decouplingPct: Double? = null
        val be = baseEf
        if (i > 0 && be != null && be != 0.0 && rawEf != null) {
            // Positive Entkopplung = HF driftet nach oben / Effizienz sinkt
            decouplingPct = RPy.round(((be - rawEf) / be) * 100.0, 1)
        }

        val pctStart = (i * 100) / nSegments
        val pctEnd = ((i + 1) * 100) / nSegments
        segments.add(linkedMapOf(
            "phase" to "Phase ${i + 1} ($pctStart-$pctEnd%)",
            "start_offset_sec" to start.toLong(),
            "duration_sec" to (end - start).toLong(),
            "avg_power" to avgW,
            "norm_power" to npW,
            "avg_hr" to avgHr,
            "avg_cadence" to avgCad,
            "efficiency_factor" to ef,
            "decoupling_pct" to decouplingPct,
        ))
    }
    return segments
}

private fun appendEffort(
    efforts: MutableList<LinkedHashMap<String, Any?>>,
    watts: List<Any?>, hr: List<Any?>?, start: Int, end: Int,
    ftp: Double?, cadence: List<Any?>?,
) {
    val seg = RPy.slice(watts, start, end + 1).filter { Py.isNum(it) && Py.num(it)!! >= 0 }.map { Py.num(it)!! }
    val duration = end - start + 1
    if (duration < EFFORT_MIN_DURATION_SEC || seg.isEmpty()) return
    val hrSeg = RPy.slice(hr, start, end + 1).filter { RPy.isPos(it) }.map { Py.num(it)!! }
    val cadSeg = RPy.slice(cadence, start, end + 1).filter { RPy.isPos(it) }.map { Py.num(it)!! }

    val avgPower = (seg.sumPy() / seg.size).toLong()
    val intensityPct: Double? = if (ftp != null && ftp > 0) RPy.round((avgPower.toDouble() / ftp) * 100.0, 1) else null

    efforts.add(linkedMapOf(
        "start_offset_sec" to start.toLong(),
        "duration_sec" to duration.toLong(),
        "avg_power" to avgPower,
        "max_power" to seg.max().toLong(),
        "intensity_pct" to intensityPct,
        "avg_hr" to (if (hrSeg.isNotEmpty()) (hrSeg.sumPy() / hrSeg.size).toLong() else null),
        "max_hr" to (if (hrSeg.isNotEmpty()) hrSeg.max().toLong() else null),
        "avg_cadence" to (if (cadSeg.isNotEmpty()) (cadSeg.sumPy() / cadSeg.size).toLong() else null),
    ))
}

/**
 * Erkennt zusammenhängende Belastungsspitzen oberhalb eines relativen FTP-Schwellwerts.
 * Ohne FTP gibt es keinen Bezug: dann eine leere Liste statt einer irreführenden.
 */
fun detectEfforts(watts: List<Any?>, hr: List<Any?>?, ftp: Double?, cadence: List<Any?>? = null): List<LinkedHashMap<String, Any?>> {
    if (ftp == null || ftp <= 0) return emptyList()
    val threshold = ftp * EFFORT_FTP_FRACTION
    val efforts = ArrayList<LinkedHashMap<String, Any?>>()
    val n = watts.size
    var start: Int? = null
    var gap = 0
    for (i in 0 until n) {
        val w = watts[i].takeIf { Py.isNum(it) && Py.num(it)!! >= 0 }?.let { Py.num(it)!! }
        val above = w != null && w >= threshold
        if (above) {
            if (start == null) start = i
            gap = 0
        } else if (start != null) {
            gap += 1
            if (gap > EFFORT_GAP_TOLERANCE_SEC) {
                appendEffort(efforts, watts, hr, start, i - gap, ftp, cadence)
                start = null
                gap = 0
            }
        }
    }
    if (start != null) appendEffort(efforts, watts, hr, start, n - 1, ftp, cadence)

    // Bei sehr vielen Efforts nur die signifikantesten behalten (avg_power × Dauer), danach chronologisch.
    if (efforts.size > EFFORT_MAX_COUNT) {
        val top = efforts.sortedByDescending { (it["avg_power"] as Long) * (it["duration_sec"] as Long) }
            .take(EFFORT_MAX_COUNT)
        return top.sortedBy { it["start_offset_sec"] as Long }
    }
    return efforts
}

/** Downsampling: Mittelt Watt/HF auf Buckets, damit die Punktzahl [TIMESERIES_MAX_POINTS] nicht überschreitet. */
fun downsampleSeries(watts: List<Any?>, hr: List<Any?>?): List<LinkedHashMap<String, Any?>> {
    val n = watts.size
    var bucket = 30
    while (n.toDouble() / bucket > TIMESERIES_MAX_POINTS) bucket += 30
    val series = ArrayList<LinkedHashMap<String, Any?>>()
    for (start in 0 until n step bucket) {
        val wseg = RPy.slice(watts, start, start + bucket).filter { Py.isNum(it) && Py.num(it)!! >= 0 }.map { Py.num(it)!! }
        if (wseg.isEmpty()) continue
        val point = linkedMapOf<String, Any?>(
            "t_min" to RPy.round(start / 60.0, 1),
            "avg_w" to (wseg.sumPy() / wseg.size).toLong(),
        )
        if (!hr.isNullOrEmpty()) {
            val hseg = RPy.slice(hr, start, start + bucket).filter { RPy.isPos(it) }.map { Py.num(it)!! }
            if (hseg.isNotEmpty()) point["avg_hr"] = (hseg.sumPy() / hseg.size).toLong()
        }
        series.add(point)
    }
    return series
}

/** Sekunden je Watt-Band (Belastungsstruktur: gleichmäßig vs. stochastisch). */
fun powerHistogram(watts: List<Any?>): LinkedHashMap<String, Any?> {
    val band = POWER_HISTOGRAM_BAND_W
    val hist = LinkedHashMap<String, Long>()
    for (w in watts) {
        if (!(Py.isNum(w) && Py.num(w)!! >= 0)) continue
        val low = RPy.pyFloorDiv(Py.num(w)!!, band.toDouble()).toLong() * band
        val key = "$low-${low + band}"
        hist[key] = (hist[key] ?: 0L) + 1
    }
    return RPy.sortBandKeys(hist)
}

private fun appendPaceEffort(
    efforts: MutableList<LinkedHashMap<String, Any?>>,
    speed: List<Any?>, hr: List<Any?>?, start: Int, end: Int, thresholdSpeed: Double?,
) {
    val seg = RPy.slice(speed, start, end + 1).filter { RPy.isPos(it) }.map { Py.num(it)!! }
    val duration = end - start + 1
    if (duration < EFFORT_MIN_DURATION_SEC || seg.isEmpty()) return
    val hrSeg = RPy.slice(hr, start, end + 1).filter { RPy.isPos(it) }.map { Py.num(it)!! }
    val avgSpeed = seg.sumPy() / seg.size
    val intensityPct: Double? = if (thresholdSpeed != null && thresholdSpeed > 0) RPy.round((avgSpeed / thresholdSpeed) * 100.0, 1) else null

    efforts.add(linkedMapOf(
        "start_offset_sec" to start.toLong(),
        "duration_sec" to duration.toLong(),
        "avg_pace_sec_per_km" to speedToPace(avgSpeed),
        "best_pace_sec_per_km" to speedToPace(seg.max()),
        "intensity_pct" to intensityPct,
        "avg_hr" to (if (hrSeg.isNotEmpty()) (hrSeg.sumPy() / hrSeg.size).toLong() else null),
        "max_hr" to (if (hrSeg.isNotEmpty()) hrSeg.max().toLong() else null),
    ))
}

/** Wie [detectEfforts], aber auf Geschwindigkeit (m/s): Effort = schneller als EFFORT_PACE_FRACTION × Schwelle. */
fun detectPaceEfforts(speed: List<Any?>, hr: List<Any?>?, thresholdSpeed: Double?): List<LinkedHashMap<String, Any?>> {
    if (thresholdSpeed == null || thresholdSpeed <= 0) return emptyList()
    val threshold = thresholdSpeed * EFFORT_PACE_FRACTION
    val efforts = ArrayList<LinkedHashMap<String, Any?>>()
    val n = speed.size
    var start: Int? = null
    var gap = 0
    for (i in 0 until n) {
        val s = speed[i].takeIf { Py.isNum(it) && Py.num(it)!! >= 0 }?.let { Py.num(it)!! }
        val above = s != null && s >= threshold
        if (above) {
            if (start == null) start = i
            gap = 0
        } else if (start != null) {
            gap += 1
            if (gap > EFFORT_GAP_TOLERANCE_SEC) {
                appendPaceEffort(efforts, speed, hr, start, i - gap, thresholdSpeed)
                start = null
                gap = 0
            }
        }
    }
    if (start != null) appendPaceEffort(efforts, speed, hr, start, n - 1, thresholdSpeed)

    // Signifikanteste Efforts: Dauer / Pace (= zurückgelegte schnelle Strecke), dann chronologisch.
    if (efforts.size > EFFORT_MAX_COUNT) {
        val top = efforts.sortedByDescending { e ->
            val pace = (e["avg_pace_sec_per_km"] as Long?) ?: 1L
            (e["duration_sec"] as Long).toDouble() / maxOf(if (pace == 0L) 1L else pace, 1L)
        }.take(EFFORT_MAX_COUNT)
        return top.sortedBy { it["start_offset_sec"] as Long }
    }
    return efforts
}

/** Fallback: schnellste Durchschnitts-Pace je Standard-Dauer aus dem Geschwindigkeits-Stream (m/s). */
fun computePaceCurve(speed: List<Any?>): LinkedHashMap<String, Any?> {
    val nums = speed.map { s -> if (RPy.isPos(s)) Py.num(s)!! else 0.0 }
    val n = nums.size
    val prefix = DoubleArray(n + 1)
    for (i in 0 until n) prefix[i + 1] = prefix[i] + nums[i]
    val out = LinkedHashMap<String, Any?>()
    for (d in POWER_CURVE_DURATIONS) {
        if (d > n) continue
        var best = Double.NEGATIVE_INFINITY
        for (i in 0..(n - d)) best = maxOf(best, prefix[i + d] - prefix[i])
        val pace = speedToPace(best / d)
        if (pace != null) out[fmtDuration(d)] = pace
    }
    return out
}

/** Wie [downsampleSeries], gibt aber Pace (sek/km) je Bucket aus. */
fun downsamplePaceSeries(speed: List<Any?>, hr: List<Any?>?): List<LinkedHashMap<String, Any?>> {
    val n = speed.size
    var bucket = 30
    while (n.toDouble() / bucket > TIMESERIES_MAX_POINTS) bucket += 30
    val series = ArrayList<LinkedHashMap<String, Any?>>()
    for (start in 0 until n step bucket) {
        val sseg = RPy.slice(speed, start, start + bucket).filter { RPy.isPos(it) }.map { Py.num(it)!! }
        if (sseg.isEmpty()) continue
        val point = linkedMapOf<String, Any?>(
            "t_min" to RPy.round(start / 60.0, 1),
            "pace_sec_per_km" to speedToPace(sseg.sumPy() / sseg.size),
        )
        if (!hr.isNullOrEmpty()) {
            val hseg = RPy.slice(hr, start, start + bucket).filter { RPy.isPos(it) }.map { Py.num(it)!! }
            if (hseg.isNotEmpty()) point["avg_hr"] = (hseg.sumPy() / hseg.size).toLong()
        }
        series.add(point)
    }
    return series
}

/** Sekunden je Pace-Band (sek/km): zeigt, wie gleichmäßig/variabel gelaufen wurde. */
fun paceHistogram(speed: List<Any?>): LinkedHashMap<String, Any?> {
    val band = PACE_HISTOGRAM_BAND_SEC.toLong()
    val hist = LinkedHashMap<String, Long>()
    for (s in speed) {
        val pace = speedToPace(s) ?: continue
        val low = RPy.floorDiv(pace, band) * band
        val key = "$low-${low + band}"
        hist[key] = (hist[key] ?: 0L) + 1
    }
    return RPy.sortBandKeys(hist)
}
