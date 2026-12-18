package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py

// Markdown-Historie (intervals_analysis.py Zeilen 1941–2544 sowie build_history_markdown).
// Die Texte sind 1:1 übernommen; Zahlen werden über Py-Nachbildungen formatiert.

/** `fmt_number(value, spec, suffix, empty)`: None, NaN und ±Unendlich werden zu [empty]. */
fun fmtNumber(value: Any?, spec: String = ".1f", suffix: String = "", empty: String = "-"): String {
    if (!Py.isNum(value)) return empty
    val x = Py.num(value)!!
    val m = Regex("""(\+?)\.(\d+)f""").matchEntire(spec)
        ?: throw IllegalArgumentException("Formatangabe nicht unterstützt: $spec")
    val digits = m.groupValues[2].toInt()
    val s = if (m.groupValues[1] == "+") RPy.signedFixed(x, digits) else RPy.fixed(x, digits)
    return s + suffix
}

/** Pace in sek/km als „m:ss/km“; „-“ bei fehlendem oder nicht positivem Wert. */
fun fmtPace(secPerKm: Any?): String {
    if (!(Py.isNum(secPerKm) && Py.num(secPerKm)!! > 0)) return "-"
    val sec = Py.round(Py.num(secPerKm)!!)
    return "${RPy.floorDiv(sec, 60)}:${RPy.pad2(RPy.floorMod(sec, 60))}/km"
}

/** Python-`str()` eines Wertes oder ein Ersatz, wenn er falsy ist (`x or "-"`). */
internal fun strOr(v: Any?, fallback: String): String = Py.str(pyOr(v, fallback))

/** `v if v is not None else "-"` als Text. */
internal fun orDash(v: Any?): String = if (v != null) Py.str(v) else "-"

/** Profilkopf für Quick-Export und Historie: alle Werte mit Stand und Quelle; fehlende als „-“. */
fun mdAthleteProfile(profile: Map<String, Any?>?): List<String> {
    val prof = profile ?: emptyMap()
    val cyc = asMap(prof["cycling"])
    val run = asMap(prof["running"])
    val body = asMap(prof["body"])
    val sources = asMap(prof["sources"])
    val weight = pyOr(cyc["weight_kg"], run["weight_kg"])

    fun manual(key: String): String = if (sources[key] == MANUAL_SOURCE) " *(Profileintrag)*" else ""
    fun perKg(watts: Any?): String =
        if (Py.truthy(watts) && Py.truthy(weight)) " (${Py.fixed(Py.num(watts)!! / Py.num(weight)!!, 2)} W/kg)" else ""

    val md = ArrayList<String>()

    // Gewicht mit Stand, Messdichte und Trend
    if (Py.truthy(weight)) {
        val w = Py.num(weight)!!
        val parts = arrayListOf("**${Py.fixed(w, 1)} kg**")
        if (Py.truthy(body["weight_date"])) {
            if (Py.truthy(body["weight_measured"])) {
                parts.add("gewogen am ${Py.str(body["weight_date"])}")
            } else {
                val last = body["last_weigh_in_date"]
                parts.add("Stand ${Py.str(body["weight_date"])}" + (if (Py.truthy(last)) ", zuletzt gewogen am ${Py.str(last)}" else ""))
            }
        }
        if (Py.truthy(body["body_fat_pct"])) parts.add("Körperfett ${RPy.fixedAny(body["body_fat_pct"], 1)} %")
        val trend = ArrayList<String>()
        if (Py.truthy(body["weight_avg_7d"])) trend.add("Ø 7 Tage ${RPy.fixedAny(body["weight_avg_7d"], 1)} kg (Wiegetage)")
        if (Py.truthy(body["weight_avg_28d"])) trend.add("Ø 28 Tage ${RPy.fixedAny(body["weight_avg_28d"], 1)} kg (Wiegetage)")
        if (body["weight_change_28d"] != null) trend.add("Veränderung 28 Tage ${RPy.signedFixed(Py.num(body["weight_change_28d"])!!, 1)} kg")
        if (body["weigh_ins_28d"] != null) trend.add("${Py.str(body["weigh_ins_28d"])} Wiegetage in 28 Tagen")
        var line = "- **Gewicht**: " + parts.joinToString(", ")
        if (trend.isNotEmpty()) line += " | " + trend.joinToString(" | ")
        if (Py.truthy(sources["weight"])) line += " — *Quelle: ${Py.str(sources["weight"])}*"
        md.add(line)
    } else {
        md.add("- **Gewicht**: - *(kein Wert in Intervals.icu)*")
    }

    // Allgemeine Werte
    val age = pyOr(cyc["age"], run["age"])
    val maxHr = pyOr(cyc["max_hr"], run["max_hr"])
    val vo2 = cyc["vo2max"]
    var vo2Str = "-"
    if (Py.truthy(vo2)) {
        vo2Str = fmtG(Py.num(vo2)!!)
        if (Py.truthy(body["vo2max_date"]) && sources["vo2max"] != MANUAL_SOURCE) {
            vo2Str += " (Garmin-Schätzung vom ${Py.str(body["vo2max_date"])})"
        }
        vo2Str += manual("vo2max")
    }
    val ageText = "Alter: ${strOr(age, "-")}${if (Py.truthy(age)) manual("age") else ""}"
    val hrText = "Max HF: ${if (Py.truthy(maxHr)) "${Py.str(maxHr)} bpm" else "-"}${if (Py.truthy(maxHr)) manual("max_hr") else ""}"
    md.add("- **Allgemein**: $ageText | $hrText | VO2max: $vo2Str")

    // Rad: beide FTP-Werte mit W/kg
    val ftpOut = cyc["ftp_outdoor"]
    val ftpIn = cyc["ftp_indoor"]
    if (Py.truthy(ftpOut) || Py.truthy(ftpIn) || Py.truthy(cyc["ftp"])) {
        val parts = ArrayList<String>()
        if (Py.truthy(ftpOut)) parts.add("FTP draussen: ${Py.str(ftpOut)} W${perKg(ftpOut)}")
        if (Py.truthy(ftpIn)) parts.add("FTP drinnen (Rolle): ${Py.str(ftpIn)} W${perKg(ftpIn)}")
        if (!(Py.truthy(ftpOut) || Py.truthy(ftpIn))) parts.add("FTP: ${Py.str(cyc["ftp"])} W${perKg(cyc["ftp"])}")
        if (Py.truthy(cyc["w_prime"])) parts.add("W′: ${Py.fixed(Py.num(cyc["w_prime"])!! / 1000.0, 1)} kJ")
        if (Py.truthy(cyc["p_max"])) parts.add("Pmax: ${Py.str(cyc["p_max"])} W")
        parts.add("LTHR: ${strOr(cyc["lthr"], "-")} bpm")
        md.add("- **Rad**: " + parts.joinToString(" | "))
    }

    if (Py.truthy(run["threshold_pace_sec_per_km"]) || Py.truthy(run["run_ftp"])) {
        val pSec = run["threshold_pace_sec_per_km"]
        val pStr = if (Py.truthy(pSec)) {
            val p = Py.round(Py.num(pSec)!!)
            "${RPy.floorDiv(p, 60)}:${RPy.pad2(RPy.floorMod(p, 60))}/km"
        } else "-"
        val runFtp = run["run_ftp"]
        val runFtpText = if (Py.truthy(runFtp)) "${Py.str(runFtp)} W${perKg(runFtp)}" else "-"
        md.add("- **Lauf**: Schwellen-Pace: $pStr | Lauf-FTP: $runFtpText | LTHR: ${strOr(run["lthr"], "-")} bpm")
    }

    md.add("*Tagesaktuell aus Intervals.icu gezogen. Je Einheit gelten FTP und Gewicht " +
        "des Trainingstags (auf der Rolle die Indoor-FTP).*")
    return md
}

