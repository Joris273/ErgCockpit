"""Erzeugt Referenzdaten (Golden) aus intervals_analysis.py für die Kotlin-Tests des Moduls report.

Aufruf (Pfad zum Python-Projekt als Argument, Projekt wird nur gelesen):
    python -B make_golden.py C:\\Python\\intervalls_abruf_final

Schreibt nach ../src/test/resources/golden/ (relativ zu diesem Skript):
    fully.json        Eingaben für die Berichte (extrahierte Aktivitäten, Profil, Wellness)
    cases.json        Rechenfälle: Funktion, Argumente, erwartete JSON-Ausgabe
    quick.md          build_quick_markdown
    history.md        build_history_markdown
    detail.md         build_detail_markdown
    final_quick.json  build_final_json (mode="quick"), eingerückt
    final_history.json build_final_json (mode="history")

Alle Daten sind synthetisch und mit festem Seed erzeugt; Datum und Uhrzeit sind eingefroren
(2026-12-15 10:00:00), damit die Ausgaben reproduzierbar sind.
"""
import datetime as _real_datetime
import json
import math
import os
import random
import sys
import types

sys.dont_write_bytecode = True
PROJECT = sys.argv[1]
sys.path.insert(0, PROJECT)

# Eingefrorene Zeit: datetime.now() und date.today() liefern immer 2026-12-15 10:00:00.
# Die Module importieren `datetime` lokal in Funktionen, daher wird das Modul im sys.modules ersetzt.
class _FrozenDateTime(_real_datetime.datetime):
    @classmethod
    def now(cls, tz=None):
        return cls(2026, 12, 15, 10, 0, 0)


class _FrozenDate(_real_datetime.date):
    @classmethod
    def today(cls):
        return cls(2026, 12, 15)


# _strptime wird vor dem Austausch geladen, sonst fehlen ihm beim Import Namen aus datetime.
import _strptime  # noqa: F401,E402

_fake_dt = types.ModuleType("datetime")
_fake_dt.__dict__.update({k: v for k, v in vars(_real_datetime).items() if not k.startswith("__")})
_fake_dt.datetime = _FrozenDateTime
_fake_dt.date = _FrozenDate
sys.modules["datetime"] = _fake_dt

import intervals_analysis as ia  # noqa: E402

# Befinden im Export: Vorgabe, bis die Python-App nachgezogen hat (export/tools/befinden_spec.py).
sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..", "export", "tools"))
import befinden_spec  # noqa: E402

befinden_spec.apply(ia)

OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "test", "resources", "golden")
os.makedirs(OUT, exist_ok=True)
rng = random.Random(20261215)
TODAY = _FrozenDate(2026, 12, 15)


def dump(obj, name):
    with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as fh:
        fh.write(json.dumps(obj, ensure_ascii=False, indent=2) + "\n")


