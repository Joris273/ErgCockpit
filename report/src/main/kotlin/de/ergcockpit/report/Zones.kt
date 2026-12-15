package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.JsonTuple
import de.ergcockpit.dyn.Py

// Zonen-Parsing und -Definitionen (intervals_analysis.py Zeilen 527–700).

/** Grenzen einer Zone: `low`/`high` in absoluten Einheiten, `high = null` heißt nach oben offen. */
data class ZoneBound(val low: Double, val high: Double?, val name: String?) : JsonTuple {
    /** Wie das Python-Tupel `(low, high, name)` in JSON: `[low, high, name]`. */
    override fun jsonList(): List<Any?> = listOf(low, high, name)
}

/** Grobe Obergrenze, ab der intervals.icu „unbegrenzt" meint statt eines echten Wertes. */
const val ZONE_OPEN_END_SENTINEL = 999

/** Überlappende Sammelbänder in icu_zone_times: nicht als eigene Stufe anteilig zählen. */
val OVERLAPPING_ZONE_IDS: Set<String> = setOf("SS")

/** Python `x or default`: [v] falls truthy, sonst [default]. */
internal fun pyOr(v: Any?, default: Any?): Any? = if (Py.truthy(v)) v else default

/** Python `isinstance(v, (int, float))` inklusive bool (bool ist int-Unterklasse), als Double. */
internal fun pyNumIncBool(v: Any?): Double? = when (v) {
    is Boolean -> if (v) 1.0 else 0.0
    else -> if (Py.isNum(v)) Py.num(v) else null
}

/** Python `d.get(key, default)`: Default nur bei fehlendem Schlüssel, nicht bei None. */
internal fun pyGet(m: Map<String, Any?>, key: String, default: Any?): Any? = if (m.containsKey(key)) m[key] else default

/** Zonenzeiten aus der API: Liste aus Objekten `{id, secs}` oder Ganzzahlen (Z1, Z2, …). */
fun parseZoneTimes(rawZones: Any?): LinkedHashMap<String, Any?> {
    val out = LinkedHashMap<String, Any?>()
    val list = Dyn.list(rawZones) ?: return out
    list.forEachIndexed { idx, item ->
        val m = Dyn.obj(item)
        if (m != null) {
            val zid = Py.str(pyOr(m["id"], "Z${idx + 1}"))
            val secs = RPy.safeInt(m["secs"])
            if (secs != null) out[zid] = secs
        } else {
            val v = pyNumIncBool(item)
            if (v != null) out["Z${idx + 1}"] = RPy.intRound(v)
        }
    }
    return out
}

/** Nur die sich gegenseitig ausschließenden Zonen (ohne SS): Basis für Prozentanteile. */
fun exclusiveZoneTimes(zones: Map<String, Any?>?): LinkedHashMap<String, Any?> =
    LinkedHashMap<String, Any?>().also { out ->
        zones?.forEach { (id, secs) -> if (id.uppercase() !in OVERLAPPING_ZONE_IDS) out[id] = secs }
    }

/** Die Sammelbänder (etwa Sweetspot) — separat ausweisbar, nicht anteilig. */
fun overlappingZoneTimes(zones: Map<String, Any?>?): LinkedHashMap<String, Any?> =
    LinkedHashMap<String, Any?>().also { out ->
        zones?.forEach { (id, secs) -> if (id.uppercase() in OVERLAPPING_ZONE_IDS) out[id] = secs }
    }

/**
 * Wandelt Zonengrenzen in absolute Werte um. `power_zones` sind Prozent der FTP, `pace_zones`
 * Prozent der Schwellen-Geschwindigkeit, `hr_zones` bereits absolut. Ohne [reference] bleiben
 * Prozentwerte unumgerechnet bzw. die Zone ohne Bereichsangabe — lieber keine Angabe als eine falsche.
 */
fun parseZoneDefinitions(rawZones: Any?, names: Any? = null, reference: Double? = null): LinkedHashMap<String, ZoneBound> {
    val list = Dyn.list(rawZones)
    if (list.isNullOrEmpty()) return LinkedHashMap()

    val labels: List<Any?>? = Dyn.list(names)?.takeIf { it.size == list.size }
    val bounds = LinkedHashMap<String, ZoneBound>()
    var lower = 0.0

    list.forEachIndexed { idx, item ->
        var zoneId = "Z${idx + 1}"
        val m = Dyn.obj(item)
        if (m != null) {
            val zMin = RPy.safeFloat(pyGet(m, "min", m["from"]))
            val zMax = RPy.safeFloat(pyGet(m, "max", m["to"]))
            zoneId = Py.str(pyOr(m["id"], zoneId))
            if (zMin == null && zMax == null) return@forEachIndexed
            val upper = if (zMax != null && zMax >= ZONE_OPEN_END_SENTINEL) null else zMax
            bounds[zoneId] = ZoneBound(zMin ?: lower, upper, labels?.let { Py.str(it[idx]) })
            if (zMax != null) lower = zMax
            return@forEachIndexed
        }

        val value = pyNumIncBool(item) ?: return@forEachIndexed
        val name = labels?.let { Py.str(it[idx]) }
        // Auch die Untergrenze muss umgerechnet werden, sonst mischt die oberste,
        // nach oben offene Zone einen Prozentwert unter die Absolutangaben.
        val lowerAbs = if (reference != null && lower != 0.0) lower / 100.0 * reference else lower

        if (value >= ZONE_OPEN_END_SENTINEL) {
            bounds[zoneId] = ZoneBound(lowerAbs, null, name)
            return@forEachIndexed
        }
        val upper = if (reference != null) value / 100.0 * reference else value
        bounds[zoneId] = ZoneBound(lowerAbs, upper, name)
        lower = value
    }
    return bounds
}

