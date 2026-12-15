"""Erzeugt die Referenzdaten für die Gleichheitstests des Moduls `plan`.

Aufruf (aus dem Projektordner, mit -B, ohne Bytecode im Python-Projekt):
    python -B plan\\tools\\make_golden.py C:\\Python\\intervalls_abruf_final

Schreibt nach plan\\src\\test\\resources\\golden\\:
    plan_cases.json      Auswahl/Ablauf der Trainingsplan-Funktionen, Fälle mit Ergebnis
    plan_md_*.md         Markdown-Dossier je Fall (zeichengleich zur Python-Fassung)
    export_cases.json    reine Funktionen von export_support, run_one_click, Trainingsplan-Export
    api_cases.json       reine Helfer aus intervals_api
    helpers_cases.json   Python-Verhalten der Zahlen- und Texthelfer

Alle Eingaben sind synthetisch. Zeit und Datum sind eingefroren. Nichts im Python-Projekt wird
geändert; das Projekt wird nur importiert.
"""
import copy
import datetime as _dt
import json
import math
import os
import sys

sys.dont_write_bytecode = True

if len(sys.argv) < 2:
    sys.exit("Aufruf: python -B make_golden.py <Pfad-zum-Python-Projekt>")

PY_ROOT = os.path.abspath(sys.argv[1])
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.abspath(os.path.join(HERE, "..", "src", "test", "resources", "golden"))

sys.path.insert(0, PY_ROOT)

import intervals_analysis as real_analysis  # noqa: E402
import intervals_api  # noqa: E402
import export_support  # noqa: E402
import training_plan  # noqa: E402

FROZEN_NOW = _dt.datetime(2026, 12, 15, 9, 30)
TODAY = "2026-12-15"


class FrozenDT(_dt.datetime):
    @classmethod
    def now(cls, tz=None):
        return cls(2026, 12, 15, 9, 30)


class FrozenDate(_dt.date):
    @classmethod
    def today(cls):
        return cls(2026, 12, 15)


class FakeTime:
    """Ersetzt das Modul `time` in export_support: Pausen werden nur protokolliert."""
    sleeps = []

    @classmethod
    def sleep(cls, seconds):
        cls.sleeps.append(int(round(seconds * 1000)))


def to_json(value):
    """JSON wie Python `json.dumps(ensure_ascii=False)`, NaN/Unendlich als Sentinel-Text."""
    if isinstance(value, float):
        if math.isnan(value):
            return "@@nan"
        if math.isinf(value):
            return "@@inf" if value > 0 else "@@-inf"
        return value
    if isinstance(value, dict):
        return {str(k): to_json(v) for k, v in value.items()}
    if isinstance(value, (list, tuple)):
        return [to_json(v) for v in value]
    return value


def write_json(name, data):
    path = os.path.join(OUT, name)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(json.dumps(to_json(data), ensure_ascii=False, indent=1))
        fh.write("\n")


def write_text(name, text):
    path = os.path.join(OUT, name)
    with open(path, "w", encoding="utf-8", newline="\n") as fh:
        fh.write(text)


# ---------------------------------------------------------------------------
# Schein-Analyse und Schein-API (Python-Seite der Gleichheitstests)
# ---------------------------------------------------------------------------

class StubAnalysis:
    DEEP_DONE_FLAG = real_analysis.DEEP_DONE_FLAG
    DEEP_MISSING_FLAG = real_analysis.DEEP_MISSING_FLAG
    SERIES_PROFILE_KEY = real_analysis.SERIES_PROFILE_KEY
    SERIES_PROFILE_POINTS = real_analysis.SERIES_PROFILE_POINTS
    DETAIL_WEEKS_OPTIONS = (8, 12, 16)
    DETAIL_WEEKS_DEFAULT = 12

    @staticmethod
    def sport_of(activity_type):
        return real_analysis.sport_of(activity_type)

    @staticmethod
    def has_full_depth(act):
        return real_analysis.has_full_depth(act)

    @staticmethod
    def condense_series(series, max_points=60):
        return [{"n": len(series), "mp": max_points}]

    @staticmethod
    def _ids(items):
        return ",".join(str(a.get("id")) for a in items)

    @classmethod
    def build_quick_markdown(cls, activities_list, profile, wellness_map=None,
                             history_activities=None, reference_days=90):
        return "QUICK ids=%s hist=%d ref=%d well=%d" % (
            cls._ids(activities_list), len(history_activities or []), reference_days, len(wellness_map or {}))

    @classmethod
    def build_history_markdown(cls, activities_list, profile, wellness_map=None, recent_days=60):
        return "HIST n=%d ids=%s well=%d" % (
            len(activities_list), cls._ids(activities_list), len(wellness_map or {}))

    @classmethod
    def build_detail_markdown(cls, activities_list, profile, wellness_map=None, history_activities=None,
                              reference_days=90, title="Detailarchiv", scope_note=""):
        return "DETAIL n=%d ids=%s title=%s scope=%s hist=%d ref=%d" % (
            len(activities_list), cls._ids(activities_list), title, scope_note,
            len(history_activities or []), reference_days)


