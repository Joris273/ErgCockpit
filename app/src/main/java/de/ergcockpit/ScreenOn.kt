package de.ergcockpit

import de.ergcockpit.core.workout.PlayerStatus

/** So lange bleibt das Display bei geladenem, aber nicht laufendem Workout (bereit oder pausiert) an. */
internal const val IDLE_SCREEN_ON_MS = 20 * 60_000L

/**
 * Wie lange die App das Display anlässt (Befund N4): während der Fahrt immer, mit geladenem Workout vor dem Start
 * oder in einer Pause höchstens [IDLE_SCREEN_ON_MS], danach gilt die Bildschirmsperre des Geräts; ohne Workout nicht.
 *
 * @return 0 = nicht anlassen, [Long.MAX_VALUE] = ohne Zeitgrenze
 */
internal fun screenOnMs(workoutLoaded: Boolean, status: PlayerStatus): Long = when {
    !workoutLoaded -> 0L
    status == PlayerStatus.RUNNING -> Long.MAX_VALUE
    else -> IDLE_SCREEN_ON_MS
}
