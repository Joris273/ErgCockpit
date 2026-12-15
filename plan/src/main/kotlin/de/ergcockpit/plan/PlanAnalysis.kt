package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py

/** Zonengrenzen: Zonen-Kennung → (untere Grenze, obere Grenze oder null, Name oder null). */
typealias ZoneBounds = Map<String, List<Any?>>

/**
 * Kopien der reinen Helfer aus `intervals_analysis.py`, die das Modul `plan` braucht.
 * Bewusst privat kopiert, damit `plan` nicht von `report` abhängt. Änderungen am Original
 * müssen hier nachgezogen werden (die Golden-Tests prüfen die Gleichheit).
 */
internal object PlanAnalysis {

    private val RUN_TYPES = setOf("Run", "VirtualRun", "TrailRun")
    private val OVERLAPPING_ZONE_IDS = setOf("SS")
    private const val ZONE_OPEN_END_SENTINEL = 999.0

    /** `sport_of`: Lauf oder Rad. */
    fun sportOf(activityType: Any?): String = if (activityType is String && activityType in RUN_TYPES) "running" else "cycling"

    /** `speed_to_pace`: Sekunden pro km, null bei fehlender oder nicht positiver Geschwindigkeit. */
    fun speedToPace(speed: Any?): Long? {
        if (!Py.isNum(speed)) return null
        val v = Py.num(speed)!!
        return if (v > 0) Py.round(1000.0 / v) else null
    }

    /** `_fmt_pace`: „m:ss/km", sonst „-". */
    fun fmtPace(secPerKm: Any?): String {
        val n = (secPerKm as? Number)?.toDouble() ?: return "-"
        if (n <= 0.0) return "-"
        val sec = Py.round(n)
        return "${Math.floorDiv(sec, 60L)}:${PyText.pad2(Math.floorMod(sec, 60L))}/km"
    }

    /** `format_duration`: „1:15h" oder „45min". */
    fun formatDuration(secs: Long?): String {
        if (secs == null || secs <= 0L) return "0min"
        val m0 = Math.floorDiv(secs, 60L)
        val m = Math.floorMod(m0, 60L)
        val h = Math.floorDiv(m0, 60L)
        return if (h > 0) "$h:${PyText.pad2(m)}h" else "${m}min"
    }