class StubApi:
    def __init__(self, cfg):
        self.cfg = cfg
        self.wellness_error = None
        self.wellness_calls = []
        self.curve_calls = []

    def fetch_activities_since(self, session, athlete_id, days_back, log_cb=None):
        return copy.deepcopy(self.cfg.get("activities", []))

    def fetch_wellness_map(self, session, athlete_id, oldest_date, newest_date, log_cb=None):
        self.wellness_calls.append([oldest_date, newest_date])
        self.wellness_error = self.cfg.get("wellness_error")
        return copy.deepcopy(self.cfg.get("wellness", {}))

    def fetch_planned_events(self, session, athlete_id, oldest_date, newest_date, log_cb=None):
        return copy.deepcopy(self.cfg.get("events", []))

    def process_single_activity(self, session, act, wellness_map, do_deep, context=None,
                                profile=None, log_cb=None):
        aid = str(act.get("id"))
        if aid in self.cfg.get("fail_ids", []):
            raise RuntimeError("boom " + aid)
        res = copy.deepcopy(act)
        res["deep_analysis"] = copy.deepcopy(act.get("stub_deep", {}))
        day = str(act.get("start_date_local", ""))[:10]
        if wellness_map and day in wellness_map:
            res["wellness"] = copy.deepcopy(wellness_map[day])
        if aid in self.cfg.get("missing_deep_ids", []):
            res[real_analysis.DEEP_MISSING_FLAG] = True
        else:
            res[real_analysis.DEEP_DONE_FLAG] = True
        return res

    def fetch_power_curve_only(self, session, act_id, log_cb=None):
        self.curve_calls.append(act_id)
        aid = str(act_id)
        if aid in self.cfg.get("curve_errors", []):
            raise ConnectionError("netz")
        if aid in self.cfg.get("curve_none", []):
            return {}
        curves = self.cfg.get("curves", {})
        if aid in curves:
            return copy.deepcopy(curves[aid])
        return {"5s": 300}


class Recorder:
    def __init__(self, behaviour):
        self.cancel_after = behaviour.get("cancel_after")
        self.save_fail_calls = behaviour.get("save_fail_calls", [])
        self.cancel_calls = 0
        self.status_log = []
        self.saves = []

    def should_cancel(self):
        self.cancel_calls += 1
        return self.cancel_after is not None and self.cancel_calls > self.cancel_after

    def status(self, *args):
        self.status_log.append(list(args))

    def save(self, cache):
        index = len(self.saves) + 1
        ok = index not in self.save_fail_calls
        self.saves.append([len(cache.get("activities") or []), ok])
        return None if ok else False


def bind_stubs():
    export_support.analysis = StubAnalysis
    export_support.time = FakeTime
    training_plan.datetime = FrozenDT
    intervals_api.date = FrozenDate  # Alter aus dem Geburtsdatum: date.today() eingefroren


# ---------------------------------------------------------------------------
# Trainingsplan
# ---------------------------------------------------------------------------

PROFILE_FULL = {
    "cycling": {
        "ftp": 250, "ftp_outdoor": 250, "ftp_indoor": 240, "w_prime": 15000, "p_max": 900,
        "vo2max": 55.5, "lthr": 165, "weight_kg": 70.0, "max_hr": 190, "age": 40,
        "power_zones": [55, 75, 90, 105, 120, 150, 999],
        "power_zone_names": ["Aktiv", "Grundlage", "Tempo", "Schwelle", "VO2max", "Anaerob", "Neuromuskulär"],
        "hr_zones": [120, 140, 160, 175, 185],
        "hr_zone_names": ["Z1", "Z2", "Z3", "Schwelle", "Max"],
        "sweet_spot_pct": [88.0, 94.0],
    },
    "running": {
        "run_ftp": 260, "threshold_speed": 4.0, "threshold_pace_sec_per_km": 250,
        "lthr": 170, "weight_kg": 70.0, "max_hr": 195, "age": 40,
        "pace_zones": [77.5, 87.7, 94.8, 103.3, 999],
        "pace_zone_names": ["Z1 Erholung", "Z2 Grund", "Z3 Tempo", "Z4 Schwelle", "Z5 Intervall"],
        "hr_zones": [130, 150, 165, 178, 190],
    },
    "body": {"weight_kg": 70.0, "weight_date": "2026-12-14", "vo2max": 55.5},
    "sources": {"weight": "Intervals.icu Wellness"},
}

PROFILE_NO_FTP = {
    "cycling": {"ftp": None, "power_zones": [55, 75, 999], "hr_zones": [120, 150, 999]},
    "running": {"threshold_speed": None, "pace_zones": [77.5, 999]},
    "body": {},
}

EVENTS_SELECT = [
    {"id": 1, "category": "WORKOUT", "start_date_local": "2026-12-14T07:00:00", "name": "Gestern"},
    {"id": 2, "category": "workout", "start_date_local": "2026-12-15T18:30:00", "name": "Heute Kleinbuchstaben"},
    {"id": 3, "category": "WORKOUT", "start_date_local": "2026-12-29T08:00:00", "name": "Letzter Tag"},
    {"id": 4, "category": "WORKOUT", "start_date_local": "2026-12-30T08:00:00", "name": "Zu spaet"},
    {"id": 5, "category": "RACE_A", "start_date_local": "2026-12-20T09:00:00", "name": "Rennen"},
    {"id": 6, "category": "NOTE", "start_date_local": "2026-12-20T09:00:00", "name": "Notiz"},
    {"id": 7, "category": "WORKOUT", "start_date_local": "2026-12-20", "name": "Nur Datum"},
    {"id": 8, "category": "WORKOUT", "start_date_local": "2026-12-20T10:00:00", "name": "Alpha"},
    {"id": 9, "category": "WORKOUT", "start_date_local": "2026-12-20T10:00:00", "name": "Beta"},
    {"id": 10, "category": "WORKOUT", "name": "Ohne Datum"},
    {"id": 11, "category": "WORKOUT", "start_date_local": "2026-12-16T06:00:00", "name": "Ümlaut Ö Ärger"},
    "kein Objekt",
]

