package de.ergcockpit.report

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Py
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

// Quick-Export, Detailarchiv und Einheiten-Blöcke (intervals_analysis.py Zeilen 2547–3333).

/** Ein Befindensfeld der Readiness-App: Wellness-Schlüssel, Spaltentitel, Wörter für 1–4. */
data class BefindenField(val key: String, val label: String, val words: List<String>)

/**
 * Befinden aus der Readiness-App (intervals.icu-Wellness, 1–4, 1 = bestens), Wörter wie dort.
 * `sleepQuality` ist der Schlafscore der Uhr und gehört nicht dazu. Gegenstück in der Python-App:
 * `BEFINDEN_FIELDS` in intervals_analysis.py.
 */
val BEFINDEN_FIELDS: List<BefindenField> = listOf(
    BefindenField("fatigue", "Müdigkeit", listOf("frisch", "normal", "müde", "erschöpft")),
    BefindenField("soreness", "Muskelkater", listOf("keiner", "leicht", "deutlich", "stark")),
    BefindenField("stress", "Stress", listOf("kaum", "normal", "hoch", "sehr hoch")),
    BefindenField("mood", "Stimmung", listOf("sehr gut", "gut", "mäßig", "schlecht")),
    BefindenField("motivation", "Motivation", listOf("sehr hoch", "hoch", "mittel", "gering")),
    BefindenField("injury", "Beschwerden", listOf("keine", "leicht", "deutlich", "verletzt")),
)

/** „2 – normal“: Wert und Wort; alles außerhalb von 1–4 nur als Rohwert. */
fun befindenText(field: String, value: Any?): String {
    val words = BEFINDEN_FIELDS.firstOrNull { it.key == field }?.words
    val n = Py.num(value)
    if (words != null && n != null && n == Math.floor(n) && n >= 1.0 && n <= 4.0) {
        return "${n.toInt()} – ${words[n.toInt() - 1]}"
    }
    return Py.str(value)
}

/**
 * Tabelle „Erholungs- & Form-Kontext“ für die Tage rund um die exportierten Einheiten.
 * Befinden steht nur in Spalten, die im Fenster mindestens einen Wert haben; leere Tage zeigen „-“.
 * Die Skala steht einmal unter der Tabelle, nur wenn Befinden vorkommt.
 */
fun mdWellnessContext(wellnessMap: Map<String, Any?>, sortedActivities: List<Map<String, Any?>>): List<String> {
    val sortedWellness = wellnessWindow(wellnessMap, sortedActivities)
    val fields = BEFINDEN_FIELDS.filter { f -> sortedWellness.any { (_, w) -> w[f.key] != null } }
    val head = listOf("Datum", "Gewicht", "Schlaf", "HRV", "Ruhe-HF", "SpO2", "CTL (Fitness)", "ATL (Ermüdung)",
        "Form (TSB)") + fields.map { it.label } + listOf("Notiz")
    val md = arrayListOf(
        "## 🛌 Erholungs- & Form-Kontext (${sortedWellness.size} Tage)",
        "| " + head.joinToString(" | ") + " |",
        "|" + " :--- |".repeat(head.size),
    )

    for ((d, w) in sortedWellness) {
        val slVal = w["sleep_hours"]
        val score = w["sleep_score"]
        val sl = if (slVal != null) {
            if (score != null) "${Py.str(slVal)}h (Score ${Py.str(score)})" else "${Py.str(slVal)}h"
        } else "-"
        val spo2 = if (w["spO2"] != null) "${Py.str(w["spO2"])}%" else "-"
        val cells = arrayListOf(d, formatDayWeight(w), sl, strDefault(w, "hrv", "-"), strDefault(w, "resting_hr", "-"), spo2,
            strDefault(w, "ctl_fitness", "-"), strDefault(w, "atl_fatigue", "-"), strDefault(w, "form_tsb", "-"))
        fields.forEach { f -> cells.add(if (w[f.key] != null) befindenText(f.key, w[f.key]) else "-") }
        val notes = ArrayList<String>()
        if (w["readiness"] != null) notes.add("Readiness: ${Py.str(w["readiness"])}")
        if (Py.truthy(w["comments"])) notes.add(Py.str(w["comments"]))
        cells.add(if (notes.isNotEmpty()) notes.joinToString("; ") else "-")
        md.add("| " + cells.joinToString(" | ") + " |")
    }

    if (fields.isNotEmpty()) {
        md.add("")
        md.add("Befinden = Selbsteinschätzung 1–4, 1 = bestens: " +
            fields.joinToString("; ") { "${it.label} ${it.words.joinToString("/")}" })
    }
    md.add("\n---\n")
    return md
}

/** `str(m.get(key, default))`: Default nur bei fehlendem Schlüssel, sonst Python-Text (auch „None“). */
internal fun strDefault(m: Map<String, Any?>, key: String, default: String): String =
    if (m.containsKey(key)) Py.str(m[key]) else default

/** `f"{p//60}:{p%60:02d}/km"` für eine ganzzahlige Pace in sek/km. */
internal fun clockPerKm(v: Any?): String {
    val p = Py.round(Py.num(v) ?: 0.0)
    return "${RPy.floorDiv(p, 60)}:${RPy.pad2(RPy.floorMod(p, 60))}/km"
}

