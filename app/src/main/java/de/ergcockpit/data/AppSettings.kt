package de.ergcockpit.data

import de.ergcockpit.core.control.DfaGuardConfig
import de.ergcockpit.core.control.HrPlusConfig
import de.ergcockpit.core.domain.AthleteProfile
import de.ergcockpit.core.engine.EngineConfig
import de.ergcockpit.core.ftptest.RampConfig
import de.ergcockpit.core.ftptest.RpoConfig
import de.ergcockpit.core.physics.PhysicsParams
import kotlinx.serialization.Serializable
import kotlin.math.max

/** Art der Verbindung zum Trainer */
object TrainerTransport {
    const val BLE = "BLE"
    const val DIRCON = "DIRCON"
}

/**
 * Alle Einstellungen der App außer Geheimnissen (API-Key, Tokens: siehe [SecretStore]).
 * Wird als Ganzes gespeichert; neue Felder brauchen einen Standardwert.
 */
@Serializable
data class AppSettings(
    // Athlet
    val ftpW: Int = 250,
    /** [ftpW] stammt aus einem FTP-Test und ist neuer als der Wert im Profil bei Intervals.icu */
    val ftpFromTest: Boolean = false,
    /** FTP, die Intervals.icu zuletzt gemeldet hat; 0 = unbekannt */
    val profileFtpW: Int = 0,
    val maxHr: Int = 185,
    val lthr: Int = 165,
    val restingHr: Int = 50,
    val weightKg: Double = 75.0,
    val bikeKg: Double = 8.0,
    /** Obergrenzen der Leistungszonen in % FTP; leer = Standardzonen */
    val powerZonesPct: List<Int> = emptyList(),
    /** Obergrenzen der HF-Zonen in bpm; leer = aus LTHR abgeleitet */
    val hrZonesBpm: List<Int> = emptyList(),
    /** Sweet-Spot-Band in % FTP (Intervals.icu führt es getrennt von den Leistungszonen) */
    val sweetSpotMinPct: Int = AthleteProfile.DEFAULT_SWEET_SPOT_MIN_PCT,
    val sweetSpotMaxPct: Int = AthleteProfile.DEFAULT_SWEET_SPOT_MAX_PCT,
    val profileSyncedMs: Long = 0,

    // Physikmodell
    val crr: Double = 0.0040,
    val cdA: Double = 0.32,
    val rho: Double = 1.225,
    val drivetrainLoss: Double = 0.02,
    val useTrainerSpeed: Boolean = false,

    // HR+
    val hrPlusEnabled: Boolean = false,
    val hrLimitBpm: Int = 145,
    val hrSmoothingS: Int = 8,
    val hrStepDownW: Double = 3.0,
    val hrStepIntervalS: Int = 12,
    val hrRecoverBufferBpm: Double = 3.0,
    val hrFloorW: Double = 80.0,
    val hrFloorPct: Double = 60.0,
    val hrBoostEnabled: Boolean = true,
    val hrBoostCeilingPct: Int = 100,
    val useWorkoutHrAsLimit: Boolean = true,
    /** Grenze aus der HF-Zone ableiten, die zur Leistungszone des Schritts gehört */
    val hrLimitFromZone: Boolean = true,
    /** persönliche Korrektur der automatisch ermittelten Grenze in bpm */
    val hrLimitOffsetBpm: Int = 0,
    /** HR+ ruht in Erholungsabschnitten (Leistungszone 1) */
    val hrRestInRecovery: Boolean = true,

    // DFA a1
    val dfaGuardEnabled: Boolean = false,
    val dfaGuardTarget: Double = 0.75,

    // Geräte
    val simulator: Boolean = false,
    val trainerTransport: String = TrainerTransport.BLE,
    val trainerAddress: String = "",
    val trainerName: String = "",
    val dirconHost: String = "",
    val dirconPort: Int = 36866,
    val dirconName: String = "",
    val heartAddress: String = "",
    val heartName: String = "",
    val ecgEnabled: Boolean = true,

    // Ablauf
    val soundEnabled: Boolean = true,
    /** Lautstärke der Signaltöne relativ zur Medienlautstärke */
    val soundVolumePct: Int = 100,
    /** Sprachansagen (nächster Abschnitt, Serien, Halbzeit) */
    val voiceEnabled: Boolean = true,
    /** natürliche Stimme aus der App; `false` = Sprachausgabe des Geräts */
    val voiceNatural: Boolean = true,
    /** laufende Musik (z. B. Spotify) während Ton und Ansage leiser regeln */
    val duckMusic: Boolean = true,
    val softStartS: Int = 5,
    /** Cockpit: Nebenwerte (Distanz, NP, TSS …) eingeblendet – Zustand der Taste „Werte“ */
    val cockpitDetails: Boolean = false,

    // FTP-Tests (Auswahl auf der Übersicht)
    val rpoWarmupPct: Int = RpoConfig().warmupPct,
    /** Verschiebung der Startsteigung beider All-outs in Prozentpunkten */
    val rpoGradeShiftPct: Double = RpoConfig().gradeShiftPct,
    val rampStartW: Int = RampConfig().startW,
    val rampStepW: Int = RampConfig().stepW,

    // Intervals.icu
    val intervalsBaseUrl: String = "https://intervals.icu",
    val intervalsAutoUpload: Boolean = false,
    val intervalsAthleteName: String = "",

    // Strava
    val stravaBaseUrl: String = "https://www.strava.com",
    val stravaClientId: String = "",
    val stravaAutoUpload: Boolean = false,
    val stravaVirtualRide: Boolean = false,
    val stravaAthleteName: String = "",

    // Google Drive (Nach dem Training) – wie in der Python-App: Ordnername, optional feste Ordner-ID
    val driveFolderName: String = "NotebookLM_Intervals",
    val driveFolderId: String = "",

    // Datensicherung der FIT-Dateien, unabhängig von Intervals.icu und Strava
    /** Kopie jeder fertigen Fahrt nach Dokumente/ErgCockpit (bleibt bei Deinstallation erhalten) */
    val backupLocal: Boolean = true,
    /** Kopie jeder fertigen Fahrt in den Unterordner ErgCockpit_FIT des Drive-Ordners (wenn Drive verbunden ist) */
    val backupDrive: Boolean = true,

    // Diagnose
    /** Diagnosemodus: je Fahrt zusätzlich Sekundenprotokoll, Ereignisse und Rohpakete der Geräte mitschreiben */
    val diagnostics: Boolean = false,
) {
    val trainerConfigured: Boolean
        get() = simulator || if (trainerTransport == TrainerTransport.DIRCON) dirconHost.isNotBlank() else trainerAddress.isNotBlank()

    val heartConfigured: Boolean get() = simulator || heartAddress.isNotBlank()

    fun athlete(): AthleteProfile {
        val base = AthleteProfile(
            ftpW = ftpW, maxHr = maxHr, lthr = lthr, restingHr = restingHr,
            weightKg = weightKg, bikeKg = bikeKg, hrZoneUpperBpm = hrZonesBpm,
            sweetSpotMinPct = sweetSpotMinPct, sweetSpotMaxPct = sweetSpotMaxPct,
        )
        return if (powerZonesPct.isEmpty()) base else base.copy(powerZoneUpperPct = powerZonesPct)
    }

    /** Übernimmt die FTP aus einem Test. */
    fun withTestFtp(watts: Int): AppSettings = copy(ftpW = watts, ftpFromTest = true)

    /**
     * Übernimmt die FTP aus dem Profil. Eine Test-FTP bleibt stehen, bis das Profil einen neuen Wert meldet – sonst
     * machte der nächste Abgleich das Testergebnis unbemerkt rückgängig.
     */
    fun withProfileFtp(watts: Int): AppSettings {
        val unchanged = profileFtpW == 0 || watts == profileFtpW
        return if (ftpFromTest && unchanged && watts != ftpW) copy(profileFtpW = watts) else copy(ftpW = watts, ftpFromTest = false, profileFtpW = watts)
    }

    fun withManualFtp(watts: Int): AppSettings = copy(ftpW = watts, ftpFromTest = false)

    fun rpoConfig() = RpoConfig(warmupPct = rpoWarmupPct, gradeShiftPct = rpoGradeShiftPct)

    fun rampConfig() = RampConfig(startW = rampStartW, stepW = rampStepW)

    fun physics() = PhysicsParams(massKg = weightKg + bikeKg, crr = crr, cdA = cdA, rho = rho, drivetrainLoss = drivetrainLoss)

    fun hrPlus() = HrPlusConfig(
        limitBpm = hrLimitBpm,
        smoothingSeconds = hrSmoothingS,
        stepDownW = hrStepDownW,
        maxStepDownW = max(5.0, hrStepDownW),
        stepDownIntervalS = hrStepIntervalS,
        recoverBufferBpm = hrRecoverBufferBpm,
        floorWatts = hrFloorW,
        floorFraction = hrFloorPct / 100.0,
        boostCeilingW = if (hrBoostEnabled) ftpW * hrBoostCeilingPct / 100.0 else null,
    )

    fun engineConfig() = EngineConfig(
        athlete = athlete(),
        physics = physics(),
        hrPlus = hrPlus(),
        hrPlusEnabled = hrPlusEnabled,
        dfaGuard = DfaGuardConfig(targetAlpha = dfaGuardTarget),
        dfaGuardEnabled = dfaGuardEnabled,
        useWorkoutHrAsLimit = useWorkoutHrAsLimit,
        useTrainerSpeed = useTrainerSpeed,
        softStartSeconds = softStartS,
        hrLimitFromZone = hrLimitFromZone,
        hrLimitOffsetBpm = hrLimitOffsetBpm,
        hrPlusRestInRecovery = hrRestInRecovery,
    )
}