/** Gewicht und Leistungsgewicht je Monat (Gewichtsmittel, Spanne, FTP und W/kg). */
fun buildWeightProgression(activities: List<Map<String, Any?>>?, wellnessMap: Map<String, Any?>? = null): LinkedHashMap<String, Any?> {
    class Entry {
        val weights = ArrayList<Any?>()
        val fat = ArrayList<Any?>()
        var weighIns = 0L
        var ftpOutdoor: Any? = null
        var ftpIndoor: Any? = null
        var wkg5: Any? = null
        var wkg20: Any? = null
    }
    val months = HashMap<String, Entry>()
    fun entry(month: String): Entry = months.getOrPut(month) { Entry() }

    for ((day, rec) in wellnessDays(wellnessMap)) {
        val e = entry(day.take(7))
        if (Py.truthy(rec["weight_kg"])) e.weights.add(rec["weight_kg"])
        if (Py.truthy(rec["body_fat_pct"])) {
            e.weighIns += 1
            e.fat.add(rec["body_fat_pct"])
        }
    }

    for ((month, acts) in groupByMonth(activities)) {
        val rides = acts.filter { it["sport"] != "running" }.sortedBy { Py.str(pyGet(it, "date", "")) }
        if (rides.isEmpty()) continue
        val e = entry(month)
        for (act in rides) {
            val ownFtp = RPy.safeInt(asMap(act["session_metrics"])["ftp_w"])
            if (ownFtp != null && ownFtp != 0L) {
                if (isIndoor(act)) e.ftpIndoor = ownFtp else e.ftpOutdoor = ownFtp
            }
            val curve = asMap(asMap(act["deep_analysis"])["power_curve"])
            val weight = if (curve.isNotEmpty()) activityWeight(act, null, wellnessMap) else null
            if (!Py.truthy(weight)) continue
            for ((label, isFive) in listOf("5min" to true, "20min" to false)) {
                val v = pyNumIncBool(curve[label]) ?: continue
                val rounded = RPy.round(v / Py.num(weight)!!, 2)
                if (isFive) e.wkg5 = pyMax(orZero(e.wkg5), rounded) else e.wkg20 = pyMax(orZero(e.wkg20), rounded)
            }
        }
    }

    val ridesMonths = groupByMonth(activities).filter { (_, acts) -> acts.any { it["sport"] != "running" } }.keys
    val result = LinkedHashMap<String, Any?>()
    var previous: Double? = null
    for (month in months.keys.sorted()) {
        val e = months.getValue(month)
        // Randmonat des Abrufzeitraums (wenige Wellness-Tage, keine Einheit) ergibt kein Monatsmittel.
        if (month !in ridesMonths && e.weights.size < 7) continue
        val meanW: Double? = if (e.weights.isNotEmpty()) RPy.round(mean(e.weights)!!, 2) else null
        val ftpOut = e.ftpOutdoor
        val ftpIn = e.ftpIndoor
        result[month] = linkedMapOf<String, Any?>(
            "weight_mean" to meanW,
            "weight_min" to (if (e.weights.isNotEmpty()) pyMinOfList(e.weights) else null),
            "weight_max" to (if (e.weights.isNotEmpty()) pyMaxOfList(e.weights) else null),
            "weight_delta" to (if (meanW != null && previous != null && previous != 0.0) RPy.round(meanW - previous, 2) else null),
            "weigh_ins" to e.weighIns,
            "body_fat_mean" to (if (e.fat.isNotEmpty()) RPy.round(mean(e.fat)!!, 1) else null),
            "ftp_outdoor" to ftpOut,
            "ftp_indoor" to ftpIn,
            "ftp_wkg_outdoor" to (if (Py.truthy(ftpOut) && meanW != null && meanW != 0.0) RPy.round(Py.num(ftpOut)!! / meanW, 2) else null),
            "ftp_wkg_indoor" to (if (Py.truthy(ftpIn) && meanW != null && meanW != 0.0) RPy.round(Py.num(ftpIn)!! / meanW, 2) else null),
            "wkg_5min" to e.wkg5,
            "wkg_20min" to e.wkg20,
        )
        if (meanW != null && meanW != 0.0) previous = meanW
    }
    return result
}

