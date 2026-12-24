package de.ergcockpit.data

import de.ergcockpit.core.ftptest.RampConfig
import de.ergcockpit.core.ftptest.RpoConfig
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Übernahme der FTP aus einem Test und ihr Verhältnis zum Profil bei Intervals.icu. */
class FtpSettingsTest {

    private val synced = AppSettings().withProfileFtp(250)

    @Test
    fun `Test-FTP uebersteht den Abgleich mit dem alten Profilwert`() {
        val tested = synced.withTestFtp(278)
        assertEquals(278, tested.ftpW)
        assertEquals(278, tested.athlete().ftpW)
        val again = tested.withProfileFtp(250).withProfileFtp(250)
        assertEquals(278, again.ftpW)
        assertTrue(again.ftpFromTest)
    }

    @Test
    fun `ein neuer Profilwert gewinnt, auch wenn er kleiner ist`() {
        val updated = synced.withTestFtp(278).withProfileFtp(270)
        assertEquals(270, updated.ftpW)
        assertFalse(updated.ftpFromTest)
        assertEquals("danach gilt wieder nur das Profil", 265, updated.withProfileFtp(265).ftpW)
    }

    @Test
    fun `steht die Test-FTP auch im Profil, gilt sie wieder als Profilwert`() {
        for (before in listOf(synced, AppSettings())) {
            val updated = before.withTestFtp(278).withProfileFtp(278)
            assertEquals(278, updated.ftpW)
            assertFalse(updated.ftpFromTest)
        }
    }

    @Test
    fun `nach dem Update ist der letzte Profilwert noch unbekannt, der erste Abgleich merkt ihn sich nur`() {
        val tested = AppSettings(ftpW = 260).withTestFtp(278)
        val first = tested.withProfileFtp(250)
        assertEquals(278, first.ftpW)
        assertEquals(250, first.profileFtpW)
        assertEquals(278, first.withProfileFtp(250).ftpW)
        assertEquals(255, first.withProfileFtp(255).ftpW)
    }

    @Test
    fun `eine von Hand eingetragene FTP folgt weiter dem Profil`() {
        val manual = synced.withTestFtp(278).withManualFtp(290)
        assertEquals(290, manual.ftpW)
        assertEquals(250, manual.withProfileFtp(250).ftpW)
    }

    @Test
    fun `Voreinstellungen der Tests, Einstellungen aelterer Versionen bleiben lesbar`() {
        val old = """{"ftpW":245,"rampStepMinutes":5,"rampStepWatts":20,"weightKg":71.5}"""
        val settings = Json { ignoreUnknownKeys = true }.decodeFromString(AppSettings.serializer(), old)
        assertEquals(245, settings.ftpW)
        assertEquals(71.5, settings.weightKg, 0.0)
        assertFalse(settings.ftpFromTest)
        assertEquals(RpoConfig(), settings.rpoConfig())
        assertEquals(RampConfig(startW = 100, stepW = 20, stepSeconds = 60), settings.rampConfig())
    }
}
