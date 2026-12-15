package de.ergcockpit.report

// Konstanten 1:1 aus intervals_analysis.py (gleiche Namen, gleiche Werte).

// --- Aktivitäts-Filter & Outdoor-Analyse ---
// Outdoor-/unstrukturierte Typen, die typischerweise keine geplanten Intervalle haben
// und daher von der Stream-Tiefen-Analyse profitieren.
val OUTDOOR_RIDE_TYPES: Set<String> = setOf("Ride", "GravelRide", "MountainBikeRide")
val RUN_TYPES: Set<String> = setOf("Run", "VirtualRun", "TrailRun")
// Lauf-Outdoor-Typen, die (ohne geplante Intervalle) von der Tiefen-Analyse profitieren.
val OUTDOOR_RUN_TYPES: Set<String> = setOf("Run", "TrailRun")
val VALID_ACTIVITY_TYPES: Set<String> = setOf("Ride", "VirtualRide", "GravelRide", "MountainBikeRide", "Indoor") + RUN_TYPES

// --- Stream-Tiefen-Analyse (Outdoor & Workouts) ---
const val EFFORT_FTP_FRACTION = 0.88     // Anteil der FTP, ab dem ein "Effort" beginnt
const val EFFORT_MIN_DURATION_SEC = 20   // Mindestdauer eines Efforts (nur sustained Efforts)
const val EFFORT_GAP_TOLERANCE_SEC = 5   // kurze Einbrüche unter Schwelle überbrücken
const val EFFORT_MAX_COUNT = 30          // nur die signifikantesten Efforts behalten
// Erweiterte Bestwerte-Dauern von 5s bis 60min
val POWER_CURVE_DURATIONS: List<Int> = listOf(5, 15, 30, 60, 120, 180, 300, 600, 1200, 1800, 3600)
const val TIMESERIES_MAX_POINTS = 500    // Obergrenze für downgesampelte Zeitreihe
const val POWER_HISTOGRAM_BAND_W = 25    // Breite der Watt-Bänder im Verteilungs-Histogramm

// --- Lauf-Pace-Analyse (für Läufe OHNE Power-Stream) ---
// Anteil der Schwellen-Geschwindigkeit (m/s), ab dem ein Lauf-"Effort" zählt.
const val EFFORT_PACE_FRACTION = 0.90
const val PACE_HISTOGRAM_BAND_SEC = 15   // Breite der Pace-Bänder im Histogramm (sek/km)

// Vermerk an einer Einheit: Die Tiefenanalyse war angefordert, der Stream-Abruf
// scheiterte aber vorübergehend (Netz, 5xx, 429). Ein späterer Lauf holt sie nach.
const val DEEP_MISSING_FLAG = "deep_missing"
// Vermerk: Die Einheit wurde mit voller Tiefenanalyse verarbeitet (Streams
// abgefragt, auch wenn sie nichts Auswertbares enthielten).
const val DEEP_DONE_FLAG = "deep_complete"

// Verdichtetes Verlaufsprofil (Stützpunkte), das im Cache bleibt, wenn die
// Sekunden-Zeitreihe vor dem Ablegen entfernt wird.
const val SERIES_PROFILE_KEY = "series_profile"
const val SERIES_PROFILE_POINTS = 60

// Schlüssel der Stream-Auswertung, an denen eine Einheit mit voller Tiefe
// erkennbar ist (ältere Cache-Einträge tragen DEEP_DONE_FLAG noch nicht).
val DEEP_STREAM_KEYS: List<String> = listOf("pacing_segments", "detected_efforts", "power_distribution",
    "pace_distribution", "power_timeseries", "pace_timeseries", SERIES_PROFILE_KEY)

// Die EF-Änderung je Phase (W2) erst ab dieser Dauer ausweisen: In kurzen Einheiten
// besteht Phase 1 fast nur aus Einfahren.
const val PHASE_EF_MIN_DURATION_SEC = 20 * 60

// Detailarchiv: so viele Wochen umfasst es (Einstellung), Standard 12.
val DETAIL_WEEKS_OPTIONS: List<Int> = listOf(8, 12, 16)
const val DETAIL_WEEKS_DEFAULT = 12

// --- Trendauswertung über Zeitblöcke ---
// Im Markdown dargestellte Dauern der Bestwerte-Kurven (berechnet wird über alle Dauern).
val MMP_DISPLAY_DURATIONS: List<String> = listOf("5s", "1min", "5min", "20min", "60min")
val PACE_DISPLAY_DURATIONS: List<String> = listOf("1min", "5min", "20min", "60min")

// Vergleichbare Grundlagen-Einheiten: Dauer ab 45 min und IF ≤ 0,75 (Coggan-Z2-Obergrenze).
const val ENDURANCE_MIN_DURATION_SEC = 2700
const val ENDURANCE_MAX_IF = 0.75

// Ab wie vielen Vortagen eine HRV-Baseline als belastbar gilt.
const val WELLNESS_BASELINE_MIN_DAYS = 10
const val WELLNESS_BASELINE_WINDOW_DAYS = 30

// HRV-Trend nach Plews et al. 2012: 7-Tage-Mittel von ln rMSSD gegen die eigene Baseline.
const val HRV_TREND_DAYS = 7
const val HRV_TREND_MIN_VALUES = 4

// Standard-Leistungszonen von Intervals.icu (Obergrenzen in % FTP, Coggan-Schema).
val DEFAULT_POWER_ZONES_PCT: List<Double> = listOf(55.0, 75.0, 90.0, 105.0, 120.0, 150.0, 999.0)
val POWER_ZONE_CLASSES: List<String> = listOf("Grundlage", "Grundlage", "Tempo", "Schwelle", "VO2max",
    "Anaerob", "Sprint / Neuromuskulär")
// Sweetspot-Band (Zusatzzone „SS“, überlappt Z3/Z4) in % FTP.
val DEFAULT_SWEET_SPOT_PCT: List<Double> = listOf(84.0, 97.0)
// Lauf: Klassengrenzen in % der Schwellengeschwindigkeit.
val DEFAULT_RUN_CLASS_PCT: List<Double> = listOf(94.3, 103.4, 111.5)

const val MANUAL_SOURCE = "Profileintrag"

// Entkopplung außerhalb dieses Bereichs ist ein Metrik-Zusammenbruch, kein Trainingsbefund.
const val DECOUPLING_PLAUSIBLE_RANGE = 50.0
// Ab diesem Wert ist eine Einheit erwähnenswert (Gruppenfahrt, Führungsarbeit sind normal).
const val DECOUPLING_NOTABLE_THRESHOLD = 15.0