/** Abschnitt „Gewicht & Leistungsgewicht“ der Historie. */
fun mdWeightProgression(progression: Map<String, Any?>?): List<String> {
    if (progression.isNullOrEmpty() || progression.values.none { Py.truthy(asMap(it)["weight_mean"]) }) return emptyList()

    fun num(value: Any?, render: (Double) -> String): String = if (value != null) render(Py.num(value) ?: 0.0) else "-"
    fun pair(a: Any?, b: Any?, render: (Double) -> String): String {
        if (a == null && b == null) return "-"
        return "${num(a, render)} / ${num(b, render)}"
    }
    val kg: (Double) -> String = { "${Py.fixed(it, 1)} kg" }
    val pct: (Double) -> String = { "${Py.fixed(it, 1)} %" }
    val watt: (Double) -> String = { "${Py.str(it.toLong())} W" }
    val wkg: (Double) -> String = { Py.fixed(it, 2) }

    val md = arrayListOf(
        "\n## ⚖️ Gewicht & Leistungsgewicht (Monatswerte)\n",
        "*Gewicht aus Intervals.icu Wellness (Withings-Waage). Tage ohne Wiegen füllt der " +
            "Sync mit dem letzten Wert auf — die Messdichte zeigt die Spalte „Wiegetage\" " +
            "(Tage mit Körperfettmessung). FTP je Monat ist der zuletzt gültige Wert aus den " +
            "Einheiten selbst; W/kg der Bestleistungen mit dem Gewicht am Tag der Einheit, " +
            "FTP-W/kg mit dem Ø Gewicht des Monats.*\n",
        "| Monat | Ø Gewicht | Spanne | Δ Vormonat | Wiegetage | Ø Körperfett " +
            "| FTP draussen / drinnen | FTP-W/kg draussen / drinnen | Best 5 min W/kg | Best 20 min W/kg |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    )
    for ((month, value) in progression) {
        val e = asMap(value)
        val spread = if (e["weight_min"] != null) "${RPy.fixedAny(e["weight_min"], 1)}–${RPy.fixedAny(e["weight_max"], 1)}" else "-"
        val delta = if (e["weight_delta"] != null) "${RPy.signedFixed(Py.num(e["weight_delta"])!!, 1)} kg" else "-"
        md.add("| $month | ${num(e["weight_mean"], kg)} | $spread | $delta " +
            "| ${strOr(e["weigh_ins"], "0")} | ${num(e["body_fat_mean"], pct)} " +
            "| ${pair(e["ftp_outdoor"], e["ftp_indoor"], watt)} " +
            "| ${pair(e["ftp_wkg_outdoor"], e["ftp_wkg_indoor"], wkg)} " +
            "| ${num(e["wkg_5min"], wkg)} | ${num(e["wkg_20min"], wkg)} |")
    }
    return md
}

/** Kurze Anleitung, wie die abgeleiteten Kennzahlen zu lesen sind. */
fun historyReadingGuide(): List<String> = listOf(
    "\n## 🧭 Lesehilfe für die Analyse\n",
    "- **Bestwerte-Kurve (MMP)**: höchste Durchschnittsleistung über die jeweilige Dauer. " +
        "Steigende Werte über die Monate = Leistungszuwachs. Kurze Dauern zeigen " +
        "Spritzigkeit, 20–60 min die Ausdauerleistung.",
    "- **Effizienzfaktor (EF = NP/HF)**: Leistung je Herzschlag. Steigt der Wert bei " +
        "gleicher Herzfrequenz, hat sich die Grundlagenausdauer verbessert. Nur über " +
        "vergleichbare Grundlagen-Einheiten gemittelt.",
    "- **Entkopplung**: Auseinanderdriften von Leistung und Herzfrequenz im Verlauf. " +
        "Als Fitness-Signal nur bei **gleichmässig gefahrenen** Einheiten deutbar — dort " +
        "gilt unter ~5 % als gute aerobe Haltbarkeit. Bei wechselnder Leistung " +
        "(Gruppenausfahrt, Rennen, Hitze) sind hohe Werte zu **erwarten** und beschreiben " +
        "den Verlauf der Fahrt, nicht den Zustand des Athleten. Nur extreme negative " +
        "Werte deuten auf einen Zusammenbruch der Metrik bei sehr niedriger Intensität hin.",
    "- **CTL/ATL/TSB**: Fitness, Ermüdung, Form. TSB deutlich negativ = ermüdet, " +
        "deutlich positiv = ausgeruht bis untertrainiert.",
    "- **Zonenverteilung**: Anteil der Trainingszeit je Intensitätsbereich — zeigt, ob " +
        "polarisiert oder im mittleren Bereich trainiert wurde.",
    "- **Datenbasis beachten**: Monate mit wenigen Einheiten (Spalte „n\") sind " +
        "statistisch unsicher und sollten nicht überinterpretiert werden.",
    "- **Gewicht & W/kg**: Das Gewicht kommt täglich von der Withings-Waage. Nicht " +
        "gewogene Tage übernimmt der Sync vom Vortag, echte Messungen erkennt man am " +
        "Körperfettwert. Tagesschwankungen von ±1 kg sind normal (Wasser, Glykogen) — " +
        "aussagekräftig ist der Trend über Wochen. W/kg einzelner Einheiten und der " +
        "Bestleistungen ist mit dem Gewicht des jeweiligen Tages gerechnet, die FTP-W/kg " +
        "je Monat mit dem Monatsmittel des Gewichts; die 7- und 28-Tage-Mittel im Profil " +
        "nur über echte Wiegetage.",
    "- **Grundlagen-Einheiten** (Effizienz-Trend): mindestens 45 min und IF ≤ 0,75 " +
        "(Obergrenze Coggan-Z2); Einheiten ohne IF zählen nicht. Die Plausibilitätsgrenze " +
        "der Entkopplung (±50 %) und die Schwelle „auffällig“ (15 %) sind Faustregeln " +
        "der App.",
    "- **Polarisationsindex (PI)**: nach Treff et al. 2019 aus den Leistungszonen des " +
        "Monats im 3-Zonen-Modell (Z1+Z2 / Z3+Z4 / Z5–Z7). Über 2,0 gilt als " +
        "polarisiert; 0 heisst, es gab keine Zeit über Z4.",
    "- **Form (TSB)**: Intervals.icu rechnet CTL − ATL mit den Werten des Tages, das " +
        "Training des Tages ist also schon enthalten. **Rampenrate**: Änderung der CTL " +
        "gegenüber 7 Tagen zuvor; als grober Richtwert gelten 5–8 Punkte je Woche als " +
        "gut verträglich (Faustregel nach Friel).",
    "- **HRV**: Aussagekräftig sind Phasen, in denen das 7-Tage-Mittel von ln rMSSD " +
        "unter der eigenen Baseline liegt (Plews et al. 2012); einzelne Tage schwanken " +
        "stark.",
)

/** Abschnitte „Bestwerte-Entwicklung“ für Rad (MMP) und Lauf (Pace). */
fun mdMmpProgression(progression: Map<String, Any?>, weight: Any? = null): List<String> {
    val md = ArrayList<String>()
    val cycling = asMap(progression["cycling"])
    if (Py.truthy(cycling["months"])) {
        md.add("\n## 📈 Bestwerte-Entwicklung Rad (Mean Maximal Power)\n")
        md.add("| Monat | n | " + MMP_DISPLAY_DURATIONS.joinToString(" | ") + " |")
        md.add("| :--- | :--- | " + MMP_DISPLAY_DURATIONS.joinToString(" | ") { ":---" } + " |")

        for ((month, value) in asMap(cycling["months"])) {
            val entry = asMap(value)
            val values = asMap(entry["values"])
            val cells = MMP_DISPLAY_DURATIONS.map { d -> if (values.containsKey(d)) "${Py.str(values[d])} W" else "-" }
            md.add("| $month | ${Py.str(entry["sessions"])} | " + cells.joinToString(" | ") + " |")
        }

        val season = asMap(cycling["season_best"])
        if (season.isNotEmpty()) {
            val cells = MMP_DISPLAY_DURATIONS.map { d -> if (season.containsKey(d)) "**${Py.str(season[d])} W**" else "-" }
            md.add("| **Saison-Bestwert** | | " + cells.joinToString(" | ") + " |")
            val seasonWkg = asMap(cycling["season_best_wkg"])
            if (seasonWkg.isNotEmpty()) {
                val wkgCells = MMP_DISPLAY_DURATIONS.map { d ->
                    if (seasonWkg.containsKey(d)) RPy.fixedAny(seasonWkg[d], 2) else "-"
                }
                md.add("| **Saison-Bestwert (W/kg, Gewicht am Tag der Einheit)** | | " + wkgCells.joinToString(" | ") + " |")
            } else if (Py.truthy(weight)) {
                val wkgCells = MMP_DISPLAY_DURATIONS.map { d ->
                    if (season.containsKey(d)) RPy.fixed(Py.num(season[d])!! / Py.num(weight)!!, 2) else "-"
                }
                md.add("| **Saison-Bestwert (W/kg)** | | " + wkgCells.joinToString(" | ") + " |")
            }
        }
    }

    val running = asMap(progression["running"])
    if (Py.truthy(running["months"])) {
        md.add("\n## 📈 Bestwerte-Entwicklung Lauf (schnellste Pace)\n")
        md.add("| Monat | n | " + PACE_DISPLAY_DURATIONS.joinToString(" | ") + " |")
        md.add("| :--- | :--- | " + PACE_DISPLAY_DURATIONS.joinToString(" | ") { ":---" } + " |")

        for ((month, value) in asMap(running["months"])) {
            val entry = asMap(value)
            val values = asMap(entry["values"])
            val cells = PACE_DISPLAY_DURATIONS.map { d -> if (values.containsKey(d)) fmtPace(values[d]) else "-" }
            md.add("| $month | ${Py.str(entry["sessions"])} | " + cells.joinToString(" | ") + " |")
        }

        val season = asMap(running["season_best"])
        if (season.isNotEmpty()) {
            val cells = PACE_DISPLAY_DURATIONS.map { d -> if (season.containsKey(d)) "**${fmtPace(season[d])}**" else "-" }
            md.add("| **Saison-Bestwert** | | " + cells.joinToString(" | ") + " |")
        }
    }
    return md
}

/** Abschnitt „Aerobe Effizienz & Entkopplung“ mit Einzelnennungen auffälliger Einheiten. */
fun mdEfficiencyTrend(trend: Map<String, Any?>?): List<String> {
    if (trend.isNullOrEmpty()) return emptyList()

    val md = arrayListOf(
        "\n## 💚 Aerobe Effizienz & Entkopplung (nur Grundlagen-Einheiten)\n",
        "*Effizienz als Mittelwert, Entkopplung als Median mit Spannweite. Eine hohe " +
            "Entkopplung ist kein Fehler: Bei wechselnder Leistung — Gruppenausfahrt, " +
            "Rennen, Hitze — ist sie zu erwarten und beschreibt den Verlauf der Fahrt.*\n",
        "| Monat | Sport | n | Effizienz (NP/HF) | Entkopplung (Median, Spanne) | Ø HF | HF-Erholung |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    )
    val notes = ArrayList<String>()

    for ((month, sports) in trend) {
        for ((sport, value) in asMap(sports)) {
            val entry = asMap(value)
            val label = if (sport == "running") "🏃 Lauf" else "🚴 Rad"
            val ef = if (Py.truthy(entry["efficiency_factor"])) RPy.fixedAny(entry["efficiency_factor"], 2) else "-"
            val hr = if (Py.truthy(entry["avg_hr"])) RPy.fixedAny(entry["avg_hr"], 0) else "-"
            val hrr = if (Py.truthy(entry["hrr"])) "${RPy.fixedAny(entry["hrr"], 0)} bpm" else "-"

            val dec = if (entry["decoupling"] == null) "-" else
                "${RPy.fixedAny(entry["decoupling"], 1)}% " +
                "(${RPy.fixedAny(entry["decoupling_min"], 0)} bis ${RPy.signedFixed(Py.num(entry["decoupling_max"])!!, 0)})"

            md.add("| $month | $label | ${Py.str(entry["sessions"])} | $ef | $dec | $hr | $hrr |")

            for (item in (Dyn.list(entry["decoupling_notable"]) ?: emptyList())) {
                val t = Dyn.list(item)!!
                val v = Py.num(t[0])!!
                val reason = if (v > 0) "Leistung fiel im Verlauf gegenüber der Herzfrequenz ab"
                else "Leistung stieg im Verlauf gegenüber der Herzfrequenz"
                notes.add("- **${Py.str(t[1])}** · ${Py.str(t[2]).replace("|", "-")}: " +
                    "${RPy.signedFixed(v, 1)} % — $reason")
            }
            for (item in (Dyn.list(entry["decoupling_discarded"]) ?: emptyList())) {
                val t = Dyn.list(item)!!
                notes.add("- **${Py.str(t[1])}** · ${Py.str(t[2]).replace("|", "-")}: " +
                    "${RPy.signedFixed(Py.num(t[0])!!, 1)} % — nicht in den Monatswert eingerechnet " +
                    "(Metrik bei sehr niedriger Intensität nicht aussagekräftig)")
            }
        }
    }

    if (notes.isNotEmpty()) {
        md.add("\n### Einheiten mit auffälliger Entkopplung\n")
        md.addAll(notes.distinct().sorted())
    }
    return md
}

/** Abschnitt „Belastungsbilanz je Monat“. */
fun mdLoadBalance(balance: Map<String, Any?>?): List<String> {
    if (balance.isNullOrEmpty()) return emptyList()

    val md = arrayListOf(
        "\n## 📊 Belastungsbilanz je Monat\n",
        "*CTL, ATL und Form vom letzten Tag des Monats; Rampenrate als Ø der täglichen " +
            "Werte (CTL heute minus CTL vor 7 Tagen).*\n",
        "| Monat | Einheiten | Rad / Lauf | Stunden | TSS | Distanz | Höhenmeter | CTL | ATL | Form (TSB) | Rampenrate (CTL/Woche) |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    )
    for ((month, value) in balance) {
        val entry = asMap(value)
        val hours = "${Py.fixed(Py.num(entry["duration_sec"])!! / 3600.0, 1)} h"
        val distance = if (Py.truthy(entry["distance_m"])) "${Py.fixed(Py.num(entry["distance_m"])!! / 1000.0, 0)} km" else "-"
        val elevation = if (Py.truthy(entry["elevation_gain_m"])) "${RPy.fixedAny(entry["elevation_gain_m"], 0)} m" else "-"
        val split = "${Py.str(entry["cycling_sessions"])} / ${Py.str(entry["running_sessions"])}"
        val ctl = orDash(entry["ctl_fitness"])
        val atl = orDash(entry["atl_fatigue"])
        val tsb = orDash(entry["form_tsb"])
        md.add("| $month | ${Py.str(entry["sessions"])} | $split | $hours | ${Py.str(entry["tss"])} | $distance | " +
            "$elevation | $ctl | $atl | $tsb | ${fmtNumber(entry["ramp_rate"], "+.1f")} |")
    }
    return md
}

/** Abschnitt „Intensitätsverteilung je Monat“ mit HF-Zonen, 3-Zonen-Anteil und Polarisationsindex. */
fun mdZoneDistribution(distribution: Map<String, Any?>?): List<String> {
    if (distribution.isNullOrEmpty()) return emptyList()

    val zoneIds = distribution.values.flatMap { asMap(asMap(it)["hr_zones_sec"]).keys }.toSet()
        .sortedWith(compareBy<String>({ zoneSortKey(it).first }, { it }))
    if (zoneIds.isEmpty()) return emptyList()

    val md = arrayListOf(
        "\n## 🎯 Intensitätsverteilung je Monat\n",
        "*HF-Zonen: Anteil der Herzfrequenz-Zonen (alle Einheiten). Rad-Leistung " +
            "3 Zonen: Z1+Z2 / Z3+Z4 / Z5–Z7 der summierten Leistungszonen. PI: " +
            "Polarisationsindex nach Treff et al. 2019 aus diesen drei Anteilen; " +
            "über 2,0 gilt als polarisiert, 0 heisst keine Zeit über Z4.*\n",
        "| Monat | " + zoneIds.joinToString(" | ") { "HF $it" } + " | Rad-Leistung 3 Zonen | PI (Leistung) |",
        "| :--- | " + zoneIds.joinToString(" | ") { ":---" } + " | :--- | :--- |",
    )
    for ((month, value) in distribution) {
        val entry = asMap(value)
        val zones = asMap(entry["hr_zones_sec"])
        val total = zones.values.map { Py.num(it)!! }.sumPy()
        if (total == 0.0) continue
        val cells = zoneIds.map { z -> "${RPy.fixed((Py.num(zones[z]) ?: 0.0) / total * 100.0, 0)}%" }
        val three = Dyn.list(entry["power_three_zone_pct"])
        val threeStr = if (!three.isNullOrEmpty()) three.joinToString("/") { RPy.fixed(Py.num(it)!!, 0) } + " %" else "-"
        val polVal = entry["polarization_index"]
        val pol = if (polVal != null) RPy.fixedAny(polVal, 2) else "-"
        md.add("| $month | " + cells.joinToString(" | ") + " | $threeStr | $pol |")
    }
    return md
}

/** Abschnitt „Schlüsseleinheiten“. */
fun mdKeySessions(sessions: List<Map<String, Any?>>?): List<String> {
    if (sessions.isNullOrEmpty()) return emptyList()
    val md = arrayListOf(
        "\n## 🏅 Schlüsseleinheiten\n",
        "| Datum | Sport | Einheit | Bedeutung | Kennwert |",
        "| :--- | :--- | :--- | :--- | :--- |",
    )
    for (entry in sessions) {
        val label = if (entry["sport"] == "running") "🏃 Lauf" else "🚴 Rad"
        val name = Py.str(pyGet(entry, "name", "")).replace("|", "-")
        md.add("| ${Py.str(entry["date"])} | $label | $name | ${Py.str(entry["reason"])} | ${Py.str(entry["detail"])} |")
    }
    return md
}

/** Einzelzeilen nur für den jüngsten Zeitraum; ältere Einheiten stecken in den Aggregaten. */
fun mdRecentActivities(sortedActivities: List<Map<String, Any?>>?, recentDays: Int): List<String> {
    if (sortedActivities.isNullOrEmpty()) return emptyList()

    val newest = Py.str(pyGet(sortedActivities[0], "date", "")).take(10)
    val newestDay = parseIsoDay(newest)
    val cutoff = if (newestDay != null) newestDay.minusDays(recentDays.toLong()).format(java.time.format.DateTimeFormatter.ISO_LOCAL_DATE) else ""

    val recent = sortedActivities.filter { Py.str(pyGet(it, "date", "")).take(10) >= cutoff }
    val older = sortedActivities.size - recent.size
    if (recent.isEmpty()) return emptyList()

    val md = arrayListOf("\n## 🏋️ Einheiten im Detail (letzte $recentDays Tage, ${recent.size} Einheiten)\n")
    if (older != 0) md.add("*$older ältere Einheiten sind in den Monatsauswertungen oben enthalten.*\n")

    md.add("| Datum | Sport | Einheit / Name | Dauer | Distanz | NP / Pace | Ø / Max HF | Ø TF / Drehmoment " +
        "| Arbeit / KH | TSS | IF | EF | Entkopplung | HF-Erh. | Gefühl/RPE |")
    md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |")

    for (act in recent) {
        val sm = asMap(act["session_metrics"])
        val dateStr = Py.str(pyGet(act, "date", "")).take(10)
        val name = Py.str(pyGet(act, "name", "Unbenannt")).replace("|", "-")
        val sportIcon = if (act["sport"] == "running") "🏃 Lauf" else "🚴 Rad"
        val distM = sm["distance_m"]

        val metric: String = if (act["sport"] == "running") {
            fmtPace(sm["avg_pace_sec_per_km"])
        } else {
            val npW = pyOr(sm["norm_power"], sm["avg_power"])
            if (Py.truthy(npW)) "${Py.str(npW)} W" else "-"
        }

        val rawIf = sm["intensity_factor"]
        val ef = sm["efficiency_factor"]
        val dec = sm["aerobic_decoupling"]
        val feel = sm["feel"]
        val rpe = sm["perceived_exertion"]
        val feelStr = if (feel != null || rpe != null)
            "${if (feel != null) Py.str(feel) else "-"}/${if (rpe != null) Py.str(rpe) else "-"}" else "-"
        val tss = sm["training_stress_score"]

        val durationText = RPy.formatDuration(sm["duration_sec"])
        val distText = if (Py.truthy(distM)) "${Py.fixed(Py.num(distM)!! / 1000.0, 1)} km" else "-"
        val ifText = if (rawIf != null) RPy.fixedAny(rawIf, 2) else "-"
        val efText = if (ef != null) RPy.fixedAny(ef, 2) else "-"
        val decText = if (dec != null) "${RPy.fixedAny(dec, 1)}%" else "-"
        md.add("| $dateStr | $sportIcon | $name | $durationText | $distText | $metric | ${fmtHrPair(sm)} " +
            "| ${fmtCadenceTorque(sm, act["sport"])} | ${fmtWorkCarbs(sm)} " +
            "| ${if (tss != null) Py.str(tss) else "-"} | $ifText " +
            "| $efText | $decText | ${strOr(sm["heart_rate_recovery"], "-")} | $feelStr |")
    }
    return md
}

/** Abschnitt „Erholung & Form“: Monatsmittel plus Phasen und Einzeltage mit gesenkter HRV. */
fun mdWellnessSummary(wellnessMap: Map<String, Any?>?): List<String> {
    val monthly = aggregateWellnessMonthly(wellnessMap)
    if (monthly.isEmpty()) return emptyList()

    val md = arrayListOf(
        "\n## 🛌 Erholung & Form (Monatsmittel aus ${wellnessMap?.size ?: 0} Tagen)\n",
        "| Monat | Tage | HRV Ø (min–max) | Ruhe-HF Ø | Schlaf Ø | Schlafscore | Stress Ø (1–4) | CTL | ATL | Form (TSB) |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    )
    for ((month, value) in monthly) {
        val entry = asMap(value)
        val hrv = if (entry["hrv_mean"] != null)
            "${RPy.fixedAny(entry["hrv_mean"], 0)} (${RPy.fixedAny(entry["hrv_min"], 0)}–${RPy.fixedAny(entry["hrv_max"], 0)})" else "-"
        val rhr = if (entry["resting_hr_mean"] != null) RPy.fixedAny(entry["resting_hr_mean"], 0) else "-"
        val sleep = if (entry["sleep_hours_mean"] != null) "${RPy.fixedAny(entry["sleep_hours_mean"], 1)} h" else "-"
        val score = if (entry["sleep_score_mean"] != null) RPy.fixedAny(entry["sleep_score_mean"], 0) else "-"
        // Stress ist die Befinden-Skala 1–4 (1 = kaum): ohne Nachkommastelle würden 1,4 und 2,4 zu 1 und 2.
        val stress = if (entry["stress_mean"] != null) RPy.fixedAny(entry["stress_mean"], 1) else "-"
        val ctl = if (entry["ctl_fitness"] != null) Py.str(entry["ctl_fitness"]) else "-"
        val atl = if (entry["atl_fatigue"] != null) Py.str(entry["atl_fatigue"]) else "-"
        val tsb = if (entry["form_tsb"] != null) Py.str(entry["form_tsb"]) else "-"
        md.add("| $month | ${Py.str(entry["days"])} | $hrv | $rhr | $sleep | $score | $stress | $ctl | $atl | $tsb |")
    }

    val phases = hrvTrendPhases(wellnessMap)
    if (phases.isNotEmpty()) {
        md.add("\n### 📉 Phasen mit gesenkter HRV (${phases.size})\n")
        md.add("*7-Tage-Mittel von ln rMSSD unter der eigenen Baseline − 1 SD (30 Tage " +
            "davor), nach Plews et al. 2012. Werte in ms zurückgerechnet. " +
            "Aussagekräftiger als Einzeltage.*\n")
        md.add("| Von | Bis | Tage | Tiefster 7-Tage-Wert | Baseline | Abweichung |")
        md.add("| :--- | :--- | :--- | :--- | :--- | :--- |")
        for (ph in phases) {
            md.add("| ${Py.str(ph["from"])} | ${Py.str(ph["to"])} | ${Py.str(ph["days"])} | ${Py.str(ph["lowest_ms"])} ms " +
                "| ${Py.str(ph["baseline_ms"])} ms | ${RPy.signedFixed(Py.num(ph["deviation_pct"])!!, 1)}% |")
        }
    }

    val anomalies = detectWellnessAnomalies(wellnessMap)
    if (anomalies.isNotEmpty()) {
        val total = countWellnessAnomalies(wellnessMap)
        val shown = if (total == anomalies.size) "$total Tage" else "$total Tage, hier die ${anomalies.size} deutlichsten"
        md.add("\n### ⚠️ Einzeltag-Ausreisser der HRV ($shown)\n")
        md.add("*HRV eines Tages mehr als eine Standardabweichung unter der Baseline der 30 " +
            "Kalendertage davor. Bauartbedingt trifft das etwa jeden sechsten Tag; " +
            "Einzeltage nur zusammen mit den Phasen oben deuten.*\n")
        md.add("| Datum | HRV | Baseline | Abweichung | Ruhe-HF | Schlaf | Notiz |")
        md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- |")
        for (entry in anomalies) {
            val sleep = if (Py.truthy(entry["sleep_hours"])) "${Py.str(entry["sleep_hours"])} h" else "-"
            val note = Py.str(pyOr(entry["comments"], "-")).replace("|", "-")
            md.add("| ${Py.str(entry["date"])} | ${Py.str(entry["hrv"])} | ${Py.str(entry["baseline"])} " +
                "| ${Py.str(entry["deviation_pct"])}% | ${strOr(entry["resting_hr"], "-")} | $sleep | $note |")
        }
    }
    return md
}

/** Markdown-Historie mit vorberechneten Trends für Google NotebookLM & Gemini. */
fun buildHistoryMarkdown(
    activitiesList: List<Map<String, Any?>>?,
    profile: Map<String, Any?>?,
    wellnessMap: Map<String, Any?>? = null,
    recentDays: Int = 60,
): String {
    val sorted = (activitiesList ?: emptyList()).sortedWith(compareByDescending<Map<String, Any?>> { Py.str(pyGet(it, "date", "")) })
    val cyc = asMap(profile?.get("cycling"))
    val run = asMap(profile?.get("running"))
    val weight = pyOr(cyc["weight_kg"], run["weight_kg"])

    val md = ArrayList<String>()
    md.add("# 🚴 Intervals.icu Trainings- & Erholungs-Historie (KI-Kalibrierung)")
    md.add("*Generiert für Google NotebookLM / Gemini*\n")

    // 1. Athleten-Profil
    md.add("## 👤 Athleten-Profil (tagesaktuell)")
    md.addAll(mdAthleteProfile(profile))

    md.addAll(historyReadingGuide())

    // 2. Bestwerte-Entwicklung
    md.addAll(mdMmpProgression(buildMmpProgression(sorted, weight, wellnessMap), weight))

    // 2b. Gewicht & Leistungsgewicht
    md.addAll(mdWeightProgression(buildWeightProgression(sorted, wellnessMap)))

    // 3. Aerobe Effizienz
    md.addAll(mdEfficiencyTrend(buildEfficiencyTrend(sorted)))

    // 4. Belastungsbilanz & Zonen
    md.addAll(mdLoadBalance(buildLoadBalance(sorted, wellnessMap)))
    md.addAll(mdZoneDistribution(buildZoneDistribution(sorted)))

    // 5. Schlüsseleinheiten
    md.addAll(mdKeySessions(selectKeySessions(sorted)))

    // 6. Einheiten im Detail (nur der jüngste Zeitraum)
    md.addAll(mdRecentActivities(sorted, recentDays))

    // 7. Erholung verdichtet
    md.addAll(mdWellnessSummary(wellnessMap))

    return md.joinToString("\n") + "\n"
}
