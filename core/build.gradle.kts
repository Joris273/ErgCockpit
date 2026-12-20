import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    api(libs.garmin.fit)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}

// Robuste DFA-α1-Auswertung einer FIT-Datei mit dem App-Code: gradlew :core:robustDfa -Pfit=<datei.fit> [-Pcsv=<ausgabe.csv>]
tasks.register<JavaExec>("robustDfa") {
    group = "application"
    description = "Wertet die hrv-Nachrichten einer FIT-Datei aus und schreibt eine CSV je Fenster"
    classpath = sourceSets["main"].runtimeClasspath
    mainClass.set("de.ergcockpit.core.dsp.robust.RobustDfaCli")
    args = listOfNotNull(findProperty("fit")?.toString(), findProperty("csv")?.toString())
}

tasks.test {
    useJUnit()
    testLogging {
        events("failed")
        showStandardStreams = false
    }
}
