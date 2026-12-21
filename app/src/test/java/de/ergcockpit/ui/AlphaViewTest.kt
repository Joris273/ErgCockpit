package de.ergcockpit.ui

import de.ergcockpit.core.dsp.robust.Alpha1Quality
import de.ergcockpit.core.dsp.robust.QualityReason
import de.ergcockpit.core.engine.RideState
import de.ergcockpit.core.metrics.ThresholdIssue
import de.ergcockpit.core.metrics.ThresholdOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** α1-Kachel: starker Atemrhythmus ist grau und ohne Band, statt eine zu hohe Belastung anzuzeigen. */
class AlphaViewTest {

    private fun view(vararg reasons: QualityReason) = alphaView(
        RideState(alpha1 = 0.56, alpha1Quality = Alpha1Quality.LIMITED, alpha1Reasons = reasons.toList()),
    )

    @Test
    fun `starker Atemrhythmus - Wert grau, kein Band, eigener Chip, Grund bleibt lesbar`() {
        val v = view(QualityReason.RhythmDominates(2.8, unreliable = true))
        assertEquals("0,56", v.value)
        assertEquals(Palette.TextDim, v.valueColor)
        assertNull(v.bar!!.marker)
        assertEquals("ohne Aussage", v.chip!!.text)
        assertEquals(Palette.TextDim, v.chip!!.color)
        assertEquals("Atemrhythmus ~2,8", v.cardLines.first().label)
    }

    @Test
    fun `schwaecherer Atemrhythmus und andere Gruende bleiben eingeschraenkt in Bandfarbe`() {
        for (reason in listOf(QualityReason.RhythmDominates(2.8), QualityReason.NonlinearFit)) {
            val v = view(reason)
            assertEquals("eingeschränkt", v.chip!!.text)
            assertEquals(Palette.dfa(0.56).copy(alpha = 0.72f), v.valueColor)
            assertNotNull(v.bar!!.marker)
        }
    }

    @Test
    fun `Schwellen - der Hinweis nennt Grund und Atemrhythmus`() {
        val text = thresholdIssueText(ThresholdOutcome(null, ThresholdIssue.TOO_FEW_POINTS, 5), 82)
        assertTrue(text, "nur 5 brauchbare" in text && "82 weiteren Abschnitten" in text)
        assertTrue("keine brauchbaren" in thresholdIssueText(ThresholdOutcome(null, ThresholdIssue.TOO_FEW_POINTS, 0), 3))
        val unclear = thresholdIssueText(ThresholdOutcome(null, ThresholdIssue.NO_CLEAR_RELATION, 40), 0)
        assertTrue(unclear, "R² unter 0,5" in unclear && "Atemrhythmus" !in unclear)
    }
}