/** Wellness-Tage rund um die exportierten Einheiten, chronologisch sortiert. */
fun wellnessWindow(wellnessMap: Map<String, Any?>?, activities: List<Map<String, Any?>>, daysAround: Int = 7): List<Pair<String, Map<String, Any?>>> {
    val all = (wellnessMap ?: emptyMap()).entries.sortedBy { it.key }.map { it.key to asMap(it.value) }
    val dates = activities.filter { Py.truthy(it["date"]) }.map { Py.str(it["date"]).take(10) }
    if (dates.isEmpty()) return all
    val minDay = parseIsoDay(dates.min()) ?: return all
    val oldest = minDay.minusDays(daysAround.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
    val newest = dates.max()
    return all.filter { (d, _) -> oldest <= d.take(10) && d.take(10) <= newest }
}

/** Lesehilfe am Anfang des Quick-Exports bzw. Detailarchivs. */
fun quickReadingGuide(hasReference: Boolean, referenceDays: Int): List<String> {
    val guide = arrayListOf(
        "\n## 🧭 Lesehilfe für die Analyse\n",
        "- **NP / IF / TSS**: gewichtete Leistung, Intensität relativ zur Schwelle, " +
            "Belastungsumfang der Einheit.",
        "- **Effizienzfaktor (EF = NP/HF)**: Leistung je Herzschlag — höher ist besser.",
        "- **Entkopplung**: Auseinanderdriften von Leistung und Herzfrequenz im Verlauf. " +
            "Bei **gleichmässig gefahrenen** Einheiten gilt unter ~5 % als gute aerobe " +
            "Haltbarkeit; höhere Werte deuten dort auf Ermüdung, Hitze oder zu hohes " +
            "Anfangstempo. Bei stark wechselnder Leistung — Gruppenausfahrt mit " +
            "Führungsarbeit, Rennen, Intervalle — ist ein hoher Wert dagegen normal und " +
            "beschreibt die Pacing-Struktur. Die Pacing-Phasen weiter unten zeigen, welcher " +
            "Fall vorliegt.",
        "- **Pacing-Phasen**: gleiche Zeitabschnitte der Einheit. Fallende Leistung bei " +
            "steigender Herzfrequenz zeigt Ermüdung im Verlauf.",
        "- **Verlaufsprofil**: verdichteter Zeitverlauf von Leistung und Herzfrequenz, " +
            "um Einbrüche und Drift sichtbar zu machen.",
        "- **Form (TSB = CTL − ATL)**: In den Tageswerten von Intervals.icu ist das " +
            "Training des Tages bereits enthalten. „Form vor der Einheit“ nennt deshalb " +
            "den Vortag, also den Zustand beim Start.",
        "- **Zeiten draussen**: Phasen, Efforts und Verlauf beruhen auf den " +
            "Sekundendaten; Pausen fehlen darin. Bei Fahrten draussen sind das " +
            "Bewegungszeiten, nicht Uhrzeiten.",
        "- **Heuristiken**: Effort-Erkennung (ab 88 % FTP bzw. 90 % Schwelle, ab 20 s) " +
            "und die Plausibilitätsgrenze der Entkopplung (±50 %) sind Faustregeln der " +
            "App, keine Normwerte.",
    )
    if (hasReference) {
        guide.add("- **Einordnung**: Vergleich mit den letzten $referenceDays Tagen aus dem " +
            "lokalen Verlauf. Rang 1 bedeutet bester Wert im Vergleichszeitraum.")
    } else {
        guide.add("- *Hinweis: Es liegt kein lokaler Verlauf zum Vergleich vor — die Werte " +
            "stehen daher ohne Bezugsgrösse. Nach einer Historien-Synchronisierung " +
            "enthält der Export zusätzlich eine Einordnung.*")
    }
    return guide
}

/** Lesehilfe für das Detailarchiv. */
fun detailReadingGuide(referenceDays: Int): List<String> = listOf(
    "## 🗂 Aufbau dieser Datei\n",
    "- Jede Einheit steht einzeln, mit denselben Blöcken wie im Quick-Export. Ihre " +
        "Überschrift beginnt mit dem Datum (JJJJ-MM-TT), damit sich Einheiten gezielt " +
        "finden und vergleichen lassen, etwa „Vergleiche die Einheit vom 2026-12-10 mit " +
        "der vom 2026-11-12“.",
    "- Für Trends über Monate ist die Historie (`gemini_training_history.md`) die " +
        "bessere Quelle; diese Datei liefert die Einzelheiten.",
    "- Das Profil oben ist tagesaktuell. FTP und Gewicht, die für eine Einheit " +
        "galten, stehen in ihrer Kennzahlentabelle (Stand am Trainingstag).",
    "- Die Einordnung jeder Einheit vergleicht mit den $referenceDays Tagen davor.",
)

/** Kompakte Vergleichstabelle, wenn mehrere Einheiten auf einmal exportiert werden. */
fun mdMultiActivitySummary(activities: List<Map<String, Any?>>): List<String> {
    if (activities.size <= 1) return emptyList()
    val lines = arrayListOf(
        "## 📋 Vergleichende Übersicht der exportierten Einheiten\n",
        "| Datum | Einheit | Sport | Dauer | Distanz | Ø / NP / Pace | Ø / Max HF | Ø TF / Drehmoment " +
            "| Arbeit / KH | TSS | IF | EF | Drift |",
        "| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |",
    )
    for (act in activities) {
        val d = Py.str(pyGet(act, "date", "")).take(10)
        val nm = Py.str(pyGet(act, "name", "Unbenannt")).replace("|", "-")
        val sp = if (act["sport"] == "running") "🏃 Lauf" else "🚴 Rad"
        val sm = asMap(act["session_metrics"])
        val dur = RPy.formatDuration(sm["duration_sec"])
        val distM = sm["distance_m"]
        val dist = if (Py.truthy(distM)) "${Py.fixed(Py.num(distM)!! / 1000.0, 1)} km" else "-"

        val perf: String = if (act["sport"] == "running") {
            val p = sm["avg_pace_sec_per_km"]
            val pStr = if (Py.truthy(p)) clockPerKm(p) else "-"
            val gap = sm["gap_pace_sec_per_km"]
            val gapStr = if (Py.truthy(gap)) "GAP ${clockPerKm(gap)}" else ""
            if (gapStr.isNotEmpty()) "$pStr ($gapStr)" else pStr
        } else {
            val w = sm["avg_power"]
            val wStr = if (Py.truthy(w)) "${Py.str(w)} W" else "-"
            val npW = sm["norm_power"]
            val npStr = if (Py.truthy(npW)) "NP ${Py.str(npW)} W" else ""
            if (npStr.isNotEmpty()) "$wStr ($npStr)" else wStr
        }

        val tss = sm["training_stress_score"]?.let { Py.str(it) } ?: "-"
        val rawIf = sm["intensity_factor"]
        val ifStr = if (rawIf != null) RPy.fixedAny(rawIf, 2) else "-"
        val ef = sm["efficiency_factor"]
        val efStr = if (ef != null) RPy.fixedAny(ef, 2) else "-"
        val dec = sm["aerobic_decoupling"]
        val decStr = if (dec != null) RPy.signedFixed(Py.num(dec)!!, 1) + "%" else "-"

        lines.add("| $d | **$nm** | $sp | $dur | $dist | $perf | ${fmtHrPair(sm)} " +
            "| ${fmtCadenceTorque(sm, act["sport"])} | ${fmtWorkCarbs(sm)} " +
            "| $tss | $ifStr | $efStr | $decStr |")
    }
    lines.add("\n---\n")
    return lines
}

/** Zeitpunkt-Zeile der Form vor der Einheit: CTL/ATL/TSB des Vortages. Leer ohne TSB. */
fun formBefore(activity: Map<String, Any?>, wellnessMap: Map<String, Any?>?): Map<String, Any?> {
    if (wellnessMap.isNullOrEmpty()) return emptyMap()
    val day = parseIsoDay(Py.str(pyGet(activity, "date", "")).take(10)) ?: return emptyMap()
    val prev = asMap(wellnessMap[day.minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE)])
    if (prev["form_tsb"] == null) return emptyMap()
    return linkedMapOf("ctl" to prev["ctl_fitness"], "atl" to prev["atl_fatigue"], "tsb" to prev["form_tsb"])
}