def write_text(text, name):
    with open(os.path.join(OUT, name), "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


# ---------------------------------------------------------------- synthetische Streams
def make_power(n, ftp=260):
    out = []
    for i in range(n):
        phase = (i // 300) % 2
        base = ftp * (0.95 if phase == 0 else 1.15)
        w = base + rng.gauss(0, 12)
        if rng.random() < 0.05:
            w = 0
        out.append(max(0, int(round(w))))
    return out


def make_hr(n):
    return [int(round(120 + 0.02 * i + rng.gauss(0, 3))) for i in range(n)]


def make_cad(n):
    return [int(rng.randint(80, 95)) for _ in range(n)]


def make_speed(n):
    return [round(3.0 + 0.4 * ((i // 240) % 2) + rng.gauss(0, 0.15), 2) for i in range(n)]


def make_hrv_streams(hr, watts):
    """DFA α1 fällt mit dem Puls (0,75 bei etwa 160 bpm), Atemfrequenz alle 15 s; ohne Zufall,
    damit die übrigen synthetischen Reihen unverändert bleiben."""
    alpha, resp = [], []
    for i, h in enumerate(hr):
        alpha.append(None if i % 13 == 0 else round(1.35 - 0.012 * (h - 110) + 0.04 * math.sin(i / 7.0), 3))
        resp.append(round(16 + 0.25 * (h - 110), 1) if i % 15 == 0 else None)
    return [{"type": "dfa_a1", "data": alpha}, {"type": "respiration", "data": resp},
            {"type": "heartrate", "data": hr}, {"type": "watts", "data": watts}]


# ---------------------------------------------------------------- synthetische Wellness (140 Tage)
def make_wellness():
    start = _real_datetime.date(2026, 7, 20)
    wellness = {}
    weight = 78.4
    ctl, atl = 42.0, 46.0
    for k in range(140):
        day = start + _real_datetime.timedelta(days=k)
        weight = round(weight + rng.gauss(0, 0.25), 1)
        weigh = (k % 3 == 0)
        ctl = round(ctl + rng.gauss(0.4, 0.8), 1)
        atl = round(atl + rng.gauss(0.3, 1.6), 1)
        rec = {
            "sleepSecs": rng.randint(20000, 29000),
            "sleepScore": rng.randint(55, 95),
            "sleepQuality": rng.randint(1, 4),
            "avgSleepingHR": rng.randint(46, 56),
            "restingHR": rng.randint(44, 54),
            "hrv": round(rng.gauss(68, 7), 1) if k % 11 != 5 else None,
            "hrvSDNN": round(rng.gauss(50, 6), 1),
            "spO2": round(rng.uniform(95, 99), 1),
            "stress": round(rng.uniform(15, 45), 1),
            "readiness": round(rng.uniform(40, 90), 1) if k % 4 else None,
            "steps": rng.randint(4000, 13000),
            "weight": weight,
            "bodyFat": round(rng.uniform(14.5, 16.5), 1) if weigh else None,
            "soreness": rng.randint(1, 4) if k % 5 == 0 else None,
            "fatigue": rng.randint(1, 4) if k % 6 == 0 else None,
            "mood": rng.randint(1, 4) if k % 7 == 0 else None,
            "motivation": rng.randint(1, 4) if k % 9 == 0 else None,
            "ctl": ctl if k % 13 != 7 else None,
            "atl": atl,
            "rampRate": round(rng.gauss(2.5, 1.5), 1),
            "comments": "Leichte Müdigkeit" if k % 17 == 3 else ("" if k % 4 else None),
        }
        if k % 30 == 0:
            rec["vo2max"] = 52.5
        wellness[day.isoformat()] = rec
    # Befinden der Readiness-App: `stress` ist in intervals.icu die subjektive Skala 1–4 (die Werte
    # 15–45 oben waren eine falsche Annahme), dazu `injury`. Eigener Zufallsstrom, damit alle
    # übrigen Reihen gleich bleiben.
    brng = random.Random(20261218)
    for k, rec in enumerate(wellness.values()):
        rec["stress"] = brng.randint(1, 4) if k % 3 == 0 else None
        rec["injury"] = brng.randint(1, 4) if k % 8 == 0 else None
    return wellness


PROFILE = {
    "cycling": {"ftp_outdoor": 262, "ftp_indoor": 248, "ftp": 262, "weight_kg": 78.4, "age": 40,
                "max_hr": 186, "lthr": 166, "w_prime": 18500, "p_max": 905, "vo2max": 52.5,
                "power_zones": [55, 75, 90, 105, 120, 150, 999], "power_zone_names": ["Z1 Erholung", "Z2 Grundlage", "Z3 Tempo", "Z4 Schwelle", "Z5 VO2max", "Z6 Anaerob", "Z7 Sprint"],
                "sweet_spot_pct": [84, 97]},
    "running": {"threshold_pace_sec_per_km": 300, "run_ftp": 245, "weight_kg": 78.4, "age": 40,
                "max_hr": 190, "lthr": 170, "threshold_speed": 3.33},
    "body": {},
    "sources": {"weight": "Withings", "vo2max": "Garmin"},
}


def make_activity(idx, day, kind):
    """Eine Aktivität mit Roh-Kennzahlen, Zonen, Intervallen und Tiefenanalyse (wie extract_metrics)."""
    is_run = kind == "run"
    trainer = (kind == "virtual")
    rtype = "Run" if is_run else ("VirtualRide" if trainer else ("GravelRide" if idx % 3 == 0 else "Ride"))
    n = 1500 + 300 * (idx % 4)
    watts = make_power(n) if not is_run else None
    hr = make_hr(n)
    cad = make_cad(n)
    speed = make_speed(n) if is_run else None
    deep = {}
    if is_run:
        deep["pace_curve"] = ia.compute_pace_curve(speed)
        deep["pace_distribution"] = ia.pace_histogram(speed)
        deep["pace_timeseries"] = ia.downsample_pace_series(speed, hr)
        deep["detected_efforts"] = ia.detect_pace_efforts(speed, hr, 3.33)
    else:
        deep["power_curve"] = ia.compute_power_curve(watts)
        deep["power_distribution"] = ia.power_histogram(watts)
        deep["power_timeseries"] = ia.downsample_series(watts, hr)
        deep["detected_efforts"] = ia.detect_efforts(watts, hr, 262, cad)
        deep["coasting_stats"] = ia.compute_coasting_stats(watts)
    deep["pacing_segments"] = ia.compute_pacing_segments(watts if watts else speed, hr, cad)
    if idx % 7 == 4:
        deep = {"power_curve": ia.compute_power_curve(watts)} if not is_run else {}
    avg = round(sum(watts) / len(watts)) if watts else None
    np_val = ia.calculate_normalized_power(watts) if watts else None
    moving = n
    basic = {
        "id": "i%06d" % (100000 + idx),
        "start_date_local": day.isoformat() + "T07:%02d:00" % (idx % 60),
        "name": "Testeinheit %d" % (idx + 1),
        "type": rtype,
        "sport": "running" if is_run else "cycling",
        "description": "Synthetische Einheit %d" % (idx + 1) if idx % 4 == 0 else None,
    }
    details = {
        "moving_time": moving, "elapsed_time": moving + (120 if idx % 5 == 0 else 0),
        "distance": round(moving * (3.1 if is_run else 8.4), 1),
        "total_elevation_gain": round(60.0 + 15 * idx, 1), "total_elevation_loss": round(55.0 + 14 * idx, 1),
        "icu_average_watts": avg, "icu_weighted_avg_watts": np_val,
        "icu_intensity": round(0.62 + 0.01 * (idx % 9), 3) if idx % 6 else round(68 + idx % 9, 1),
        "icu_training_load": 40 + 3 * idx, "icu_efficiency_factor": round(1.25 + 0.01 * idx, 3) if not is_run else None,
        "decoupling": round(-2.0 + 0.8 * idx, 1) if idx % 8 != 3 else -400.0,
        "average_heartrate": int(round(sum(hr) / len(hr))), "max_heartrate": max(hr),
        "average_cadence": 88.0 if not is_run else 84.5,
        "icu_zone_times": [{"id": "Z1", "secs": 600 + 10 * idx}, {"id": "Z2", "secs": 1500}, {"id": "Z3", "secs": 500},
                           {"id": "Z4", "secs": 300}, {"id": "Z5", "secs": 100}, {"id": "Z6", "secs": 0}, {"id": "Z7", "secs": 0},
                           {"id": "SS", "secs": 180 + idx}] if not is_run else [600, 1500, 500, 300, 100],
        "icu_hr_zone_times": [900, 1300, 400, 200, 50] if not is_run else None,
        "pace_zone_times": [300, 700, 200, 80, 20, 0, 0] if is_run else None,
        "icu_pace_zone_times": None,
        "icu_power_zones": [55, 75, 90, 105, 120, 150, 999] if not is_run else None,
        "icu_hr_zones": [120, 140, 160, 175, 185] if not is_run else None,
        "pace_zones": [70, 80, 90, 94, 100, 105, 999] if is_run else None,
        "pace_zone_names": ["Z1", "Z2", "Z3", "Z4", "Z5a", "Z5b", "Z6"] if is_run else None,
        "icu_ftp": 248 if trainer else 262, "icu_weight": 78.4,
        "icu_rolling_ftp": 255, "trainer": trainer, "feel": 2 + idx % 3, "perceived_exertion": 5 + idx % 4,
        # eigene RPE (Intervals.icu/ErgCockpit) hat Vorrang vor perceived_exertion; jede dritte Einheit hat eine
        "icu_rpe": 7 if idx % 3 == 0 else None,
        # Arbeit: gemessen bei Leistungsmessung; jede vierte ohne Wert (Näherung aus Ø Leistung × Zeit)
        "icu_joules": None if is_run or idx % 4 == 1 else 540000 + 7777 * idx,
        "icu_hrr": {"hrr": 22 + idx % 5}, "polarization_index": round(1.1 + 0.02 * idx, 2) if not is_run else None,
        "icu_variability_index": round(1.02 + 0.005 * idx, 2) if not is_run else None,
        "calories": 600 + 20 * idx, "carbs_used": 150 + idx,
        "icu_joules_above_ftp": 15000 + 500 * idx if not is_run else None,
        "icu_max_wbal_depletion": 1200 + 10 * idx,
        # Rolle ohne Drehmoment wie bei Intervals.icu → Näherung aus Ø Leistung / Ø Trittfrequenz.
        "icu_pm_p_max": 880 + idx, "average_torque": 32.5 if not is_run and not trainer else None,
        "average_speed": round(sum(speed) / len(speed), 3) if is_run else None,
        "gap": round(3.4, 3) if is_run else None, "average_stride": 1.02 if is_run else None,
        "threshold_pace": 3.33 if is_run else None,
        "use_gap_zone_times": is_run and idx % 2 == 0,
        "gap_zone_times": [250, 600, 300, 150, 40, 0, 0] if is_run else None,
    }
    if idx % 5 == 0:
        details["average_speed"] = None
    laps = []
    if not is_run:
        for k in range(4):
            laps.append({"type": "WORK", "moving_time": 300, "elapsed_time": 320, "start_time": k * 600,
                         "average_watts": int(262 * (1.05 + 0.02 * k)), "max_watts": 420 + k,
                         "weighted_average_watts": 275 + k, "average_heartrate": 160 + k, "max_heartrate": 172 + k,
                         "min_heartrate": 140, "average_cadence": 90, "distance": 2000.0 + k, "intensity": 105.0 + k,
                         "label": "Intervall %d" % (k + 1), "decoupling": 2.5 + k})
            laps.append({"type": "RECOVERY", "moving_time": 240, "elapsed_time": 240, "start_time": k * 600 + 300,
                         "average_watts": 150, "average_heartrate": 130, "label": "Pause %d" % (k + 1)})
            if trainer:
                # Rolle mit DFA α1: Arbeit unter, Pause über 0,75; Atemfrequenz nicht in jedem Abschnitt.
                laps[-2]["average_dfa_a1"] = round(0.58 + 0.04 * k, 3)
                laps[-2]["average_respiration"] = 34.25 + k if k != 2 else None
                laps[-1]["average_dfa_a1"] = 1.07 if k != 3 else 0
    else:
        laps.append({"type": "WORK", "moving_time": 1200, "start_time": 0, "average_speed": 3.5, "gap": 3.6, "label": "Tempoabschnitt"})
        laps.append({"type": "RECOVERY", "moving_time": 3, "start_time": 1200, "label": "Kurzpause"})
    laps.append({"type": "", "moving_time": 2, "label": "zu kurz"})
    hrv = ia.summarize_hrv_streams(make_hrv_streams(hr, watts)) if trainer else None
    return basic, details, laps, deep, hrv


def make_context(day):
    return {"tags": ["Schlafmangel"], "note": "Testnotiz"} if day.day % 3 == 0 else None


def main():
    wellness = make_wellness()
    day0 = _real_datetime.date(2026, 8, 3)
    activities = []
    kinds = ["ride", "ride", "run", "ride", "virtual", "run", "ride"]
    for idx in range(22):
        day = day0 + _real_datetime.timedelta(days=idx * 5)
        kind = kinds[idx % len(kinds)]
        basic, details, laps, deep, hrv = make_activity(idx, day, kind)
        wdate = day.isoformat()
        recovery = ia.extract_wellness(wellness[wdate]) if wdate in wellness else None
        act = ia.extract_metrics(basic, details, laps, wellness_for_date=recovery, deep_analysis=deep,
                                 context_factors=make_context(day), hrv_summary=hrv)
        activities.append(act)

    body = ia.summarize_body_metrics(wellness, today=TODAY)
    profile = json.loads(json.dumps(PROFILE))
    profile["body"] = body
    fully = {"activities": activities, "profile": profile, "wellness": wellness}
    dump(fully, "fully.json")

    # Markdown-Berichte aus denselben Eingaben
    write_text(ia.build_quick_markdown(activities, profile, wellness, history_activities=activities, reference_days=90),
               "quick.md")
    write_text(ia.build_history_markdown(activities, profile, wellness, recent_days=60), "history.md")
    write_text(ia.build_detail_markdown(activities, profile, wellness, history_activities=activities, reference_days=90,
                                        title="Detailarchiv", scope_note="Synthetischer Testzeitraum"),
               "detail.md")
    dump(ia.build_final_json(activities, profile, wellness, mode="quick"), "final_quick.json")
    dump(ia.build_final_json(activities, profile, wellness, mode="history", recent_days=30), "final_history.json")

    # Rechenfälle: jede Funktion mit ihren Argumenten und der erwarteten Ausgabe
    cases = []

    def add(fn, *args):
        # Private Python-Helfer (führender Unterstrich) werden ebenfalls getestet.
        target = getattr(ia, fn, None) or getattr(ia, "_" + fn)
        if fn == "summarize_body_metrics":
            result = target(*args, today=TODAY)
        else:
            result = target(*args)
        cases.append({"fn": fn, "args": list(args), "expected": json.dumps(result, ensure_ascii=False)})

    w_short = make_power(25)
    w_long = make_power(1500)
    w_gap = [None if i % 97 == 0 else (-5 if i % 211 == 0 else w) for i, w in enumerate(make_power(900))]
    hr_long = make_hr(1500)
    cad_long = make_cad(1500)
    w_huge = make_power(20000)
    hr_huge = make_hr(20000)
    speed_long = make_speed(1500)
    add("compute_power_curve", w_long)
    add("compute_power_curve", w_short)
    add("compute_power_curve", w_gap)
    add("compute_coasting_stats", w_long)
    add("compute_coasting_stats", [0, 0, 0])
    add("calculate_normalized_power", w_long)
    add("calculate_normalized_power", w_short[:10])
    add("compute_pacing_segments", w_long, hr_long, cad_long)
    add("compute_pacing_segments", w_short, None, None)
    add("detect_efforts", w_long, hr_long, 262, cad_long)
    add("detect_efforts", w_gap, None, 260, None)
    add("detect_efforts", w_long, hr_long, None, None)
    add("downsample_series", w_long, hr_long)
    add("downsample_series", w_huge, hr_huge)
    add("power_histogram", w_long)
    add("detect_pace_efforts", speed_long, hr_long, 3.33)
    add("detect_pace_efforts", speed_long, None, None)
    add("compute_pace_curve", speed_long)
    add("downsample_pace_series", speed_long, hr_long)
    add("pace_histogram", speed_long)
    add("speed_to_pace", 3.33)
    add("speed_to_pace", 0)
    add("speed_to_pace", None)
    add("format_duration", 4500)
    add("format_duration", 45)
    add("format_duration", 0)
    add("format_time_offset", 3700)
    add("format_time_offset", 65)
    add("format_time_offset", None)
    add("fmt_number", 2.345, ".2f", "W", "-")
    add("fmt_number", None, ".1f", "%", "-")
    add("parse_zone_times", [{"id": "Z1", "secs": 100}, {"id": "SS", "secs": 12.7}])
    add("parse_zone_times", [100, 200.6, 300])
    add("parse_zone_definitions", [55, 75, 90, 105, 120, 150, 999], ["A", "B", "C", "D", "E", "F", "G"], 262)
    add("parse_zone_definitions", [{"id": "Z1", "min": 0, "max": 130}, {"id": "Z2", "from": 130, "to": 999}], None, None)
    add("parse_zone_definitions", [120, 140, 160, 175, 999], None, None)
    add("zone_bounds_from_activity", activities[0])
    add("zone_bounds_from_activity", activities[1])
    add("zone_bounds_from_activity", {"icu_ftp": 0, "icu_hr_zones": [120, 999]})
    add("format_zone_range", {"Z1": [0.0, 143.0, "Z1"], "Z7": [262.0, None, "Z7"]}, "Z1", "W")
    add("format_zone_range", {"Z7": [262.0, None, None]}, "Z7", "W")
    add("format_zone_range", {"Z3": [3.1, 3.3, None]}, "Z3", "s/km")
    add("zone_label", {"Z4": [0.0, 1.0, "Schwelle"]}, "Z4")
    add("zone_label", {"Z4": [0.0, 1.0, None]}, "Z4")
    add("extract_wellness", wellness["2026-11-20"])
    add("extract_wellness", {"sleepSecs": "x", "hrv": 61.25, "ctl": 40, "atl": 43.5, "comments": "  Notiz  "})
    add("extract_wellness", {"sleepSecs": 25200, "weight": None, "bodyFat": 15.4})
    add("summarize_body_metrics", wellness)
    add("aggregate_wellness_monthly", wellness)
    add("detect_wellness_anomalies", wellness)
    add("hrv_trend_phases", wellness)
    add("wellness_baseline", wellness, "2026-11-20", "hrv")
    add("wellness_baseline", wellness, "2026-07-21", "hrv")
    add("condense_series", ia.downsample_series(w_huge, hr_huge), 60)
    add("condense_series", [{"t_min": 0.5, "avg_w": 200}, {"t": 30, "w": 210, "hr": 130}], 60)
    add("classify_effort", {"duration_sec": 300, "avg_power": 240, "intensity_pct": None}, 262, None, {"sweet_spot_pct": [84, 97]})
    add("classify_effort", {"duration_sec": 300, "avg_power": 290}, 262, None, None)
    add("classify_effort", {"duration_sec": 30, "avg_power": 400}, 262, None, None)
    add("classify_effort", {"duration_sec": 600, "avg_pace_sec_per_km": 270, "intensity_pct": None}, None, 3.33, None)
    add("classify_effort", {"duration_sec": 40, "avg_pace_sec_per_km": 200, "intensity_pct": 120.0}, None, 3.33, None)
    add("classify_effort", {"duration_sec": 600, "avg_pace_sec_per_km": 380}, None, None, None)
    add("activity_ftp", activities[0], PROFILE)
    add("activity_ftp", activities[1], PROFILE)
    add("activity_ftp", {"type": "VirtualRide", "session_metrics": {}}, PROFILE)
    add("activity_ftp", {"type": "Run", "session_metrics": {}}, PROFILE)
    add("activity_weight", activities[0], PROFILE, wellness)
    add("activity_weight", {"type": "Ride", "date": "2026-11-02", "session_metrics": {}}, PROFILE, wellness)
    add("activity_weight", {"type": "Ride", "date": "2026-11-02", "session_metrics": {}}, PROFILE, None)
    add("filter_work_intervals", activities[0]["intervals"], 15)
    add("filter_work_intervals", activities[2]["intervals"], 2)
    add("filter_work_intervals", [{"interval_number": i, "is_work_interval": False, "avg_power": 100 + i * 7, "duration_sec": 60 + i}
                                  for i in range(1, 9)], 15)
    add("three_zone_split", {"Z1": 100, "Z2": 200, "Z3": 50, "Z4": 25, "Z5": 10, "Z6": 0, "Z7": 0, "SS": 80})
    add("three_zone_split", {"Z1": 0})
    add("polarization_index", 60.0, 10.0, 30.0)
    add("polarization_index", 0.0, 50.0, 50.0)
    add("polarization_index", 90.0, 0.0, 10.0)
    add("power_curve_from_response", {"secs": [5, 15, 60, 300, 3600], "watts": [900, 800, 500, 320.5, 200]})
    add("power_curve_from_response", {"secs": [5.0], "watts": [None]})
    add("is_endurance_session", activities[0])
    add("is_endurance_session", activities[3])
    add("has_full_depth", activities[0])
    add("has_full_depth", {"deep_analysis": {}})
    add("has_full_depth", {"deep_analysis": {"detected_efforts": []}, "deep_missing": False})
    add("build_mmp_progression", activities, 78.4, wellness)
    add("build_efficiency_trend", activities)
    add("build_load_balance", activities, wellness)
    add("build_zone_distribution", activities)
    add("select_key_sessions", activities, 8)
    add("select_key_sessions", activities[:3], 2)
    add("build_reference_context", activities[10], activities, 90)
    add("build_reference_context", activities[0], activities[1:4], 90)
    add("build_weight_progression", activities, wellness)
    add("form_before", activities[5], wellness)
    add("form_before", activities[0], {})
    add("befinden_text", "fatigue", 2)
    add("befinden_text", "soreness", 4.0)
    add("befinden_text", "stress", 1.0)
    add("befinden_text", "injury", 4)
    add("befinden_text", "motivation", 3)
    add("befinden_text", "fatigue", 9)
    add("befinden_text", "mood", 2.5)
    add("befinden_text", "sleep_quality", 2)
    add("sweet_spot_range_text", {"sweet_spot_pct": [84, 97]}, 262)
    add("sweet_spot_range_text", None, None)
    add("fmt_pace", 300)
    add("fmt_pace", 0)
    add("fmt_day_weight", wellness["2026-11-20"])
    add("fmt_day_weight", {"weight_kg": 80, "body_fat_pct": None})
    add("optimize_activity_for_history", activities[0], False)
    add("optimize_activity_for_history", activities[0], True)
    add("sport_of", "VirtualRun")
    add("sport_of", "Ride")
    add("power_curve_from_response", {"secs": [60], "watts": [300]})
    # HRV-Streams (DFA α1, Atemfrequenz) – Zufallsreihen erst hier, damit die übrigen gleich bleiben.
    hr_hrv = make_hr(2400)
    add("summarize_hrv_streams", make_hrv_streams(hr_hrv, make_power(2400)))
    add("summarize_hrv_streams", make_hrv_streams(hr_hrv[:1500], None))
    add("summarize_hrv_streams", [{"type": "dfa_a1", "data": [0.8] * 30}, {"type": "respiration", "data": [20, 100, True]}])
    add("summarize_hrv_streams", None)
    add("wants_hrv_streams", {"stream_types": ["time", "watts", "dfa_a1"]})
    add("wants_hrv_streams", {"stream_types": ["time", "watts"]})
    add("wants_hrv_streams", {})
    v_basic, v_details, v_laps, _, v_hrv = make_activity(11, _real_datetime.date(2026, 12, 1), "virtual")
    add("extract_metrics", v_basic, v_details, v_laps, None, None, None, v_hrv)
    add("derived_torque", 200, 90)
    add("derived_torque", 215, 87.5)
    add("derived_torque", 0, 90)
    add("derived_torque", 200, None)
    dump(cases, "cases.json")
    print("Golden erzeugt:", len(cases), "Rechenfälle,", len(activities), "Aktivitäten,", len(wellness), "Wellness-Tage")


if __name__ == "__main__":
    main()