    /** `parse_zone_times`: Zonenzeiten als Zonen-Kennung → Sekunden. */
    fun parseZoneTimes(raw: Any?): LinkedHashMap<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val list = raw as? List<*> ?: return out
        for ((idx, item) in list.withIndex()) {
            val obj = Dyn.obj(item)
            if (obj != null) {
                val zid = Py.str(PyText.or(obj["id"], "Z${idx + 1}"))
                val secs = PyText.safeInt(obj["secs"])
                if (secs != null) out[zid] = secs
            } else {
                val value: Long? = when (item) {
                    is Long -> item
                    is Int -> item.toLong()
                    is Double -> Py.round(item)
                    is Boolean -> if (item) 1L else 0L
                    else -> null
                }
                if (value != null) out["Z${idx + 1}"] = value
            }
        }
        return out
    }

    /** `exclusive_zone_times`: nur die sich ausschliessenden Zonen. */
    fun exclusiveZoneTimes(zones: Map<String, Long>): Map<String, Long> =
        zones.filterKeys { it.uppercase() !in OVERLAPPING_ZONE_IDS }

    /** `overlapping_zone_times`: die Sammelbänder. */
    fun overlappingZoneTimes(zones: Map<String, Long>): Map<String, Long> =
        zones.filterKeys { it.uppercase() in OVERLAPPING_ZONE_IDS }

    /**
     * `parse_zone_definitions`: Zonengrenzen in absolute Werte. Prozentwerte werden nur mit
     * [reference] umgerechnet; ohne Bezugswert bleiben sie ohne Bereichsangabe.
     */
    fun parseZoneDefinitions(raw: Any?, names: Any?, reference: Double? = null): LinkedHashMap<String, List<Any?>> {
        val bounds = LinkedHashMap<String, List<Any?>>()
        val list = raw as? List<*> ?: return bounds
        if (list.isEmpty()) return bounds
        val labels: List<*>? = (names as? List<*>)?.takeIf { it.size == list.size }
        var lower = 0.0

        for ((idx, item) in list.withIndex()) {
            var zoneId = "Z${idx + 1}"
            val obj = Dyn.obj(item)
            if (obj != null) {
                val minRaw = if (obj.containsKey("min")) obj["min"] else obj["from"]
                val maxRaw = if (obj.containsKey("max")) obj["max"] else obj["to"]
                val zMin = PyText.safeFloat(minRaw)
                val zMax = PyText.safeFloat(maxRaw)
                zoneId = Py.str(PyText.or(obj["id"], zoneId))
                if (zMin == null && zMax == null) continue
                val upper = if (zMax != null && zMax >= ZONE_OPEN_END_SENTINEL) null else zMax
                val label = labels?.let { Py.str(it[idx]) }
                bounds[zoneId] = listOf(zMin ?: lower, upper, label)
                if (zMax != null) lower = zMax
                continue
            }

            val number: Double = when (item) {
                is Boolean -> if (item) 1.0 else 0.0
                is Number -> item.toDouble()
                else -> continue
            }
            val name = labels?.let { Py.str(it[idx]) }
            // Auch die Untergrenze muss umgerechnet werden, sonst mischt die offene Zone einen Prozentwert ein.
            val lowerAbs: Double = if (reference != null && lower != 0.0) lower / 100.0 * reference else lower
            if (number >= ZONE_OPEN_END_SENTINEL) {
                bounds[zoneId] = listOf(lowerAbs, null, name)
                continue
            }
            val upper: Double = if (reference != null) number / 100.0 * reference else number
            bounds[zoneId] = listOf(lowerAbs, upper, name)
            lower = number
        }
        return bounds
    }

    /** `format_zone_range` für eine Grenze, als Werte. Leer, wenn unbekannt. */
    fun formatZoneValues(low: Double?, high: Double?, unit: String): String {
        if (unit == "s/km") {
            val lowP = if (PyText.truthyDouble(high)) speedToPace(high) else null
            val highP = if (PyText.truthyDouble(low)) speedToPace(low) else null
            if (PyText.truthyLong(lowP) && PyText.truthyLong(highP)) {
                return "${lowP!! / 60}:${PyText.pad2(lowP % 60)}–${highP!! / 60}:${PyText.pad2(highP % 60)}/km"
            }
            if (PyText.truthyLong(highP)) return "langsamer als ${highP!! / 60}:${PyText.pad2(highP % 60)}/km"
            if (PyText.truthyLong(lowP)) return "schneller als ${lowP!! / 60}:${PyText.pad2(lowP % 60)}/km"
            return ""
        }
        if (high == null) return if (PyText.truthyDouble(low)) "ab ${Py.fixed(low!!, 0)} $unit" else ""
        if (!PyText.truthyDouble(low)) return "bis ${Py.fixed(high, 0)} $unit"
        return "${Py.fixed(low!!, 0)}–${Py.fixed(high, 0)} $unit"
    }

    /** `format_zone_range(bounds, zone_id, unit)`. */
    fun formatZoneRange(bounds: ZoneBounds, zoneId: String, unit: String): String {
        val entry = bounds[zoneId] ?: return ""
        return formatZoneValues(entry[0] as Double?, entry[1] as Double?, unit)
    }

    /** `apply_zone_names`: ergänzt die Grenzen um Namen aus dem Profil. */
    fun applyZoneNames(bounds: ZoneBounds, names: Any?): ZoneBounds {
        if (bounds.isEmpty() || names !is List<*>) return bounds
        val merged = LinkedHashMap<String, List<Any?>>()
        for ((idx, entry) in bounds.entries.withIndex()) {
            val own = entry.value.getOrNull(2)
            val name: Any? = if (Py.truthy(own)) own else if (idx < names.size) Py.str(names[idx]) else null
            merged[entry.key] = listOf(entry.value[0], entry.value[1], name)
        }
        return merged
    }

    /** `zone_label`: „Z4 Threshold" oder nur die Kennung. */
    fun zoneLabel(bounds: ZoneBounds, zoneId: String): String {
        val name = bounds[zoneId]?.getOrNull(2)
        return if (Py.truthy(name)) "$zoneId ${Py.str(name)}" else zoneId
    }
}