fun mdFormBefore(activity: Map<String, Any?>, wellnessMap: Map<String, Any?>?): List<String> {
    val form = formBefore(activity, wellnessMap)
    if (form.isEmpty()) return emptyList()
    return listOf("- **Form vor der Einheit (Vortag)**: TSB ${Py.str(form["tsb"])} " +
        "(CTL ${Py.str(form["ctl"])}, ATL ${Py.str(form["atl"])})\n")
}

/** Erholungszustand am Trainingstag im Verhältnis zur eigenen Baseline. */
fun mdRecoveryState(activity: Map<String, Any?>, wellnessMap: Map<String, Any?>?): List<String> {
    val recovery = asMap(activity["recovery_context"])
    if (recovery.isEmpty()) return emptyList()

    val dateKey = Py.str(pyGet(activity, "date", "")).take(10)
    val rows = ArrayList<String>()

    for (field in listOf(
        RecoveryField("hrv", "HRV", "", true),
        RecoveryField("resting_hr", "Ruhe-HF", " bpm", false),
        RecoveryField("sleep_hours", "Schlaf", " h", true),
    )) {
        val (fieldKey, label, unit, higherIsBetter) = field
        val raw = recovery[fieldKey]
        val value = pyNumIncBool(raw) ?: continue

        val baseline = wellnessBaseline(wellnessMap, dateKey, fieldKey)
        if (Py.truthy(baseline["mean"])) {
            val mean = Py.num(baseline["mean"])!!
            val deltaPct = (value - mean) / mean * 100.0
            val spread = Py.num(baseline["stdev"]) ?: 0.0
            val verdict = if (spread != 0.0 && Math.abs(value - mean) > spread) {
                // Für alle drei Kennwerte gleich: Richtung plus Wertung.
                val higher = value > mean
                val favourable = higher == higherIsBetter
                (if (higher) "auffällig hoch" else "auffällig niedrig") +
                    (if (favourable) " (eher günstig)" else " (ungünstig)")
            } else {
                "im Normalbereich"
            }
            rows.add("| **$label** | ${Py.str(raw)}$unit | ${Py.fixed(mean, 1)}$unit " +
                "(${Py.str(baseline["days"])} Tage) | ${RPy.signedFixed(deltaPct, 1)}% | $verdict |")
        } else {
            rows.add("| **$label** | ${Py.str(raw)}$unit | – | – | keine Baseline verfügbar |")
        }
    }

    if (rows.isEmpty()) return emptyList()
    return listOf("### 🛌 Erholungszustand am Trainingstag\n",
        "| Kennwert | Am Tag | Baseline | Abweichung | Einordnung |",
        "| :--- | :--- | :--- | :--- | :--- |") + rows + listOf("")
}

/** Ein Kennwert des Erholungsblocks; [higherIsBetter] bestimmt die Wertung. */
private data class RecoveryField(val key: String, val label: String, val unit: String, val higherIsBetter: Boolean)

/** Stellt die Einheit gegen den vorangegangenen Vergleichszeitraum. */
fun mdReferenceContext(reference: Map<String, Any?>?): List<String> {
    if (reference.isNullOrEmpty()) return emptyList()

    val days = reference["days"]
    val sessions = Py.num(reference["sessions"])!!.toLong()
    val lowerIsBetter = reference["sport"] == "running"

    val md = arrayListOf(
        "### 🎯 Einordnung (Referenz: ${Py.str(days)} Tage, $sessions Einheiten)\n",
        "| Kennzahl | Diese Einheit | Bester Wert im Zeitraum | Einordnung |",
        "| :--- | :--- | :--- | :--- |",
    )

    fun fmt(v: Any?): String = if (lowerIsBetter) fmtPace(v) else "${Py.str(v)} W"

    for (row in Dyn.list(reference["curve"]) ?: emptyList()) {
        val r = asMap(row)
        val own = r["own"]
        val best = r["best"]
        if (own == null) continue
        val ownStr = fmt(own)
        val ownN = Py.num(own)!!
        if (best == null || ownN <= 0 || Py.num(best)!! <= 0) {
            md.add("| ${Py.str(r["duration"])} | $ownStr | – | erster Wert im Zeitraum |")
            continue
        }
        val bestN = Py.num(best)!!
        val ratio = if (lowerIsBetter) bestN / ownN * 100.0 else ownN / bestN * 100.0
        val marker = if (if (lowerIsBetter) ownN < bestN else ownN > bestN) " 🏆 neuer Bestwert" else ""
        md.add("| ${Py.str(r["duration"])} | $ownStr | ${fmt(best)} (${Py.str(r["best_date"])}) " +
            "| ${RPy.fixed(ratio, 0)} % des Bestwerts$marker |")
    }

    val formatters: List<Triple<String, String, (Any?) -> String>> = listOf(
        Triple("tss", "TSS", { v: Any? -> RPy.fixed(Py.num(v)!!, 0) }),
        Triple("efficiency_factor", "Effizienz (NP/HF)", { v: Any? -> RPy.fixed(Py.num(v)!!, 2) }),
        Triple("duration_sec", "Dauer", { v: Any? -> RPy.formatDuration(v) }),
    )
    for ((key, label, formatter) in formatters) {
        val entry = asMap(reference[key])
        val own = entry["own"]
        val mean = entry["mean"]
        val rank = entry["rank"]
        if (own == null || mean == null) continue
        val rankStr = if (Py.truthy(rank)) "Rang ${Py.str(rank)} von ${sessions + 1}" else "–"
        md.add("| $label | ${formatter(own)} | Ø ${formatter(mean)} | $rankStr |")
    }

    md.add("")
    return md
}

/** Verdichteter Zeitverlauf von Leistung/Pace und Herzfrequenz. */
fun mdSeriesProfile(deep: Map<String, Any?>?): List<String> {
    val d = deep ?: emptyMap()
    // Frisch abgerufen liegt die Zeitreihe vor; im Cache nur das verdichtete Profil.
    val series = listOf(d["power_timeseries"], d["pace_timeseries"], d[SERIES_PROFILE_KEY])
        .firstOrNull { Py.truthy(it) }
    val condensed = condenseSeries(Dyn.list(series)?.map { asMap(it) }, SERIES_PROFILE_POINTS)
    if (condensed.size < 4) return emptyList()

    val isPace = condensed.any { it.containsKey("pace") }
    val valueLabel = if (isPace) "Pace" else "Leistung"

    val md = arrayListOf(
        "#### Verlaufsprofil (${condensed.size} Stützpunkte, $valueLabel & Herzfrequenz)\n",
        "| Zeit | Wert | HF | Zeit | Wert | HF |",
        "| :--- | :--- | :--- | :--- | :--- | :--- |",
    )

    fun cell(point: Map<String, Any?>?): String {
        if (point == null) return "| | |"
        val timeStr = RPy.formatTimeOffset(point["t"])
        val value = if (isPace) {
            if (Py.truthy(point["pace"])) fmtPace(point["pace"]) else "-"
        } else {
            if (point["w"] != null) "${Py.str(point["w"])} W" else "-"
        }
        val hr = point["hr"]
        return "| $timeStr | $value | ${if (hr != null) Py.str(hr) else "-"}"
    }

    // Zwei Spaltenpaare nebeneinander halbieren die Zeilenzahl bei gleichem Inhalt.
    val half = (condensed.size + 1) / 2
    for (i in 0 until half) {
        val left = condensed[i]
        val right = if (i + half < condensed.size) condensed[i + half] else null
        md.add("${cell(left)} ${cell(right)} |")
    }
    md.add("")
    return md
}