RIDE_WORKOUT = {
    "id": "ev-101",
    "category": "WORKOUT",
    "type": "Ride",
    "indoor": True,
    "start_date_local": "2026-12-16T17:45:00",
    "name": "Schwelle | 3x8",
    "description": "Einfahren\n```\nRampe\n```\nZügig|weiter",
    "moving_time": None,
    "joules": 1234567.0,
    "icu_training_load": 96,
    "icu_intensity": 84.5,
    "target": "POWER",
    "tags": ["Schwelle", "", "Intervall"],
    "icu_ftp": None,
    "workout_doc": {
        "duration": 4200,
        "zoneTimes": [{"id": "Z1", "secs": 900}, {"id": "Z2", "secs": 1200}, {"id": "SS", "secs": 300},
                      {"id": "Z4", "secs": 1800}, {"id": "Z5", "secs": 0}],
        "hrZoneTimes": [600, 1200, 1500, 0],
        "steps": [
            {"duration": 600, "text": "Einrollen", "warmup": True, "power": {"units": "%ftp", "start": 50, "end": 70}, "ramp": True,
             "cadence": {"units": "rpm", "value": 90}},
            {"reps": 3, "steps": [
                {"duration": 480, "power": {"units": "%ftp", "value": 95}, "hr": {"units": "%lthr", "value": 88}},
                {"duration": 240, "power": {"units": "%ftp", "value": 55}, "until_lap_press": True},
            ]},
            {"duration": 300, "power": {"units": "power_zone", "value": 2}, "text": "locker"},
            {"duration": 180, "power": {"units": "w", "value": 300}, "maxeffort": True},
            {"distance": 1500, "freeride": True, "text": "frei"},
            {"duration": 120, "power": {"units": "%ftp", "start": 40, "end": 120}, "ramp": True,
             "_power": {"units": "w", "start": 100, "end": 300}},
            {"duration": 600, "cooldown": True, "hr": {"units": "%hr", "start": 60, "end": 70}},
        ],
    },
}

RUN_WORKOUT = {
    "id": "ev-202",
    "category": "WORKOUT",
    "type": "Run",
    "indoor": False,
    "start_date_local": "2026-12-17T00:00:00",
    "name": "Tempo",
    "description": "",
    "distance": 12500.0,
    "icu_training_load": None,
    "icu_intensity": 0.8,
    "target": "pace",
    "workout_doc": {
        "steps": [
            {"duration": 900, "warmup": True, "pace": {"units": "%pace", "start": 70, "end": 75}, "hr": {"units": "%hr", "value": 75}},
            {"reps": 2, "steps": [
                {"duration": 300, "pace": {"units": "%pace", "value": 95}, "_pace": {"units": "pace", "value": 240}},
                {"distance": 400, "pace": {"units": "%xyz", "value": 110}, "hr": {"units": "bpm", "start": 150, "end": 170}},
            ]},
            {"duration": 600, "cadence": {"start": 160, "end": 170}, "freeride": True, "text": "locker laufen"},
            {"duration": 300, "pace": {"units": "%pace", "value": 80}, "ramp": True, "maxeffort": False},
        ],
        "zoneTimes": [0, 300],
        "paceZoneTimes": [{"id": "Z1", "secs": 500}, {"id": "Z2", "secs": 700}, {"id": "Z3", "secs": 200}],
    },
}

NOSTRUCT_WORKOUT = {
    "id": 303,
    "category": "WORKOUT",
    "type": "VirtualRide",
    "start_date_local": "2026-12-18T00:00:00",
    "description": "Nur Text, keine Struktur.",
    "moving_time": 0,
    "workout_doc": {"duration": 2700, "target": "hr", "distance": 0},
    "indoor": None,
    "tags": None,
}

PERCENT_NO_REF_WORKOUT = {
    "id": "ev-404",
    "category": "WORKOUT",
    "type": "Ride",
    "start_date_local": "2026-12-19T06:05:00",
    "name": "Ohne Bezug",
    "workout_doc": {
        "steps": [
            {"duration": 300, "power": {"units": "%ftp", "value": 80}},
            {"duration": 300, "power": {"units": "power_zone", "value": 3}, "ramp": True},
            {"duration": 60, "hr": {"units": "hr_zone", "value": 4}},
            {"duration": 60, "hr": {"units": "%lthr", "value": 90}},
        ],
    },
}

PLAN_MD_CASES = [
    ("gross", {"events": EVENTS_SELECT + [RIDE_WORKOUT, RUN_WORKOUT, NOSTRUCT_WORKOUT, PERCENT_NO_REF_WORKOUT],
               "profile": PROFILE_FULL, "oldest": "2026-12-15", "newest": "2026-12-28"}),
    ("leer", {"events": [{"id": 9, "category": "NOTE", "start_date_local": "2026-12-16T08:00:00"}],
              "profile": PROFILE_FULL, "oldest": "2026-12-15", "newest": "2026-12-21"}),
    ("ohne_profil", {"events": [RIDE_WORKOUT, RUN_WORKOUT], "profile": PROFILE_NO_FTP,
                     "oldest": "2026-12-15", "newest": "2026-12-20"}),
    ("sonderzeichen", {"events": [dict(RIDE_WORKOUT, name="Pipe | und\nZeilenumbruch", id=None)],
                       "profile": None, "oldest": "2026-12-16", "newest": "2026-12-16"}),
]


def plan_md_pipeline(events, profile, oldest, newest):
    selected = training_plan.select_planned_workouts(events, oldest, newest)
    workouts = [training_plan.extract_planned_workout(e, profile) for e in selected]
    return workouts


