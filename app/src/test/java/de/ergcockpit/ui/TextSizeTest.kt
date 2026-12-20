package de.ergcockpit.ui

import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Befund H1: In sehr schmalen Fenstern wurde die berechnete Schriftgröße negativ, Compose warf
 * „lineHeight can't be negative“ und die App stürzte ab. Größen werden jetzt nach unten begrenzt.
 */
class TextSizeTest {

    @Test
    fun `negative, null und NaN werden zur Mindestgroesse`() {
        for (size in listOf((-12).sp, 0.sp, Float.NaN.sp, 0.4.sp)) {
            assertEquals("$size", MIN_TEXT_SP.sp, safeTextSize(size))
        }
    }

    @Test
    fun `normale Groessen und unbestimmte bleiben unveraendert`() {
        assertEquals(18.sp, safeTextSize(18.sp))
        assertEquals(TextUnit.Unspecified, safeTextSize(TextUnit.Unspecified))
    }

    @Test
    fun `Zahlenstil hat nie eine negative Zeilenhoehe`() {
        for (size in listOf((-40).sp, 0.sp, 1.sp, 64.sp)) {
            val style = numberStyle(size)
            assertTrue("$size", style.lineHeight.value > 0f && style.fontSize.value > 0f)
        }
    }
}