/** Tabellenzeilen für DFA α1, HRVT1-Schätzung und Atemfrequenz (Python `_md_hrv_rows`); leer ohne diese Streams. */
internal fun mdHrvRows(sm: Map<String, Any?>): List<String> {
    val rows = ArrayList<String>()
    val valid = sm["dfa_a1_valid_sec"]
    if (sm["dfa_a1_avg"] != null && Py.truthy(valid)) {
        val dfaCell = "${fmtNumber(sm["dfa_a1_avg"], ".2f")} (${RPy.formatDuration(valid)} gültig)"
        val zoneCell = "${RPy.formatDuration(sm["dfa_a1_above_hrvt1_sec"])} / ${RPy.formatDuration(sm["dfa_a1_below_hrvt2_sec"])}"
        rows.add("| **DFA α1 Ø (Messzeit)** | $dfaCell | **Zeit α1 > 0,75 / < 0,5** | $zoneCell |")
    }
    val parts = ArrayList<String>()
    sm["hrvt1_hr"]?.let { parts.add("${Py.str(it)} bpm") }
    sm["hrvt1_power"]?.let { parts.add("${Py.str(it)} W") }
    val resp = sm["respiration_avg"]
    if (parts.isNotEmpty() || resp != null) {
        val thrCell = if (parts.isNotEmpty()) parts.joinToString(" / ") else "-"
        val respCell = if (resp != null) "${fmtNumber(resp, ".1f")} / ${fmtNumber(sm["respiration_max"], ".1f")} pro min" else "-"
        rows.add("| **HRVT1-Schätzung (α1 = 0,75)** | $thrCell | **Atemfrequenz Ø / Max** | $respCell |")
    }
    return rows
}