def build_plan_cases():
    cases = []
    cases.append({
        "name": "auswahl_zeitraum_kategorie",
        "type": "select",
        "input": {"events": EVENTS_SELECT, "oldest": "2026-12-15", "newest": "2026-12-29"},
        "expected": training_plan.select_planned_workouts(EVENTS_SELECT, "2026-12-15", "2026-12-29"),
    })
    for name, event, profile in [
        ("extract_rad_ftp_prozent", RIDE_WORKOUT, PROFILE_FULL),
        ("extract_lauf_pace", RUN_WORKOUT, PROFILE_FULL),
        ("extract_ohne_struktur", NOSTRUCT_WORKOUT, PROFILE_FULL),
        ("extract_ohne_bezug", PERCENT_NO_REF_WORKOUT, PROFILE_NO_FTP),
        ("extract_ohne_profil", RIDE_WORKOUT, None),
    ]:
        cases.append({
            "name": name,
            "type": "extract",
            "input": {"event": event, "profile": profile},
            "expected": training_plan.extract_planned_workout(event, profile),
        })
    md_list = []
    for name, data in PLAN_MD_CASES:
        workouts = plan_md_pipeline(data["events"], data["profile"], data["oldest"], data["newest"])
        md = training_plan.build_plan_markdown(workouts, data["profile"], data["oldest"], data["newest"],
                                               generated_at=FROZEN_NOW)
        md_file = "plan_md_%s.md" % name
        write_text(md_file, md)
        md_list.append({"name": name, "type": "markdown", "input": data,
                        "generated_at": "2026-12-15T09:30:00", "expected_md": md_file})
    cases.extend(md_list)
    return cases


# ---------------------------------------------------------------------------
# export_support
# ---------------------------------------------------------------------------

def act(i, day, typ="Ride", **extra):
    base = {"id": i, "name": "Einheit %s" % i, "type": typ, "start_date_local": "%sT08:00:00" % day,
            "sport": "running" if typ in ("Run", "TrailRun") else "cycling"}
    base.update(extra)
    return base


ACTS_FULL = [
    act(101, "2026-12-15", stub_deep={"power_curve": {"5s": 500}, "pacing_segments": [1, 2]}),
    act(102, "2026-12-14", "Run", stub_deep={"pace_curve": {"5s": 4}}),
    act(103, "2026-12-10", stub_deep={"detected_efforts": [], "power_curve": {"1min": 200}}),
    act(104, "2026-11-01", stub_deep={}),
    act(105, "2026-10-05", stub_deep={"power_timeseries": [1, 2, 3]}),
    act(106, "2026-12-09T23:30:00", stub_deep={"power_curve": {"5s": 1}}),
    act(107, "2026-12-15", "VirtualRide", stub_deep={}),
]

ACTS_CURVE = [
    act(201, "2026-06-01", stub_deep={}),
    act(202, "2026-06-02", "Run", stub_deep={}),
    act(203, "2026-06-03", stub_deep={"power_curve": {"5s": 9}}),
    act(204, "2026-06-04", stub_deep={}, power_curve_unavailable=True),
    act(205, "2026-06-05", stub_deep={}),
    act(206, "2026-06-06", stub_deep={}),
]

CACHE_V1 = {
    "meta": {"schema": 1},
    "activities": [
        {"id": 1, "start_date_local": "2026-06-01T08:00:00", "power_curve_unavailable": True,
         "deep_analysis": {"x": 1.0}},
        {"id": 2, "start_date_local": "2026-06-02T08:00:00", "sport": "cycling", "watts": float("nan"),
         "deep_analysis": {"power_curve": {"5s": float("inf")}}},
    ],
}


def ids_of(items):
    return [str(a.get("id")) for a in items]