/**
 * Zonengrenzen einer Aktivität, bevorzugt aus der Aktivität selbst (Werte zum Zeitpunkt der Einheit).
 * Die Parameter [sport] ist wie in der Python-Fassung ohne Wirkung.
 */
fun zoneBoundsFromActivity(activityData: Map<String, Any?>, sport: String = "cycling"): LinkedHashMap<String, LinkedHashMap<String, ZoneBound>> {
    val ftp = RPy.safeFloat(pyOr(activityData["icu_ftp"], activityData["ftp"]))
    val thresholdSpeed = RPy.safeFloat(activityData["threshold_pace"])

    // Leistungs- und Pace-Zonen sind Prozentwerte: ohne Bezugswert keine Grenzen,
    // sonst erschienen „55–75 %“ als „55–75 W“.
    val out = LinkedHashMap<String, LinkedHashMap<String, ZoneBound>>()
    out["power"] = if (ftp != null && ftp != 0.0)
        parseZoneDefinitions(activityData["icu_power_zones"], activityData["power_zone_names"], ftp) else LinkedHashMap()
    out["hr"] = parseZoneDefinitions(activityData["icu_hr_zones"], activityData["hr_zone_names"])
    out["pace"] = if (thresholdSpeed != null && thresholdSpeed != 0.0)
        parseZoneDefinitions(activityData["pace_zones"], activityData["pace_zone_names"], thresholdSpeed) else LinkedHashMap()
    return out
}

/** Formatiert eine Zonengrenze als „162–221 W“; leer, wenn unbekannt. */
fun formatZoneRange(bounds: Map<String, ZoneBound>?, zoneId: String, unit: String = "W"): String {
    val entry = bounds?.get(zoneId) ?: return ""
    val low = entry.low
    val high = entry.high

    if (unit == "s/km") {
        // Pace-Zonen kommen als Geschwindigkeit; schneller = kleinere Zeit.
        val lowP = if (high != null && high != 0.0) speedToPace(high) else null
        val highP = if (low != 0.0) speedToPace(low) else null
        if (lowP != null && highP != null && lowP != 0L && highP != 0L) {
            return "${lowP / 60}:${RPy.pad2(lowP % 60)}–${highP / 60}:${RPy.pad2(highP % 60)}/km"
        }
        if (highP != null && highP != 0L) return "langsamer als ${highP / 60}:${RPy.pad2(highP % 60)}/km"
        if (lowP != null && lowP != 0L) return "schneller als ${lowP / 60}:${RPy.pad2(lowP % 60)}/km"
        return ""
    }

    if (high == null) return if (low != 0.0) "ab ${Py.fixed(low, 0)} $unit" else ""
    if (low == 0.0) return "bis ${Py.fixed(high, 0)} $unit"
    return "${Py.fixed(low, 0)}–${Py.fixed(high, 0)} $unit"
}

/** Ergänzt Zonengrenzen um die Namen aus dem Athletenprofil (sprechende Namen stehen nur in den sportSettings). */
fun applyZoneNames(bounds: Map<String, ZoneBound>?, names: Any?): LinkedHashMap<String, ZoneBound> {
    val nameList = Dyn.list(names)
    if (bounds.isNullOrEmpty() || nameList == null) return LinkedHashMap(bounds ?: emptyMap())

    val merged = LinkedHashMap<String, ZoneBound>()
    bounds.entries.forEachIndexed { idx, (zoneId, entry) ->
        val name = if (!entry.name.isNullOrEmpty()) entry.name
        else if (idx < nameList.size) Py.str(nameList[idx]) else null
        merged[zoneId] = ZoneBound(entry.low, entry.high, name)
    }
    return merged
}

/**
 * Zonengrenzen eines Sportteils aus dem Aktivitätsdict. Akzeptiert das Kotlin-Modell ([ZoneBound])
 * und die JSON-Form [low, high, name], in die Python-Tupel beim Export übergehen.
 */
internal fun zoneBoundsOf(v: Any?): LinkedHashMap<String, ZoneBound> {
    val out = LinkedHashMap<String, ZoneBound>()
    val map = Dyn.obj(v) ?: return out
    for ((zoneId, raw) in map) {
        val bound = when (raw) {
            is ZoneBound -> raw
            is List<*> -> ZoneBound(Py.num(raw.getOrNull(0)) ?: continue, Py.num(raw.getOrNull(1)), raw.getOrNull(2) as? String)
            else -> continue
        }
        out[zoneId] = bound
    }
    return out
}