/** Markdown-Block einer einzelnen Einheit (Quick-Export, Detailarchiv). */
fun mdActivityBlock(
    act: Map<String, Any?>,
    idx: Int,
    profile: Map<String, Any?>?,
    wellnessMap: Map<String, Any?>?,
    historyActivities: List<Map<String, Any?>>?,
    referenceDays: Int = 90,
    titleStyle: String = "quick",
): List<String> {
    val md = ArrayList<String>()
    val prof = profile ?: emptyMap()
    val cyc = asMap(prof["cycling"])
    val run = asMap(prof["running"])
    val actId = strDefault(act, "id", "-")
    val dateStr = Py.str(pyGet(act, "date", "")).take(19).replace("T", " ")
    val name = Py.str(pyGet(act, "name", "Unbenannt"))
    val sport = pyGet(act, "sport", "cycling")
    val sportIcon = if (sport == "running") "🏃 Laufsport" else "🚴 Radsport"
    val sm = asMap(pyGet(act, "session_metrics", emptyMap<String, Any?>()))
    val deep = asMap(act["deep_analysis"])

    val modeStr = if (sm["trainer"] == true) "Indoor / Smart Trainer" else "Outdoor"

    if (titleStyle == "detail") {
        md.add("## ${Py.str(pyGet(act, "date", "")).take(10)} · $sportIcon · $name")
    } else {
        md.add("## $sportIcon Einheit $idx: $name ($dateStr)")
    }
    md.add("*ID: `$actId` | Typ: ${Py.str(pyGet(act, "type", "Ride"))} | Modus: $modeStr | Quelle: intervals.icu*\n")
    if (Py.truthy(act[DEEP_MISSING_FLAG])) {
        md.add("> ⚠ Tiefenanalyse unvollständig: Die Sekundendaten waren beim Abruf nicht " +
            "erreichbar. Der nächste Export holt sie nach.\n")
    } else if (titleStyle == "detail" && !hasFullDepth(act)) {
        md.add("> Nur Kennzahlen, Zonen und Intervalle: Für diese Einheit liegt noch keine " +
            "Sekundenauswertung vor (Phasen, Efforts, Verlauf).\n")
    }

    // A. Kontext, Notizen & subjektives Feedback
    val desc = act["description"]
    val feel = sm["feel"]
    val rpe = sm["perceived_exertion"]
    val ctx = asMap(act["context_factors"])

    val hasContextBlock = Py.truthy(desc) || feel != null || rpe != null || ctx.isNotEmpty()
    if (hasContextBlock) {
        md.add("### 📋 Kontext, Feedback & Besonderheiten")
        if (Py.truthy(desc)) md.add("- **Beschreibung / Notiz**: ${Py.str(desc)}")
        if (feel != null || rpe != null) {
            val feelStr = if (feel != null) "${Py.str(feel)}/5" else "-"
            val rpeStr = if (rpe != null) "${Py.str(rpe)}/10 (RPE)" else "-"
            md.add("- **Subjektives Empfinden**: Gefühl: $feelStr | Belastung: $rpeStr")
        }
        if (ctx.isNotEmpty()) {
            val tagList = Dyn.list(ctx["tags"]) ?: emptyList()
            val tags = if (Py.truthy(ctx["tags"])) tagList.joinToString(", ") { Py.str(it) } else "Keine"
            val ctxNote = if (Py.truthy(ctx["note"])) " (Notiz: ${Py.str(ctx["note"])})" else ""
            md.add("- **HRV-Kontextfaktoren**: $tags$ctxNote")
        }
        md.add("")
    }

    // A2. Erholungszustand am Trainingstag, relativ zur eigenen Baseline
    md.addAll(mdRecoveryState(act, wellnessMap))
    md.addAll(mdFormBefore(act, wellnessMap))

    // B. Physiologische Kennzahlen-Tabelle
    md.add("### 📊 Physiologische Kennzahlen & Belastungsmetriken")
    val durS = orZero(sm["duration_sec"])
    val durStr = "${RPy.formatDuration(durS)} (${Py.str(durS)} s)"
    val distM = sm["distance_m"]
    val distStr = if (Py.truthy(distM)) "${Py.fixed(Py.num(distM)!! / 1000.0, 2)} km" else "-"

    val eg = sm["elevation_gain_m"]
    val el = sm["elevation_loss_m"]
    val elevStr = if (eg != null && el != null) "+${Py.num(eg)!!.toLong()} m / -${Py.num(el)!!.toLong()} m"
    else if (eg != null) "+${Py.num(eg)!!.toLong()} m" else "-"

    val cal = sm["calories"]
    val carbs = sm["carbs_used_g"]
    var calStr = if (Py.truthy(cal) && Py.truthy(carbs)) "${Py.str(cal)} kcal / ${Py.str(carbs)} g Carbs"
    else if (Py.truthy(cal)) "${Py.str(cal)} kcal" else "-"
    // Mechanische Arbeit (kJ) vorneweg: gemessen, sonst aus Ø Leistung × Zeit genähert (≈)
    val work = fmtWork(sm)
    val energyLabel = if (work != null) "Arbeit / Energie / Carbs" else "Energie / Carbs"
    if (work != null) calStr = if (calStr != "-") "$work · $calStr" else work

    val avgHr = strOr(sm["avg_hr"], "-")
    val maxHr = strOr(sm["max_hr"], "-")
    val hrr = sm["heart_rate_recovery"]
    val hrrStr = if (Py.truthy(hrr)) "${Py.str(hrr)} bpm (1 min)" else "-"

    val tssRaw = sm["training_stress_score"]
    val tss = if (tssRaw != null) Py.str(tssRaw) else "-"
    val rawIf = sm["intensity_factor"]
    val ifStr = fmtNumber(rawIf, ".2f")
    val viStr = fmtNumber(sm["variability_index"], ".2f")
    val efStr = fmtNumber(sm["efficiency_factor"], ".2f")
    val dec = sm["aerobic_decoupling"]
    var decStr = fmtNumber(dec, ".1f", "%")
    if (decStr != "-" && Math.abs(Py.num(dec)!!) > DECOUPLING_PLAUSIBLE_RANGE) {
        // Gleiche Grenze wie in der Historie: so ein Wert ist ein Messartefakt.
        decStr += " (unplausibel, Messartefakt)"
    }
    val jFtp = sm["joules_above_ftp"]
    val jStr = if (Py.truthy(jFtp)) "${Py.fixed(Py.num(jFtp)!! / 1000.0, 1)} kJ" else "-"

    md.add("| Metrik | Wert | Metrik | Wert |")
    md.add("| :--- | :--- | :--- | :--- |")
    md.add("| **Dauer (in Bewegung)** | $durStr | **Distanz** | $distStr |")
    md.add("| **Höhenmeter (+ / -)** | $elevStr | **$energyLabel** | $calStr |")

    if (sport == "running") {
        val pSec = sm["avg_pace_sec_per_km"]
        val paceStr = if (Py.truthy(pSec)) clockPerKm(pSec) else "-"
        val gapSec = sm["gap_pace_sec_per_km"]
        val gapStr = if (Py.truthy(gapSec)) clockPerKm(gapSec) else "-"
        val spm = strOr(sm["avg_cadence_spm"], "-")
        val stride = if (Py.truthy(sm["avg_stride_m"])) "${RPy.fixedAny(sm["avg_stride_m"], 2)} m" else "-"

        md.add("| **Ø Pace** | $paceStr | **GAP Pace (Steigungsbereinigt)** | $gapStr |")
        md.add("| **Schrittfrequenz (SPM)** | $spm spm | **Schrittlänge** | $stride |")
        if (Py.truthy(sm["avg_power"])) {
            md.add("| **Lauf-Leistung (Stryd Ø/NP)** | ${Py.str(sm["avg_power"])} W / ${strDefault(sm, "norm_power", "-")} W " +
                "| **Training Stress (TSS / IF)** | $tss / $ifStr |")
        } else {
            md.add("| **Training Stress (TSS / IF)** | $tss / $ifStr | **Effizienzfaktor (EF)** | $efStr |")
        }
    } else {
        val avgW = strOr(sm["avg_power"], "-")
        val npW = strOr(sm["norm_power"], "-")
        val cad = strOr(sm["avg_cadence"], "-")
        var trq = if (Py.truthy(sm["avg_torque"])) "${RPy.fixedAny(sm["avg_torque"], 1)} Nm" else "-"
        if (trq == "-") {
            // Intervals.icu liefert kein Ø-Drehmoment; beim Schreiben genähert, damit auch bereits
            // gespeicherte Einheiten es zeigen.
            val est = derivedTorque(sm["avg_power"], sm["avg_cadence"])
            if (est != null && est != 0.0) trq = "${RPy.fixed(est, 1)} Nm (aus Ø Leistung/TF berechnet)"
        }

        md.add("| **Ø Leistung (Avg Power)** | $avgW W | **Gewichtete Leistung (NP)** | $npW W |")
        md.add("| **Intensitätsfaktor (IF)** | $ifStr | **Training Stress Score (TSS)** | $tss |")
        md.add("| **Variabilitätsindex (VI)** | $viStr | **Effizienzfaktor (EF)** | $efStr |")
        md.add("| **Ø Trittfrequenz / Drehmoment** | $cad rpm / $trq | **Joules > FTP** | $jStr |")
    }

    md.add("| **Ø Herzfrequenz / Max HF** | $avgHr bpm / $maxHr bpm | **Herzerholung (HRR)** | $hrrStr |")
    md.add("| **Aerobe Entkopplung (Pw:HR)** | $decStr | **W'bal Entleerung** | ${strDefault(sm, "max_wbal_depletion", "-")} J |")
    md.addAll(mdHrvRows(sm))

    // Bezugswerte am Trainingstag: FTP (drinnen/draussen) und Tagesgewicht.
    val actFtp = activityFtp(act, prof)
    val actWeight = activityWeight(act, prof, wellnessMap)
    val env = if (sport == "running") "Lauf" else if (isIndoor(act)) "drinnen" else "draussen"
    var ftpCell = if (Py.truthy(actFtp)) "${Py.str(actFtp)} W ($env)" else "-"
    if (Py.truthy(sm["eftp_w"])) ftpCell += " · eFTP ${Py.str(sm["eftp_w"])} W"
    val refPower = pyOr(sm["norm_power"], sm["avg_power"])
    val weightCell = if (Py.truthy(actWeight)) {
        val wkg = if (Py.truthy(refPower)) {
            " · ${if (Py.truthy(sm["norm_power"])) "NP" else "Ø"} ${RPy.fixed(Py.num(refPower)!! / Py.num(actWeight)!!, 2)} W/kg"
        } else ""
        "${RPy.fixedAny(actWeight, 1)} kg$wkg"
    } else "-"
    md.add("| **FTP am Trainingstag** | $ftpCell | **Tagesgewicht** | $weightCell |")

    // Kennzahlen, die bislang extrahiert, aber nie ausgegeben wurden.
    val peakW = sm["max_power"]
    val peakStr = if (Py.truthy(peakW)) "${Py.str(peakW)} W" else "-"
    val pol = sm["polarization_index"]
    val polStr = if (pol != null) RPy.fixedAny(pol, 2) else "-"
    val elapsed = sm["elapsed_time_sec"]
    val standStr = if (Py.truthy(elapsed) && Py.truthy(durS) && Py.num(elapsed)!! > Py.num(durS)!!) {
        val standstill = RPy.subAny(elapsed, durS)
        "${RPy.formatDuration(standstill)} (${RPy.fixed(Py.num(standstill)!! / Py.num(elapsed)!! * 100.0, 0)}% der Gesamtzeit)"
    } else "-"
    md.add("| **Spitzenleistung (Peak)** | $peakStr | **Polarisierungsindex** | $polStr |")
    md.add("| **Gesamtzeit inkl. Pausen** | ${if (Py.truthy(elapsed)) RPy.formatDuration(elapsed) else "-"} | **Standzeit** | $standStr |")

    // Coasting / Freilauf-Statistik (für Radsport)
    val coasting = asMap(deep["coasting_stats"])
    if (coasting.isNotEmpty()) {
        val pedM = RPy.formatDuration(coasting["pedaling_sec"])
        val cstM = RPy.formatDuration(coasting["coasting_sec"])
        md.add("| **Tretzeit vs. Freilauf (Rollen)** | $pedM (${strDefault(coasting, "pedaling_pct", "None")}%) / " +
            "$cstM (${strDefault(coasting, "coasting_pct", "None")}%) | **Umgebung** | ${ENV_LABELS.getValue(env)} |")
    }
    md.add("")

    // B2. Einordnung gegen die letzten Wochen
    md.addAll(mdReferenceContext(buildReferenceContext(act, historyActivities, referenceDays)))

    // C. Zonen-Verteilungen (Power & HF)
    val pwZones = asMap(sm["power_zones_sec"])
    val hrZones = asMap(sm["hr_zones_sec"])
    val paceZones = asMap(sm["pace_zones_sec"])

    if (pwZones.isNotEmpty() || hrZones.isNotEmpty() || paceZones.isNotEmpty()) {
        val actBounds = asMap(act["zone_bounds"])
        val sportProfile = if (sport == "running") run else cyc
        val paceTitle = "Pace-Zonen (${strDefault(act, "pace_zones_basis", "Pace")})"
        md.add("### 🎯 Zonen-Verteilung (Verweildauer)")

        for (block in listOf(
            ZoneBlock("Leistungs-Zonen (Power Zones)", pwZones, "power", "W"),
            ZoneBlock("Herzfrequenz-Zonen (HR Zones)", hrZones, "hr", "bpm"),
            ZoneBlock(paceTitle, paceZones, "pace", "s/km"),
        )) {
            val title = block.title
            val zones = block.zones
            val boundsKey = block.key
            val unit = block.unit
            if (zones.isEmpty()) continue

            val rawBounds = zoneBoundsOf(actBounds[boundsKey])
            val bounds = applyZoneNames(rawBounds, asMap(sportProfile)["${boundsKey}_zone_names"])
            val exclusive = exclusiveZoneTimes(zones)
            val total = exclusive.values.map { Py.num(it) ?: 0.0 }.sumPy()
            if (total <= 0) continue

            md.add("#### $title")
            md.add("| Zone | Bereich | Dauer | Anteil (%) |")
            md.add("| :--- | :--- | :--- | :--- |")
            for ((zid, secs) in exclusive) {
                val pct = RPy.round((Py.num(secs) ?: 0.0) / total * 100.0, 1)
                val zoneRange = formatZoneRange(bounds, zid, unit).ifEmpty { "-" }
                md.add("| **${zoneLabel(bounds, zid)}** | $zoneRange " +
                    "| ${RPy.formatDuration(secs)} (${Py.str(secs)}s) | ${Py.str(pct)}% |")
            }

            // Sammelbänder getrennt ausweisen, damit klar ist, dass sie überlappen.
            for ((zid, secs) in overlappingZoneTimes(zones)) {
                val pct = RPy.round((Py.num(secs) ?: 0.0) / total * 100.0, 1)
                var band = "*innerhalb der Zonen oben*"
                if (boundsKey == "power" && zid.uppercase() == "SS") {
                    band = sweetSpotRangeText(sportProfile, actFtp).ifEmpty { band }
                }
                md.add("| *$zid (überlappt)* | $band " +
                    "| ${RPy.formatDuration(secs)} (${Py.str(secs)}s) | ${Py.str(pct)}% |")
            }
            md.add("")
        }
    }

    // D. Pacing- & Ermüdungsphasen
    val pacingSegs = Dyn.list(deep["pacing_segments"]) ?: emptyList()
    if (pacingSegs.isNotEmpty()) {
        md.add("### 📈 Pacing- & Ermüdungsverlauf (Phasenaufteilung)")
        md.add("*Leistung und Herzfrequenz in vier gleich langen Abschnitten. Die letzte " +
            "Spalte vergleicht die Effizienz (NP/HF) jeder Phase mit Phase 1 " +
            "(positiv = Effizienz gesunken). Das ist nicht die Entkopplung von " +
            "Intervals.icu (Kennzahlentabelle oben), die die Anfangsphase anders " +
            "behandelt; Phase 1 enthält das Einfahren. Erst ab 20 min ausgewiesen.*")
        md.add("| Phase | Start | Dauer | Ø Leistung | NP | Ø HF | Ø TF | Effizienz (NP/HF) | EF-Änderung ggü. Phase 1 |")
        md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |")
        for (psAny in pacingSegs) {
            val ps = asMap(psAny)
            val pStart = RPy.formatTimeOffset(ps["start_offset_sec"])
            val pDur = RPy.formatDuration(ps["duration_sec"])
            val pW = if (Py.truthy(ps["avg_power"])) "${Py.str(ps["avg_power"])} W" else "-"
            val pNp = if (Py.truthy(ps["norm_power"])) "${Py.str(ps["norm_power"])} W" else "-"
            val pHr = if (Py.truthy(ps["avg_hr"])) "${Py.str(ps["avg_hr"])} bpm" else "-"
            val pCad = if (Py.truthy(ps["avg_cadence"])) "${Py.str(ps["avg_cadence"])} rpm" else "-"
            val pEf = fmtNumber(ps["efficiency_factor"], ".2f")
            val pDecVal = ps["decoupling_pct"]
            val pDec = when {
                (Py.num(durS) ?: 0.0) < PHASE_EF_MIN_DURATION_SEC -> "-"
                pDecVal == null -> "Basis"
                else -> fmtNumber(pDecVal, "+.1f", "%")
            }
            md.add("| **${Py.str(ps["phase"])}** | $pStart | $pDur | $pW | $pNp | $pHr | $pCad | $pEf | $pDec |")
        }
        md.add("")
    }

    // E. Intervall- / Runden-Aufschlüsselung
    val intervals = Dyn.list(act["intervals"]) ?: emptyList()
    if (intervals.isNotEmpty()) {
        // DFA α1 / Atemfrequenz als Zusatzspalten nur, wenn die Aufzeichnung sie enthält.
        val hasDfa = intervals.any { asMap(it)["avg_dfa_a1"] != null }
        val hasResp = intervals.any { asMap(it)["avg_respiration"] != null }
        val extraHead = (if (hasDfa) " Ø α1 |" else "") + (if (hasResp) " Ø AF |" else "")
        val extraSep = (if (hasDfa) " :--- |" else "") + (if (hasResp) " :--- |" else "")
        md.add("### ⚡ Detaillierte Intervall- & Lap-Tabelle (${intervals.size} Abschnitte)")
        md.add("| # | Start | Typ / Label | Dauer | Ø Watt / Pace | NP / GAP | %FTP / Schwelle | Ø HF | Max HF | Ø TF | Decoupling |$extraHead")
        md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |$extraSep")
        for (ivAny in intervals) {
            val iv = asMap(ivAny)
            val ivNum = strDefault(iv, "interval_number", "-")
            val ivStart = RPy.formatTimeOffset(iv["start_offset_sec"])
            val lbl = strDefault(iv, "label", "-").replace("|", "-")
            val durIv = RPy.formatTimeOffset(iv["duration_sec"])

            val metric1: String
            val metric2: String
            if (sport == "running") {
                val ivP = iv["avg_pace_sec_per_km"]
                metric1 = if (Py.truthy(ivP)) clockPerKm(ivP) else "-"
                val ivGap = iv["gap_pace_sec_per_km"]
                metric2 = if (Py.truthy(ivGap)) clockPerKm(ivGap) else "-"
            } else {
                val w = iv["avg_power"]
                metric1 = if (Py.truthy(w)) "${Py.str(w)} W" else "-"
                val npIv = iv["norm_power"]
                metric2 = if (Py.truthy(npIv)) "${Py.str(npIv)} W" else "-"
            }

            val intStr = fmtNumber(iv["intensity_pct"], ".1f", "%")
            val hAvg = strOr(iv["avg_hr"], "-")
            val hMax = strOr(iv["max_hr"], "-")
            val cadIv = strOr(iv["avg_cadence"], "-")
            val decIv = fmtNumber(iv["decoupling"], ".1f", "%")

            val bold = if (Py.truthy(iv["is_work_interval"])) "**" else ""
            val extra = (if (hasDfa) " ${fmtNumber(iv["avg_dfa_a1"], ".2f")} |" else "") +
                (if (hasResp) " ${fmtNumber(iv["avg_respiration"], ".1f")} |" else "")
            md.add("| $bold$ivNum$bold | $ivStart | $bold$lbl$bold | $durIv | $bold$metric1$bold | $metric2 | $intStr | $hAvg | $hMax | $cadIv | $decIv |$extra")
        }
        if (hasDfa || hasResp) {
            md.add("")
            md.add(
                "*Ø α1 = DFA α1 (über 0,75 aerob, unter 0,5 oberhalb der zweiten Schwelle); " +
                    "Ø AF = Atemfrequenz in Atemzügen pro Minute.*",
            )
        }
        md.add("")
    }

    // F. Tiefenanalyse (Power-Kurve, Belastungsspitzen, Histogramm)
    val powerCurve = asMap(deep["power_curve"])
    val paceCurve = asMap(deep["pace_curve"])
    val efforts = Dyn.list(deep["detected_efforts"]) ?: emptyList()
    val histP = asMap(deep["power_distribution"])
    val histS = asMap(deep["pace_distribution"])

    val hasDeepBlock = powerCurve.isNotEmpty() || paceCurve.isNotEmpty() || efforts.isNotEmpty() || histP.isNotEmpty() || histS.isNotEmpty()
    if (hasDeepBlock) {
        md.add("### 🔬 Stream-Tiefenanalyse & Belastungsdynamik")

        // 1. Bestwerte-Kurve
        if (powerCurve.isNotEmpty()) {
            md.add("#### Mean Maximal Power (Bestwerte-Kurve)")
            val headers = powerCurve.keys.toList()
            md.add("| Dauer | " + headers.joinToString(" | ") + " |")
            md.add("| :--- | " + headers.joinToString(" | ") { ":---" } + " |")
            md.add("| **Max Power** | " + headers.joinToString(" | ") { "${Py.str(powerCurve[it])} W" } + " |")
            val aw = Py.num(actWeight)
            if (aw != null && aw > 0) {
                md.add("| **Relativ (W/kg bei ${RPy.fixed(aw, 1)} kg)** | " +
                    headers.joinToString(" | ") { RPy.fixed(Py.num(powerCurve[it])!! / aw, 2) } + " |")
            }
            md.add("")
        } else if (paceCurve.isNotEmpty()) {
            md.add("#### Bestzeiten-Pace-Kurve")
            val headers = paceCurve.keys.toList()
            md.add("| Dauer | " + headers.joinToString(" | ") + " |")
            md.add("| :--- | " + headers.joinToString(" | ") { ":---" } + " |")
            md.add("| **Beste Pace** | " + headers.joinToString(" | ") { clockPerKm(paceCurve[it]) } + " |")
            md.add("")
        }

        // 2. Erkannte Belastungsspitzen
        if (efforts.isNotEmpty()) {
            md.add("#### Automatisch identifizierte Belastungsspitzen (${efforts.size} Efforts)")
            md.add("*Erkennung heuristisch: Rad ab 88 % FTP, Lauf ab 90 % der " +
                "Schwellengeschwindigkeit, mindestens 20 s, Lücken bis 5 s überbrückt. " +
                "Die Art folgt den eigenen Zonen (Sweetspot = SS-Band).*")
            md.add("| # | Art | Start | Dauer | Ø Leistung / Pace | Max Leistung / Best Pace | W/kg / Intensität | Ø HF | Max HF | Ø TF |")
            md.add("| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |")
            val sportFtp = actFtp
            for ((eIdx, effAny) in efforts.withIndex()) {
                val eff = asMap(effAny)
                val eStart = RPy.formatTimeOffset(eff["start_offset_sec"])
                val eDur = RPy.formatTimeOffset(eff["duration_sec"])

                val eMetric1: String
                val eMetric2: String
                val eRel: String
                if (eff.containsKey("avg_pace_sec_per_km")) {
                    val pA = eff["avg_pace_sec_per_km"]
                    eMetric1 = if (Py.truthy(pA)) clockPerKm(pA) else "-"
                    val pB = eff["best_pace_sec_per_km"]
                    eMetric2 = if (Py.truthy(pB)) clockPerKm(pB) else "-"
                    eRel = if (Py.truthy(eff["intensity_pct"])) "${RPy.fixed(Py.num(eff["intensity_pct"])!!, 1)}%" else "-"
                } else {
                    val wA = eff["avg_power"]
                    eMetric1 = if (Py.truthy(wA)) "${Py.str(wA)} W" else "-"
                    val wM = eff["max_power"]
                    eMetric2 = if (Py.truthy(wM)) "${Py.str(wM)} W" else "-"
                    eRel = if (Py.truthy(wA) && Py.truthy(actWeight))
                        "${RPy.fixed(Py.num(wA)!! / Py.num(actWeight)!!, 2)} W/kg" else "-"
                }

                val eHr = strOr(eff["avg_hr"], "-")
                val eMhr = strOr(eff["max_hr"], "-")
                val eCad = strOr(eff["avg_cadence"], "-")
                val eKind = classifyEffort(
                    eff,
                    ftp = Py.num(sportFtp),
                    thresholdSpeed = if (sport == "running") RPy.safeFloat(run["threshold_speed"]) else null,
                    zones = if (sport == "running") run else cyc,
                )
                md.add("| ${eIdx + 1} | $eKind | $eStart | $eDur | **$eMetric1** | $eMetric2 | $eRel | $eHr | $eMhr | $eCad |")
            }
            md.add("")
        }

        // 3. Belastungs-Histogramm
        if (histP.isNotEmpty()) {
            md.add("#### Belastungsverteilung (Watt-Histogramm)")
            md.add("| Leistungsband | Dauer | Anteil (%) |")
            md.add("| :--- | :--- | :--- |")
            val tot = histP.values.map { Py.num(it) ?: 0.0 }.sumPy()
            for ((bandName, secs) in histP) {
                val pct = if (tot > 0) Py.str(RPy.round((Py.num(secs) ?: 0.0) / tot * 100.0, 1)) else "0"
                md.add("| **$bandName W** | ${RPy.formatDuration(secs)} (${Py.str(secs)}s) | $pct% |")
            }
            md.add("")
        } else if (histS.isNotEmpty()) {
            md.add("#### Pace-Verteilung (Pace-Histogramm)")
            md.add("| Pace-Band (sek/km) | Dauer | Anteil (%) |")
            md.add("| :--- | :--- | :--- |")
            val tot = histS.values.map { Py.num(it) ?: 0.0 }.sumPy()
            for ((bandName, secs) in histS) {
                val pct = if (tot > 0) Py.str(RPy.round((Py.num(secs) ?: 0.0) / tot * 100.0, 1)) else "0"
                md.add("| **$bandName s/km** | ${RPy.formatDuration(secs)} (${Py.str(secs)}s) | $pct% |")
            }
            md.add("")
        }
    }

    // G. Verlaufsprofil
    md.addAll(mdSeriesProfile(deep))

    md.add("\n---\n")
    return md
}