def build_export_cases():
    cases = []

    def add(name, fn, inp, expected):
        cases.append({"name": name, "fn": fn, "input": inp, "expected": expected})

    # needs_power_curve
    for label, item in [
        ("ride_ohne_kurve", act(1, "2026-12-01", stub_deep={})),
        ("ride_mit_kurve", act(2, "2026-12-01", stub_deep={"power_curve": {"5s": 1}})),
        ("lauf", act(3, "2026-12-01", "Run", stub_deep={})),
        ("vermerk", act(4, "2026-12-01", stub_deep={}, power_curve_unavailable=True)),
        ("kein_objekt", "x"),
    ]:
        add("needs_power_curve_" + label, "needs_power_curve", {"act": item},
            export_support.needs_power_curve(item))

    # strip_timeseries
    ts_act = act(5, "2026-12-01", stub_deep={"power_timeseries": [{"t": 0, "w": 100}, {"t": 1, "w": 200}],
                                             "pace_timeseries": [9], "detected_efforts": [1], "series_profile": [7]})
    ts_act_pace = act(6, "2026-12-01", "Run", stub_deep={"pace_timeseries": [{"t": 0}], "pace_curve": {"5s": 3}})
    ts_act_profile = act(7, "2026-12-01", stub_deep={"power_timeseries": [{"t": 0, "w": 1}], "series_profile": [{"x": 1}]})
    ts_act_empty = act(8, "2026-12-01", stub_deep={"power_timeseries": []})
    for label, item in [("mit_zeitreihe", ts_act), ("pace_zeitreihe", ts_act_pace),
                        ("profil_bleibt", ts_act_profile), ("leere_reihe", ts_act_empty),
                        ("ohne_deep", act(9, "2026-12-01"))]:
        original = copy.deepcopy(item)
        stripped = export_support.strip_timeseries(item)
        assert item == original, "Original darf nicht verändert werden"
        add("strip_timeseries_" + label, "strip_timeseries", {"activity": item}, stripped)

    # migrate_cache
    cache = copy.deepcopy(CACHE_V1)
    changed = export_support.migrate_cache(cache)
    add("migrate_v1", "migrate_cache", {"cache": copy.deepcopy(CACHE_V1)}, {"changed": changed, "cache": cache})
    cache2 = {"meta": {"schema": 2}, "activities": [{"id": 1, "power_curve_unavailable": True}]}
    changed2 = export_support.migrate_cache(cache2)
    add("migrate_v2_unveraendert", "migrate_cache", {"cache": {"meta": {"schema": 2}, "activities": [{"id": 1, "power_curve_unavailable": True}]}},
        {"changed": changed2, "cache": cache2})
    cache3 = {"activities": [{"id": 5}]}
    changed3 = export_support.migrate_cache(cache3)
    add("migrate_ohne_meta", "migrate_cache", {"cache": {"activities": [{"id": 5}]}}, {"changed": changed3, "cache": cache3})

    # select_recent_window
    for label, days in [("sieben", 7), ("eins", 1), ("null", 0)]:
        inp = {"activities": ACTS_FULL, "days": days, "today": TODAY}
        add("select_recent_window_" + label, "select_recent_window", inp,
            export_support.select_recent_window(copy.deepcopy(ACTS_FULL), days, date_of(TODAY)))

    # select_backfill_activities
    cached = [{"id": 101, "deep_analysis": {"pacing_segments": [1]}}, {"id": 102}, {"id": 105}, {"id": 999, "deep_analysis": {"detected_efforts": []}}]
    for label, limit, exclude in [("alle", None, None), ("begrenzt", 2, ["103"]), ("negativ", -2, None)]:
        inp = {"activities": ACTS_FULL, "cached": cached, "exclude_ids": exclude, "limit": limit}
        add("select_backfill_" + label, "select_backfill_activities", inp,
            export_support.select_backfill_activities(copy.deepcopy(ACTS_FULL), copy.deepcopy(cached), exclude, limit))

    # remove_deleted_in_window
    cached_w = [act(1, "2026-12-15"), act(2, "2026-12-14"), act(3, "2026-12-01"), act(4, "2026-12-16")]
    api_w = [act(2, "2026-12-14"), act(3, "2026-12-01")]
    kept, removed = export_support.remove_deleted_in_window(copy.deepcopy(cached_w), copy.deepcopy(api_w), "2026-12-09")
    add("remove_deleted_in_window", "remove_deleted_in_window",
        {"cached": cached_w, "api": api_w, "first_day": "2026-12-09"}, {"kept": kept, "removed": removed})

    # select_new_activities
    for label, limit in [("standard", 5), ("ohne_limit", 0), ("eng", 1)]:
        inp = {"activities": ACTS_FULL, "cached": [{"id": 101}, {"id": "103"}], "limit": limit}
        add("select_new_" + label, "select_new_activities", inp,
            export_support.select_new_activities(copy.deepcopy(ACTS_FULL), [{"id": 101}, {"id": "103"}], limit))

    # Planfenster
    for label, value in [("stdwert", None), ("sieben", "7"), ("unbekannt", "9"), ("text", "abc"), ("ganzzahl", 21)]:
        add("normalize_plan_days_" + label, "normalize_plan_days", {"value": value},
            export_support.normalize_plan_days(value))
        add("plan_window_" + label, "plan_window", {"days": value, "today": TODAY},
            list(export_support.plan_window(value, date_of(TODAY))))

    # Detailfenster
    for label, weeks in [("stdwert", None), ("acht", "8"), ("unbekannt", 5), ("sechzehn", 16)]:
        add("normalize_detail_weeks_" + label, "normalize_detail_weeks", {"value": weeks},
            export_support.normalize_detail_weeks(weeks))
    for label, weeks in [("zwoelf", 12), ("acht", 8)]:
        add("select_detail_window_" + label, "select_detail_window",
            {"cached": ACTS_FULL, "weeks": weeks, "today": TODAY},
            export_support.select_detail_window(copy.deepcopy(ACTS_FULL), weeks, date_of(TODAY)))
    add("select_date_range", "select_date_range",
        {"activities": ACTS_FULL, "first": "2026-12-01", "last": "2026-12-14"},
        export_support.select_date_range(copy.deepcopy(ACTS_FULL), "2026-12-01", "2026-12-14"))

    # Doppelgänger (nur Hinweis)
    dup_acts = [
        act(301, "2026-12-15T10:00:00"),
        act(302, "2026-12-15T10:03:00"),
        act(303, "2026-12-15T10:20:00", "Run"),
        act(304, "2026-12-15T10:04:00", "Run"),
        act(305, "2026-12-15T10:05:00", type=None, sport="cycling"),
        act(306, "2026-12-15T10:05:30", "Ride", id="301"),
        {"id": 307, "start_date_local": "ungueltig"},
    ]
    add("find_possible_duplicates", "find_possible_duplicates",
        {"activities": dup_acts, "window_sec": 300},
        export_support.find_possible_duplicates(copy.deepcopy(dup_acts), 300))

    # upsert_cache_activities
    cache_list = [
        {"id": 1, "start_date_local": "2026-12-10T08:00:00", "notes": "alt", "context_factors": {"rpe": 5},
         "deep_analysis": {"power_curve": {"5s": 1}}, "deep_missing": True},
        {"id": 2, "start_date_local": "2026-12-12T08:00:00", "recovery_context": {"hrv": 40}},
        {"id": 3, "start_date_local": "2026-12-01T08:00:00"},
    ]
    new_list = [
        {"id": 2, "start_date_local": "2026-12-12T08:00:00", "name": "neu", "deep_analysis": {"pacing_segments": [1]},
         "deep_complete": True, "series_profile": None, "deep_analysis_extra": 1,
         "deep_analysis_ts": None, "stub": "x", "power_timeseries": None},
        {"id": 1, "start_date_local": "2026-12-10T08:00:00", "deep_analysis": {"pacing_segments": [2]}},
        {"id": 4, "start_date_local": "2026-12-14T08:00:00", "deep_analysis": {"power_timeseries": [1]}, "deep_complete": True},
        {"start_date_local": "2026-12-13T08:00:00", "name": "ohne id"},
        "kein Objekt",
    ]
    add("upsert_cache_activities", "upsert_cache_activities",
        {"cache": cache_list, "new": new_list},
        export_support.upsert_cache_activities(copy.deepcopy(cache_list), copy.deepcopy(new_list)))

    # backfill_power_curves
    for label, beh, cache_in, limit, throttle in [
        ("nur_fehlende", {}, {"activities": copy.deepcopy(ACTS_CURVE)}, 400, 0.25),
        ("fehler_und_leer", {"curve_errors": ["201"], "curve_none": ["204"], "curves": {"203": {"5s": 1}}},
         {"activities": copy.deepcopy(ACTS_CURVE)}, 400, 0.0),
        ("abbruch", {"cancel_after": 2}, {"activities": copy.deepcopy(ACTS_CURVE)}, 400, 0.0),
        ("grenze", {}, {"activities": copy.deepcopy(ACTS_CURVE)}, 2, 0.0),
        ("leerer_cache", {}, {"activities": []}, 400, 0.0),
        ("speichern_fehler", {"save_fail_calls": [1]}, {"activities": copy.deepcopy(ACTS_CURVE) * 3}, 400, 0.0),
    ]:
        add("backfill_" + label, "backfill_power_curves",
            {"cache": cache_in, "behaviour": beh, "limit": limit, "throttle": throttle},
            run_backfill(beh, cache_in, limit, throttle))

    # process_full_depth
    for label, beh, acts, keep in [
        ("ohne_fehler", {}, ACTS_FULL[:3], True),
        ("fehler_und_unvollstaendig", {"fail_ids": ["102"], "missing_deep_ids": ["103"]}, ACTS_FULL[:4], False),
        ("abbruch", {"cancel_after": 1}, ACTS_FULL[:4], True),
        ("speichern_fehler", {"save_fail_calls": [1]}, ACTS_FULL * 2, False),
    ]:
        add("process_full_depth_" + label, "process_full_depth",
            {"activities": acts, "wellness": WELLNESS, "profile": PROFILE_FULL, "cache": {"activities": []},
             "behaviour": beh, "keep_full": keep, "throttle": 0.25},
            run_process(beh, acts, keep))

    # run_one_click
    base_cache = {"meta": {"schema": 2}, "activities": [copy.deepcopy(ACTS_FULL[3]), copy.deepcopy(ACTS_FULL[4])]}
    run_cases = [
        ("ablauf_voll", {"activities": ACTS_FULL, "wellness": WELLNESS, "cache": base_cache, "behaviour": {}}),
        ("ohne_wellness", {"activities": ACTS_FULL, "wellness": WELLNESS, "cache": base_cache,
                           "behaviour": {}, "include_wellness": False}),
        ("wellness_fehler", {"activities": ACTS_FULL, "wellness": {}, "wellness_error": "Zeitüberschreitung",
                             "cache": base_cache, "behaviour": {}}),
        ("leere_liste", {"activities": [], "wellness": {}, "cache": {"activities": []}, "behaviour": {}}),
        ("abbruch_frueh", {"activities": ACTS_FULL, "wellness": WELLNESS, "cache": base_cache,
                           "behaviour": {"cancel_after": 2}}),
        ("abbruch_nachlauf", {"activities": ACTS_FULL, "wellness": WELLNESS, "cache": base_cache,
                              "behaviour": {"cancel_after": 4}}),
        ("fehler_und_luecken", {"activities": ACTS_FULL + [act(108, "2026-12-13", "Run", stub_deep={})],
                                "wellness": WELLNESS, "cache": base_cache,
                                "behaviour": {"fail_ids": ["107"], "missing_deep_ids": ["101"],
                                              "curve_errors": ["104"], "curve_none": ["103"]}}),
        ("speicherfehler", {"activities": ACTS_FULL, "wellness": WELLNESS, "cache": base_cache,
                            "behaviour": {"save_fail_calls": [2, 5]}}),
        ("kontext_bleibt", {"activities": ACTS_FULL, "wellness": WELLNESS,
                            "cache": {"activities": [dict(copy.deepcopy(ACTS_FULL[0]), context_factors={"rpe": 7})]},
                            "behaviour": {}}),
        ("wiederholbar", {"activities": ACTS_FULL, "wellness": WELLNESS,
                          "cache": {"activities": [dict(copy.deepcopy(ACTS_FULL[0]), deep_complete=True)]},
                          "behaviour": {}, "detail_weeks": 8}),
    ]
    for label, extra in run_cases:
        inp = {"profile": PROFILE_FULL, "include_wellness": extra.get("include_wellness", True),
               "detail_weeks": extra.get("detail_weeks", 12), "today": TODAY, "throttle": 0.25,
               "athlete_id": "42"}
        inp.update(extra)
        add("run_one_click_" + label, "run_one_click", inp, run_one_click_expected(inp))

    # Trainingsplan-Export
    add("export_training_plan", "export_training_plan",
        {"events": EVENTS_SELECT + [RIDE_WORKOUT], "profile": PROFILE_FULL, "days": "14", "today": TODAY},
        export_plan_expected({"events": EVENTS_SELECT + [RIDE_WORKOUT], "profile": PROFILE_FULL, "days": "14"}))
    add("export_training_plan_leer", "export_training_plan",
        {"events": [], "profile": None, "days": 7, "today": TODAY},
        export_plan_expected({"events": [], "profile": None, "days": 7}))
    return cases


