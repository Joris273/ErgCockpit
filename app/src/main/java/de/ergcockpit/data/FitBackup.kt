package de.ergcockpit.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/**
 * Kopiert FIT-Dateien in den öffentlichen Ordner `Documents/ErgCockpit` (MediaStore, ab Android 10 ohne
 * Speicherrecht). Anders als der private App-Speicher bleibt dieser Ordner bei einer Deinstallation und bei
 * „Daten löschen“ erhalten und ist per USB oder Dateimanager erreichbar.
 *
 * Eine schon vorhandene Kopie gleichen Namens wird überschrieben, damit ein erneuter Versuch keine
 * „(1)“-Duplikate erzeugt. Nach einer Neuinstallation sieht die App ihre früheren Kopien nicht mehr
 * (Android ordnet sie der alten Installation zu); Android hängt dann an den Namen eine Nummer an.
 */
class LocalFitBackup(private val context: Context) {

    /** Kopiert [file] und liefert den angezeigten Ablageort. */
    fun copy(file: File): String {
        if (!file.isFile) throw IOException("FIT-Datei fehlt: ${file.name}")
        val resolver = context.contentResolver
        val existing = find(resolver, file.name)
        val uri = existing ?: resolver.insert(
            COLLECTION,
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            },
        ) ?: throw IOException("Der Ordner $DISPLAY_DIR ist nicht beschreibbar.")
        // Befund M8b: auch eine vorhandene Kopie vor dem Überschreiben verbergen; bricht das Schreiben ab, bleibt sie
        // „pending“ (unsichtbar) statt halb geschrieben sichtbar, und find() greift sie beim nächsten Versuch wieder auf
        if (existing != null) {
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 1) }, null, null)
        }
        try {
            // Befund M12: vor dem Freigeben (IS_PENDING = 0) auf die Platte zwingen
            val written = resolver.openFileDescriptor(uri, "wt")?.use { pfd ->
                val out = java.io.FileOutputStream(pfd.fileDescriptor)
                val n = file.inputStream().use { it.copyTo(out) }
                out.flush()
                pfd.fileDescriptor.sync()
                n
            } ?: throw IOException("$DISPLAY_DIR/${file.name} lässt sich nicht öffnen.")
            if (written != file.length()) throw IOException("Kopie unvollständig ($written von ${file.length()} Bytes).")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            // eine halb geschriebene neue Kopie nicht liegen lassen; eine vorhandene bleibt für den nächsten Versuch
            if (existing == null) runCatching { resolver.delete(uri, null, null) }
            throw e
        }
        return "$DISPLAY_DIR/${file.name}"
    }

    /** Eigene Kopie mit diesem Namen, auch eine nach einem Abbruch noch als „pending“ markierte. */
    private fun find(resolver: ContentResolver, name: String): Uri? {
        val args = Bundle().apply {
            putString(
                ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} = ?",
            )
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(RELATIVE_PATH, name))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        resolver.query(COLLECTION, arrayOf(MediaStore.MediaColumns._ID), args, null)?.use { c ->
            if (c.moveToFirst()) return ContentUris.withAppendedId(COLLECTION, c.getLong(0))
        }
        return null
    }

    companion object {
        const val RELATIVE_PATH = "Documents/ErgCockpit/"
        const val DISPLAY_DIR = "Documents/ErgCockpit"

        /** Allgemeiner Typ: Android hängt so keine fremde Endung an den Namen `….fit`. */
        private const val MIME = "application/octet-stream"
        private val COLLECTION: Uri get() = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    }
}
