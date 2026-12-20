package de.ergcockpit

import android.app.Application
import de.ergcockpit.data.AppLog
import de.ergcockpit.data.DiagnosticsBundle
import de.ergcockpit.data.FitArchive
import de.ergcockpit.data.LocalFitBackup
import de.ergcockpit.data.SecretStore
import de.ergcockpit.data.SessionRepository
import de.ergcockpit.data.SettingsStore
import de.ergcockpit.data.WorkoutRepository
import de.ergcockpit.data.db.AppDatabase
import de.ergcockpit.device.BleScanner
import de.ergcockpit.device.DeviceManager
import de.ergcockpit.device.DirconDiscovery
import de.ergcockpit.postride.PostRideCoordinator
import de.ergcockpit.remote.CloudSync
import de.ergcockpit.remote.HttpRunner
import de.ergcockpit.remote.IntervalsApi
import de.ergcockpit.remote.Secrets
import de.ergcockpit.remote.StravaApi
import de.ergcockpit.remote.UploadCoordinator
import de.ergcockpit.ride.DiagnosticsRecorder
import de.ergcockpit.ride.RideController
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.Json
import org.koin.android.ext.android.get
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.dsl.module

val appModule = module {
    single {
        // Befund H3: Ein Fehler in einer Hintergrundaufgabe wird protokolliert, statt die App zu beenden.
        val handler = CoroutineExceptionHandler { _, e ->
            Log.e("App", "Unbehandelter Fehler in einer Hintergrundaufgabe", e)
            runCatching { GlobalContext.get().get<AppLog>().warn("App", "Fehler in Hintergrundaufgabe: ${e.javaClass.simpleName}: ${e.message}") }
        }
        CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
    }
    single { Json { ignoreUnknownKeys = true } }
    single { AppDatabase.create(androidContext()) }
    single { SettingsStore(androidContext(), get(), get()) }
    single { SecretStore(androidContext()) }
    single<Secrets> { get<SecretStore>() }
    single { AppLog(get<AppDatabase>().eventLog(), get()) }
    single { FitArchive(androidContext()) }
    single { SessionRepository(get(), get(), get()) }
    single { WorkoutRepository(get(), get()) }
    single { DiagnosticsRecorder(get<FitArchive>()::diagDir) }
    single { DiagnosticsBundle(androidContext(), get(), get(), get(), get(), get()) }
    single { DeviceManager(androidContext(), get(), get(), get(), get()) }
    single { BleScanner(androidContext()) }
    single { DirconDiscovery(androidContext()) }
    single { HttpRunner(HttpRunner.defaultClient("ErgCockpit/${BuildConfig.VERSION_NAME} (Android)")) }
    single {
        val settings: SettingsStore = get()
        val secrets: SecretStore = get()
        IntervalsApi(get(), { settings.settings.value.intervalsBaseUrl }, { secrets.get(SecretStore.INTERVALS_API_KEY) })
    }
    single {
        val settings: SettingsStore = get()
        StravaApi(get(), get(), { settings.settings.value.stravaBaseUrl }, { settings.settings.value.stravaClientId })
    }
    single { LocalFitBackup(androidContext()) }
    single {
        UploadCoordinator(get(), get<AppDatabase>().uploads(), get(), get(), get(), get(), get(), get(), get<PostRideCoordinator>())
    }
    single { CloudSync(get(), get(), get(), get(), get(), get()) }
    single { RideController(androidContext(), get(), get(), get(), get(), get(), get(), get()) }
    single { PostRideCoordinator(androidContext(), get(), get<Secrets>(), get(), get()) }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidContext(this@App)
            modules(appModule)
        }
        // Befund H4: Stürzt die App ab, wird der Trainer – soweit die Verbindung noch steht – aus dem ERG-Modus
        // entlassen, bevor der bisherige Handler (Absturzdialog, Prozessende) übernimmt.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { get<RideController>().emergencyRelease("Absturz: ${e.javaClass.simpleName}") }
            previous?.uncaughtException(thread, e)
        }
        // Geräteverbindungen und liegen gebliebene Uploads sofort wieder aufnehmen
        get<DeviceManager>()
        get<UploadCoordinator>().resumePending()
    }
}