WELLNESS = {
    "2026-12-15": {"hrv": 52, "restingHR": 48, "sleepScore": 81},
    "2026-12-14": {"hrv": 47.5, "restingHR": 50},
    "2026-10-05": {"hrv": 60},
}


def date_of(text):
    return _dt.date.fromisoformat(text)


def run_backfill(beh, cache_in, limit, throttle):
    cache = copy.deepcopy(cache_in)
    api = StubApi(beh)
    rec = Recorder(beh)
    texts = []
    FakeTime.sleeps = []
    filled = export_support.backfill_power_curves(
        lambda act_id: api.fetch_power_curve_only(None, act_id),
        cache,
        should_cancel=rec.should_cancel,
        status_cb=lambda text: texts.append([text]),
        save_cb=rec.save,
        limit=limit,
        throttle=throttle,
    )
    return {"filled": filled, "cache": cache, "status": texts, "saves": rec.saves,
            "sleeps": list(FakeTime.sleeps), "curve_calls": api.curve_calls, "cancel_calls": rec.cancel_calls}


def run_process(beh, acts, keep):
    cache = {"activities": []}
    api = StubApi(beh)
    rec = Recorder(beh)
    FakeTime.sleeps = []
    result = export_support.process_full_depth(
        api, None, copy.deepcopy(acts), copy.deepcopy(WELLNESS), copy.deepcopy(PROFILE_FULL), cache,
        should_cancel=rec.should_cancel, status_cb=rec.status, save_cb=rec.save,
        progress=(0.15, 0.4), label="Analysiere", keep_full=keep, throttle=0.25)
    return {"result": result, "cache": cache, "status": rec.status_log, "saves": rec.saves,
            "sleeps": list(FakeTime.sleeps), "cancel_calls": rec.cancel_calls}