/** Ein Zonenblock (Leistung, HF oder Pace) mit Überschrift, Grenzen-Schlüssel und Einheit. */
private class ZoneBlock(val title: String, val zones: Map<String, Any?>, val key: String, val unit: String)

/**
 * Detailarchiv: Einzeleinheiten eines Zeitraums in voller Tiefe.
 * [now] ersetzt `datetime.now()` für die Generierungszeile.
 */
fun buildDetailMarkdown(
    activitiesList: List<Map<String, Any?>>?,
    profile: Map<String, Any?>?,
    wellnessMap: Map<String, Any?>? = null,
    historyActivities: List<Map<String, Any?>>? = null,
    referenceDays: Int = 90,
    title: String = "Detailarchiv",
    scopeNote: String = "",
    now: LocalDateTime = LocalDateTime.now(),
): String {
    val acts = (activitiesList ?: emptyList()).sortedWith(compareByDescending<Map<String, Any?>> { Py.str(pyGet(it, "date", "")) })
    val dates = acts.filter { Py.truthy(it["date"]) }.map { Py.str(it["date"]).take(10) }
    val span = if (dates.isNotEmpty()) "${dates.min()} bis ${dates.max()}" else "–"

    val md = arrayListOf(
        "# 📚 Intervals.icu $title (Einzeleinheiten für KI & Gemini Notebook)",
        "*Generiert am: ${now.format(GENERATED_AT)} | Zeitraum: $span | Einheiten: ${acts.size}*",
    )
    if (scopeNote.isNotEmpty()) md.add("*$scopeNote*")
    md.add("")
    md.addAll(detailReadingGuide(referenceDays))
    md.addAll(quickReadingGuide(!historyActivities.isNullOrEmpty(), referenceDays))
    md.add("---\n")

    md.add("## 👤 Athleten-Profil & physiologische Schwellen (tagesaktuell)")
    md.addAll(mdAthleteProfile(profile))
    md.add("\n---\n")

    if (acts.isEmpty()) {
        md.add("*Im gewählten Zeitraum liegen keine Einheiten vor.*")
        return md.joinToString("\n") + "\n"
    }

    md.addAll(mdMultiActivitySummary(acts))
    for ((idx, act) in acts.withIndex()) {
        md.addAll(mdActivityBlock(act, idx + 1, profile, wellnessMap, historyActivities, referenceDays, titleStyle = "detail"))
    }
    return md.joinToString("\n") + "\n"
}

