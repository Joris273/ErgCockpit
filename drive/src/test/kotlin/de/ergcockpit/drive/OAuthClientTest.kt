package de.ergcockpit.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Eingabe der Zugangsdaten, entspricht save_credentials der Vorlage. */
class OAuthClientTest {
    private val validId = "123456789012-abc.apps.googleusercontent.com"

    @Test
    fun twoFieldsAreAccepted() {
        assertEquals(OAuthClient(validId, "GOCSPX-test"), OAuthClient.fromInput(validId, "GOCSPX-test"))
    }

    @Test
    fun clientSecretsJsonInstalledSectionIsAccepted() {
        val json = """{"installed": {"client_id": "$validId", "client_secret": "GOCSPX-test", "project_id": "x"}}"""
        assertEquals(OAuthClient(validId, "GOCSPX-test"), OAuthClient.fromInput(json))
    }

    @Test
    fun webSectionIsUsedWhenInstalledIsMissing() {
        val json = """{"web": {"client_id": "$validId", "client_secret": "GOCSPX-web"}}"""
        assertEquals(OAuthClient(validId, "GOCSPX-web"), OAuthClient.fromInput(json))
    }

    @Test
    fun whitespaceIsTrimmed() {
        assertEquals(OAuthClient(validId, "GOCSPX-test"), OAuthClient.fromInput("  $validId  ", "\n GOCSPX-test\t"))
    }

    @Test
    fun invalidInputsNameTheMissingPart() {
        val cases = listOf(
            Triple("", null, "Client-ID"),
            Triple("irgendwas", "GOCSPX-x", "googleusercontent.com"),
            Triple(validId, "", "Client-Secret"),
            Triple("""{"installed": {}}""", null, "Client-ID"),
            Triple("{kaputt", null, "keines"),
        )
        for ((id, secret, fragment) in cases) {
            try {
                OAuthClient.fromInput(id, secret)
                fail("Erwartet: Fehler für '$id'")
            } catch (e: DriveException) {
                assertTrue("Meldung '${e.message}' enthält '$fragment' nicht", e.message!!.contains(fragment))
            }
        }
    }

    @Test
    fun parserErrorDoesNotEchoTheSecret() {
        val broken = """{"installed": {"client_secret": "GEHEIMWERT-123"""
        try {
            OAuthClient.fromInput(broken)
            fail("Erwartet: Fehler")
        } catch (e: DriveException) {
            assertFalse(e.message!!.contains("GEHEIMWERT"))
        }
    }

    @Test
    fun secretIsRedactedInToString() {
        assertFalse(TEST_CLIENT.toString().contains("test-client-secret"))
        assertFalse(DriveToken("at-GEHEIM", "rt-GEHEIM", 1L).toString().contains("GEHEIM"))
    }
}
