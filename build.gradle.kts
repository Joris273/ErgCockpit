// AGP 9 bringt Kotlin selbst mit (eingebautes Kotlin); das Plugin org.jetbrains.kotlin.android entfällt. Die
// JVM-Module legen KGP aus libs.versions.toml auf den Klassenpfad, und das eingebaute Kotlin nutzt dann diese
// (höhere) Version statt der von AGP mitgebrachten. Compose-, Serialisierungs- und KSP-Plugin passen dazu.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
}

// Build-Ausgaben liegen außerhalb des Projektordners, weil C:\Python mit einem
// Cloud-Laufwerk synchronisiert wird und tausende Build-Dateien den Abgleich blockieren.
// Mit -PbuildInProject bleibt alles im Projekt (z. B. für CI ohne LOCALAPPDATA).
val externalBuildRoot: File? = System.getenv("LOCALAPPDATA")
    ?.takeIf { it.isNotBlank() && !providers.gradleProperty("buildInProject").isPresent }
    ?.let { File(it, "ErgCockpit/build") }

allprojects {
    externalBuildRoot?.let { root ->
        layout.buildDirectory.set(File(root, if (project == rootProject) "_root" else project.name))
    }
}
