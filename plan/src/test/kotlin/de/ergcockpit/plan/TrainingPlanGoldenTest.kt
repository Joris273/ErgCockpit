package de.ergcockpit.plan

import de.ergcockpit.dyn.Dyn
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDateTime

/** Gleichheit des Trainingsplans mit der Python-Fassung (`training_plan.py`). */
class TrainingPlanGoldenTest {

    private fun list(v: Any?): List<Any?> = v as? List<Any?> ?: emptyList()

    @Test
    fun `Auswahl, Ablauf und Markdown sind gleich zur Python-Fassung`() {
        val cases = list(Golden.load("plan_cases.json"))
        assertEquals(10, cases.size)
        for (raw in cases) {
            val case = Dyn.obj(raw)!!
            val name = case["name"] as String
            val input = Dyn.obj(Golden.revive(case["input"]))!!
            when (case["type"]) {
                "select" -> {
                    val actual = TrainingPlan.selectPlannedWorkouts(
                        list(input["events"]), input["oldest"] as String, input["newest"] as String,
                    )
                    Golden.assertSameValue(name, case["expected"], actual)
                }
                "extract" -> {
                    val actual = TrainingPlan.extractPlannedWorkout(
                        Dyn.obj(input["event"])!!, Dyn.obj(input["profile"]),
                    )
                    Golden.assertSameValue(name, case["expected"], actual)
                }
                "markdown" -> {
                    val profile = Dyn.obj(input["profile"])
                    val oldest = input["oldest"] as String
                    val newest = input["newest"] as String
                    val workouts = TrainingPlan.selectPlannedWorkouts(list(input["events"]), oldest, newest)
                        .map { TrainingPlan.extractPlannedWorkout(it, profile) }
                    val md = TrainingPlan.buildPlanMarkdown(
                        workouts, profile, oldest, newest, LocalDateTime.parse(case["generated_at"] as String),
                    )
                    Golden.assertSameText(name, Golden.text(case["expected_md"] as String), md)
                }
                else -> throw AssertionError("Unbekannter Fall-Typ bei $name")
            }
        }
    }
}
