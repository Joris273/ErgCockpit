package de.ergcockpit.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Gibt die Geräte frei, wenn die App länger als [afterMs] nicht zu sehen ist und keine Aufzeichnung läuft.
 *
 * Ohne das hält die App den Trainer besetzt und sucht den Pulsgurt weiter, bis Android sie irgendwann beendet – der
 * Trainer ist dann für andere Geräte (z. B. einen Radcomputer) nicht frei, und die Suche kostet Akku. Während einer
 * Fahrt bleibt alles verbunden, egal wie lange eine andere App vorn ist.
 */
internal class IdleRelease(private val scope: CoroutineScope, private val afterMs: Long, private val release: () -> Unit) {

    private var job: Job? = null

    /** Die App ist nicht mehr zu sehen. @param recording ob gerade aufgezeichnet wird; wird erst nach Ablauf gefragt */
    @Synchronized
    fun hidden(recording: () -> Boolean) {
        job?.cancel()
        job = scope.launch {
            do delay(afterMs) while (recording())
            // Unter derselben Sperre wie visible(): Kommt die App genau jetzt zurück, wird nicht hinterher noch getrennt
            synchronized(this@IdleRelease) { if (isActive) release() }
        }
    }

    /** Die App ist wieder zu sehen. */
    @Synchronized
    fun visible() {
        job?.cancel()
        job = null
    }
}