def run_one_click_expected(inp):
    beh = inp.get("behaviour", {})
    cfg = dict(beh)
    cfg["activities"] = inp.get("activities", [])
    cfg["wellness"] = inp.get("wellness", {})
    if "wellness_error" in inp:
        cfg["wellness_error"] = inp["wellness_error"]
    api = StubApi(cfg)
    rec = Recorder(beh)
    cache = copy.deepcopy(inp.get("cache", {"activities": []}))
    FakeTime.sleeps = []
    result = export_support.run_one_click(
        api, None, inp.get("athlete_id", "42"), copy.deepcopy(inp["profile"]), cache,
        include_wellness=inp.get("include_wellness", True),
        detail_weeks=inp.get("detail_weeks", 12),
        should_cancel=rec.should_cancel, status_cb=rec.status, save_cb=rec.save,
        today=date_of(TODAY), throttle=0.25)
    return {"result": result, "cache": cache, "status": rec.status_log, "saves": rec.saves,
            "sleeps": list(FakeTime.sleeps), "wellness_calls": api.wellness_calls,
            "curve_calls": api.curve_calls, "cancel_calls": rec.cancel_calls}


def export_plan_expected(inp):
    api = StubApi({"events": inp["events"]})
    markdown, count = export_support.export_training_plan(
        api, None, "42", inp["profile"], inp["days"], today=date_of(TODAY))
    return {"markdown": markdown, "count": count}


