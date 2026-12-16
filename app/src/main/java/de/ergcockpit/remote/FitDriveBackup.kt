package de.ergcockpit.remote

import java.io.File

/** Sicherung einer FIT-Datei in Google Drive (umgesetzt von der Drive-Anbindung „Nach dem Training“). */
interface FitDriveBackup {
    /** Ein OAuth-Client ist vorhanden und Google Drive ist verbunden. */
    val driveReady: Boolean

    /**
     * Legt [file] im Drive-Unterordner für FIT-Dateien ab oder überschreibt die gleichnamige Datei.
     * Blockiert; wirft `DriveUnreachableException`, wenn Drive nicht erreichbar ist.
     *
     * @return angezeigter Ablageort
     */
    fun backupFit(file: File): String
}