/** Generierungszeitpunkt im Format `%Y-%m-%d %H:%M:%S`. */
internal val GENERATED_AT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/**
 * Hochdetailliertes Markdown-Dossier einzelner Einheiten für KI-Analysen.
 * [now] ersetzt `datetime.now()` für die Generierungszeile.
 */
fun buildQuickMarkdown(
    activitiesList: List<Map<String, Any?>>,
    profile: Map<String, Any?>?,
    wellnessMap: Map<String, Any?>? = null,
    historyActivities: List<Map<String, Any?>>? = null,
    referenceDays: Int = 90,
    now: LocalDateTime = LocalDateTime.now(),
): String {
    val sorted = activitiesList.sortedWith(compareByDescending<Map<String, Any?>> { Py.str(pyGet(it, "date", "")) })
    val md = ArrayList<String>()

    // 1. Header & Generierungs-Info
    md.add("# ⚡ Intervals.icu Quick-Export (Detailanalyse für KI & NotebookLM)")
    md.add("*Generiert am: ${now.format(GENERATED_AT)} | Analysierte Einheiten: ${sorted.size}*\n")
    md.addAll(quickReadingGuide(!historyActivities.isNullOrEmpty(), referenceDays))
    md.add("---\n")

    // 2. Athleten-Profil & Schwellen
    md.add("## 👤 Athleten-Profil & physiologische Schwellen (tagesaktuell)")
    md.addAll(mdAthleteProfile(profile))
    md.add("\n---\n")

    // 3. Vergleichende Übersicht (nur wenn mehrere Einheiten exportiert werden)
    if (sorted.size > 1) md.addAll(mdMultiActivitySummary(sorted))

    // 4. Erholungs- & Form-Kontext (Tagesverlauf rund um die exportierten Einheiten)
    if (!wellnessMap.isNullOrEmpty()) md.addAll(mdWellnessContext(wellnessMap, sorted))

    // 5. Detaillierte Einheiten-Analysen
    for ((idx, act) in sorted.withIndex()) {
        md.addAll(mdActivityBlock(act, idx + 1, profile, wellnessMap, historyActivities, referenceDays))
    }
    return md.joinToString("\n") + "\n"
}
