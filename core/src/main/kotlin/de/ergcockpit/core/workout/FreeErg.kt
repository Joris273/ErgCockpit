package de.ergcockpit.core.workout

import de.ergcockpit.core.domain.PowerSpec
import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.domain.Workout
import de.ergcockpit.core.domain.WorkoutSource
import de.ergcockpit.core.domain.WorkoutStep

/** Freier ERG-Modus: ein offener Schritt mit von Hand gesetzter Leistung. */
object FreeErg {

    fun workout(startWatts: Int): Workout = Workout(
        id = "free-erg",
        name = "Freies ERG",
        steps = listOf(
            WorkoutStep(
                name = "Freies ERG",
                durationS = 0,
                start = PowerSpec.Watts(startWatts.toDouble()),
                kind = StepKind.FREE,
                openEnded = true,
            ),
        ),
        source = WorkoutSource.FREE_ERG,
    )
}