def build_api_cases():
    cases = []

    def add(name, fn, inp, expected):
        cases.append({"name": name, "fn": fn, "input": inp, "expected": expected})

    settings_a = {
        "id": 7, "name": "Testathlet", "icu_weight": 71.5, "icu_date_of_birth": "1990-06-15",
        "icu_resting_hr": 46,
        "sportSettings": [
            {"types": ["Ride", "VirtualRide"], "ftp": 250, "indoor_ftp": 240, "w_prime": 15000, "p_max": 900,
             "lthr": 165, "max_hr": 190, "sweet_spot_min": 88, "sweet_spot_max": 94,
             "power_zones": [55, 75, 90, 105, 120, 150, 999], "power_zone_names": ["A", "B", "C", "D", "E", "F", "G"]},
            {"types": ["Run", "TrailRun"], "ftp": 260, "threshold_pace": 4.0, "lthr": 170, "max_hr": 195,
             "pace_zones": [77.5, 87.7, 999]},
        ],
    }
    settings_b = {
        "icu_weight": 0, "weight": "69,5", "icu_date_of_birth": "1985-12-31",
        "sportSettings": [{"types": ["GravelRide"], "ftp": "0", "indoor_ftp": None, "zones": [50, 999]}],
    }
    settings_c = {"id": 9, "sportSettings": [{"types": "Ride", "ftp": -5, "sweet_spot_min": 94, "sweet_spot_max": 88}],
                  "icu_date_of_birth": "kaputt"}
    settings_d = {"sportSettings": "keine Liste", "icu_weight": None}
    for label, athlete in [("voll", settings_a), ("gemischt", settings_b), ("negativ", settings_c),
                           ("leer", None), ("ohne_liste", settings_d)]:
        add("parse_athlete_settings_" + label, "parse_athlete_settings", {"athlete": athlete},
            intervals_api.parse_athlete_settings(copy.deepcopy(athlete)))

    thresholds = intervals_api.parse_athlete_settings(copy.deepcopy(settings_a))
    body = {"weight_kg": 70.2, "vo2max": None, "trend": 1.5}
    add("build_profile_voll", "build_profile",
        {"conf": {"max_hr": 188, "age": 41, "vo2max": "54,0"}, "thresholds": thresholds, "body": body,
         "athlete": {"weight_kg": 71.5, "age": 35, "resting_hr": 46}},
        intervals_api.build_profile({"max_hr": 188, "age": 41, "vo2max": "54,0"}, thresholds, body,
                                    {"weight_kg": 71.5, "age": 35, "resting_hr": 46}))
    add("build_profile_nur_konfig", "build_profile",
        {"conf": {"max_hr": "190.0", "age": "x"}, "thresholds": None, "body": None, "athlete": None},
        intervals_api.build_profile({"max_hr": "190.0", "age": "x"}, None, None, None))
    add("build_profile_fallback_gewicht", "build_profile",
        {"conf": {}, "thresholds": intervals_api.parse_athlete_settings(copy.deepcopy(settings_b)),
         "body": {}, "athlete": {"weight_kg": None, "age": None}},
        intervals_api.build_profile({}, intervals_api.parse_athlete_settings(copy.deepcopy(settings_b)), {},
                                    {"weight_kg": None, "age": None}))

    curve_a = {"secs": [5, 15, 60, 300, 3600, 7200, 5.0], "watts": [900, 800.7, 400, 250.9, 200, 100, 1]}
    curve_b = {"secs": [30, 60, 120], "watts": [None, 300, "250"]}
    curve_c = {"secs": ["5", 15], "watts": [1, 2]}
    for label, pc in [("voll", curve_a), ("lueckenhaft", curve_b), ("text", curve_c),
                      ("keine_liste", {"secs": 5}), ("leer", {}), ("keine_map", [1, 2])]:
        try:
            expected = py_power_curve(pc)
        except Exception as ex:  # noqa: BLE001 - Fehlerfall ist Teil des Vertrags
            expected = {"error": type(ex).__name__}
        add("power_curve_" + label, "power_curve_from_response", {"response": pc}, expected)

    for label, err in [
        ("404", intervals_api.IntervalsApiError("x", 404)),
        ("422", intervals_api.IntervalsApiError("x", 422)),
        ("500", intervals_api.IntervalsApiError("x", 500)),
        ("429", intervals_api.IntervalsApiError("x", 429)),
        ("ohne_status", intervals_api.IntervalsApiError("x")),
        ("netz", ConnectionError("netz")),
        ("kein_fehler", None),
    ]:
        add("is_permanent_absence_" + label, "is_permanent_absence",
            {"status": None if err is None or isinstance(err, ConnectionError) else err.status_code,
             "kind": "none" if err is None else ("api" if isinstance(err, intervals_api.IntervalsApiError) else "other")},
            intervals_api.is_permanent_absence(err))

    for label, text in [("minsec", "4:30"), ("sekunden", "270"), ("komma", "4,5"), ("leer", ""),
                        ("kaputt", "x:y"), ("null", "0")]:
        add("parse_pace_" + label, "parse_pace_to_speed", {"text": text},
            intervals_api.parse_pace_to_speed(text))

    for label, birth in [("vor_geburtstag", "1990-12-16"), ("am_tag", "1990-12-15"), ("kaputt", None)]:
        add("age_from_birthdate_" + label, "age_from_birthdate", {"birthdate": birth, "today": TODAY},
            intervals_api.age_from_birthdate(birth, date_of(TODAY)))
    return cases


def py_power_curve(pc):
    return intervals_api.analysis.power_curve_from_response(copy.deepcopy(pc))


def build_helper_cases():
    cases = []
    for text in ["1.5", " 2 ", "1,5", "1_000.5", "-3", "+4", "1e3", "inf", "-inf", "nan", "x", "", "1.", ".5", "1__0"]:
        try:
            value = float(text)
            cases.append({"fn": "float", "input": text, "expected": repr(value)})
        except ValueError:
            cases.append({"fn": "float", "input": text, "expected": None})
    for text in ["12", " 7 ", "+3", "1_000", "12.0", "x", "", "-0"]:
        try:
            cases.append({"fn": "int", "input": text, "expected": str(int(text))})
        except ValueError:
            cases.append({"fn": "int", "input": text, "expected": None})
    for value in [5, 5.5, "7.5", "8", " 9 ", "x", True, None, "1_000", "nan", 12.9, -3.7]:
        cases.append({"fn": "safe_float", "input": value,
                      "expected": repr(real_analysis.safe_cast(value, float)) if real_analysis.safe_cast(value, float) is not None else "None"})
        res = real_analysis.safe_cast(value, int)
        cases.append({"fn": "safe_int", "input": value, "expected": repr(res)})
    for speed in [4.0, 0.0, 2.5, 3.3333]:
        pace = real_analysis.speed_to_pace(speed)
        cases.append({"fn": "fmt_pace", "input": speed, "expected": training_plan._fmt_pace(pace)})
    for secs in [0, 59, 60, 4500, 3600, 5400, 7261]:
        cases.append({"fn": "format_duration", "input": secs, "expected": real_analysis.format_duration(secs)})
    for value in [0.5, 1.5, 2.5, -0.5, 2.675]:
        cases.append({"fn": "round0", "input": value, "expected": str(round(value))})
        cases.append({"fn": "round2", "input": value, "expected": repr(round(value, 2))})
    for value, dec in [(0.125, 2), (2.5, 0), (-0.0001, 1), (1234.5678, 1)]:
        cases.append({"fn": "fixed", "input": value, "expected": format(value, ".%df" % dec), "decimals": dec})
    return cases


def main():
    os.makedirs(OUT, exist_ok=True)
    bind_stubs()

    plan_cases = build_plan_cases()
    write_json("plan_cases.json", plan_cases)

    export_cases = build_export_cases()
    write_json("export_cases.json", export_cases)

    api_cases = build_api_cases()
    write_json("api_cases.json", api_cases)

    write_json("helpers_cases.json", build_helper_cases())

    print("plan_cases:", len(plan_cases), "export_cases:", len(export_cases), "api_cases:", len(api_cases))


if __name__ == "__main__":
    main()
