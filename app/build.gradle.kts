plugins {
    // Kotlin kommt mit AGP 9 eingebaut (kein org.jetbrains.kotlin.android mehr)
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// Google-OAuth-Client (Typ Desktop-App) fuer den Drive-Abgleich von 'Nach dem Training'. Er wird beim Build aus
// einer Datei ausserhalb des Projekts gelesen und landet nur in der erzeugten BuildConfig, nie im Repository.
// Fehlt die Datei, bleibt beides leer; der Client laesst sich dann in den Einstellungen der App eintragen.
val driveClient: Pair<String, String> = run {
    val file = File(System.getProperty("user.home"), ".intervalsai/oauth_client.json")
    if (!file.isFile) return@run "" to ""
    try {
        val root = groovy.json.JsonSlurper().parseText(file.readText()) as? Map<*, *>
        val section = (root?.get("installed") ?: root?.get("web")) as? Map<*, *>
        ((section?.get("client_id") as? String) ?: "") to ((section?.get("client_secret") as? String) ?: "")
    } catch (e: Exception) {
        "" to ""
    }
}
fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

android {
    namespace = "de.ergcockpit"
    compileSdk = 37

    defaultConfig {
        applicationId = "de.ergcockpit"
        minSdk = 31
        // Ab 36 ignoriert Android auf großen Bildschirmen (≥ 600 dp) Ausrichtungs- und Größensperren;
        // das Cockpit hat dafür eigene Layouts für hoch, quer und Splitscreen.
        targetSdk = 37
        versionCode = 5
        versionName = "0.2.3"
        buildConfigField("String", "DRIVE_CLIENT_ID", quoted(driveClient.first))
        buildConfigField("String", "DRIVE_CLIENT_SECRET", quoted(driveClient.second))
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Das Kotlin-JVM-Ziel folgt mit eingebautem Kotlin (AGP 9) automatisch compileOptions.targetCompatibility.

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(project(":core"))
    implementation(project(":export"))
    implementation(project(":drive"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.koin.android)
    implementation(libs.koin.compose)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp.mockwebserver)
}

// Ein Aufruf von testDebugUnitTest soll auch die reinen JVM-Tests des Kernmoduls ausführen.
tasks.matching { it.name == "testDebugUnitTest" }.configureEach {
    dependsOn(":core:test")
    // VoiceAssetsTest liest die Aufnahmen als Dateien; ohne diese Angabe gälte der Test nach neuen Aufnahmen als erledigt
    inputs.dir("src/main/assets").withPathSensitivity(PathSensitivity.RELATIVE)
}
