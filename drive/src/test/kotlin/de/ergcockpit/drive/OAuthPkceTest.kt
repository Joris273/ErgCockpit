package de.ergcockpit.drive

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

class OAuthPkceTest {
    private lateinit var server: MockWebServer
    private lateinit var pkce: OAuthPkce
    private val sleeps = mutableListOf<Long>()
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        pkce = OAuthPkce(endpointsFor(server), testHttp(), now = { 1_000_000L }, sleep = { ms -> sleeps.add(ms) })
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
        server.shutdown()
    }

    /** Browser-Rückleitung in einem eigenen Thread; der Server nimmt sie in awaitToken an. */
    private fun browserAsync(url: String): Future<Pair<Int, String>> = executor.submit(Callable { browserGet(url) })

    @Test
    fun authUrlCarriesPkceAndLoopbackParameters() {
        val pending = pkce.begin(TEST_CLIENT)
        pending.close()
        val url = pending.authUrl.toHttpUrl()
        assertEquals("accounts.example.test", url.host)
        assertEquals(TEST_CLIENT.clientId, url.queryParameter("client_id"))
        assertEquals("code", url.queryParameter("response_type"))
        assertEquals(DRIVE_SCOPE, url.queryParameter("scope"))
        assertEquals("offline", url.queryParameter("access_type"))
        assertEquals("consent", url.queryParameter("prompt"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertTrue(pending.redirectUri.matches(Regex("""http://127\.0\.0\.1:\d+""")))
        assertEquals(pending.redirectUri, url.queryParameter("redirect_uri"))
        assertEquals(32, url.queryParameter("state")!!.length)
        assertEquals(43, url.queryParameter("code_challenge")!!.length)
    }

    @Test
    fun fullFlowExchangesCodeWithVerifierMatchingChallenge() {
        server.enqueue(reply(200, """{"access_token":"at-1","refresh_token":"rt-1","expires_in":3599}"""))
        val pending = pkce.begin(TEST_CLIENT)
        val url = pending.authUrl.toHttpUrl()
        val state = url.queryParameter("state")!!
        val challenge = url.queryParameter("code_challenge")!!

        val browser = browserAsync("${pending.redirectUri}/?code=abc123&state=$state")
        val token = pending.awaitToken(timeoutMs = 5_000)

        val (status, page) = browser.get(5, TimeUnit.SECONDS)
        assertEquals(200, status)
        assertTrue(page.contains("Anmeldung abgeschlossen"))
        assertEquals("at-1", token.accessToken)
        assertEquals("rt-1", token.refreshToken)
        assertEquals(3599L, token.expiresInSeconds)

        val request = server.next()
        assertEquals("POST", request.method)
        assertEquals("/token", request.path)
        val form = formOf(request.body.readUtf8())
        assertEquals("authorization_code", form.queryParameter("grant_type"))
        assertEquals("abc123", form.queryParameter("code"))
        assertEquals(pending.redirectUri, form.queryParameter("redirect_uri"))
        assertEquals(TEST_CLIENT.clientId, form.queryParameter("client_id"))
        assertEquals(TEST_CLIENT.clientSecret, form.queryParameter("client_secret"))
        assertEquals(challenge, challengeOf(form.queryParameter("code_verifier")!!))
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun wrongStateIsRejectedWithoutTokenRequest() {
        val pending = pkce.begin(TEST_CLIENT)
        val browser = browserAsync("${pending.redirectUri}/?code=abc123&state=falsch")
        try {
            pending.awaitToken(timeoutMs = 5_000)
            fail("Erwartet: state-Fehler")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("state stimmt nicht überein"))
        }
        browser.get(5, TimeUnit.SECONDS)
        assertEquals(0, server.requestCount)
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun accessDeniedIsReported() {
        val pending = pkce.begin(TEST_CLIENT)
        val state = pending.authUrl.toHttpUrl().queryParameter("state")
        val browser = browserAsync("${pending.redirectUri}/?error=access_denied&state=$state")
        try {
            pending.awaitToken(timeoutMs = 5_000)
            fail("Erwartet: Abbruch durch Nutzer")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("access_denied"))
        }
        browser.get(5, TimeUnit.SECONDS)
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun timeoutFailsAndClosesPort() {
        val realClock = OAuthPkce(endpointsFor(server), testHttp())
        val pending = realClock.begin(TEST_CLIENT)
        try {
            pending.awaitToken(timeoutMs = 300)
            fail("Erwartet: Zeitüberschreitung")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("Zeitüberschreitung"))
        }
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun cancelByCallerStopsWaitingAndClosesPort() {
        val pending = pkce.begin(TEST_CLIENT)
        try {
            pending.awaitToken(timeoutMs = 5_000, shouldCancel = { true })
            fail("Erwartet: Abbruch")
        } catch (e: AuthCancelledException) {
            assertTrue(e.message!!.contains("abgebrochen"))
        }
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun closeFromOutsideStopsWaiting() {
        val realClock = OAuthPkce(endpointsFor(server), testHttp())
        val pending = realClock.begin(TEST_CLIENT)
        val closer = executor.submit(Runnable { Thread.sleep(300); pending.close() })
        try {
            pending.awaitToken(timeoutMs = 10_000)
            fail("Erwartet: Abbruch")
        } catch (e: AuthCancelledException) {
            // erwartet
        }
        closer.get(5, TimeUnit.SECONDS)
        assertTrue(isPortClosed(pending.redirectUri))
    }

    @Test
    fun networkErrorsOnExchangeAreRetried() {
        // Verbindungsabbruch vor der Antwort: der Client bekommt einen IOException.
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(reply(200, """{"access_token":"at-2","expires_in":3600}"""))
        val pending = pkce.begin(TEST_CLIENT)
        val state = pending.authUrl.toHttpUrl().queryParameter("state")
        val browser = browserAsync("${pending.redirectUri}/?code=c&state=$state")
        val logs = mutableListOf<String>()
        val token = pending.awaitToken(timeoutMs = 5_000, log = { logs.add(it) })
        browser.get(5, TimeUnit.SECONDS)
        assertEquals("at-2", token.accessToken)
        assertEquals(2, sleeps.size)
        assertEquals(2, logs.count { it.startsWith("Netzwerk noch nicht bereit") })
    }

    @Test
    fun exhaustedNetworkRetriesGiveHelpfulMessage() {
        repeat(DriveTuning.TOKEN_RETRY_ATTEMPTS) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        }
        val pending = pkce.begin(TEST_CLIENT)
        val state = pending.authUrl.toHttpUrl().queryParameter("state")
        val browser = browserAsync("${pending.redirectUri}/?code=c&state=$state")
        try {
            pending.awaitToken(timeoutMs = 5_000)
            fail("Erwartet: Netzfehler")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("im Vordergrund"))
        }
        browser.get(5, TimeUnit.SECONDS)
        assertEquals(DriveTuning.TOKEN_RETRY_ATTEMPTS, sleeps.size)
    }

    @Test
    fun invalidGrantOnExchangeIsNotRetried() {
        server.enqueue(reply(400, """{"error":"invalid_grant","error_description":"Code was already redeemed"}"""))
        val pending = pkce.begin(TEST_CLIENT)
        val state = pending.authUrl.toHttpUrl().queryParameter("state")
        val browser = browserAsync("${pending.redirectUri}/?code=c&state=$state")
        try {
            pending.awaitToken(timeoutMs = 5_000)
            fail("Erwartet: Ablehnung")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("abgelaufen"))
            assertFalse(e is RefreshRejectedException)
        }
        browser.get(5, TimeUnit.SECONDS)
        assertEquals(1, server.requestCount)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun awaitTokenCannotBeUsedTwice() {
        server.enqueue(reply(200, """{"access_token":"at","expires_in":60}"""))
        val pending = pkce.begin(TEST_CLIENT)
        val state = pending.authUrl.toHttpUrl().queryParameter("state")
        val browser = browserAsync("${pending.redirectUri}/?code=c&state=$state")
        pending.awaitToken(timeoutMs = 5_000)
        browser.get(5, TimeUnit.SECONDS)
        try {
            pending.awaitToken(timeoutMs = 5_000)
            fail("Erwartet: bereits beendet")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("bereits beendet"))
        }
    }

    @Test
    fun refreshSendsRefreshGrantAndReturnsToken() {
        server.enqueue(reply(200, """{"access_token":"neu","expires_in":3600}"""))
        val token = pkce.refresh(TEST_CLIENT, "rt-alt")
        assertEquals("neu", token.accessToken)
        assertNull(token.refreshToken)
        val form = formOf(server.next().body.readUtf8())
        assertEquals("refresh_token", form.queryParameter("grant_type"))
        assertEquals("rt-alt", form.queryParameter("refresh_token"))
        assertEquals(TEST_CLIENT.clientSecret, form.queryParameter("client_secret"))
    }

    @Test
    fun rejectedRefreshTokenThrowsRefreshRejected() {
        server.enqueue(reply(400, """{"error":"invalid_grant","error_description":"Token has been expired"}"""))
        try {
            pkce.refresh(TEST_CLIENT, "rt-alt")
            fail("Erwartet: Refresh abgelehnt")
        } catch (e: RefreshRejectedException) {
            assertTrue(e.message!!.contains("neu verbinden"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun tokenErrorHintsAreActionable() {
        server.enqueue(reply(400, """{"error":"invalid_client","error_description":"..."}"""))
        try {
            pkce.refresh(TEST_CLIENT, "rt")
            fail()
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("Client-ID oder Client-Secret"))
        }
        server.enqueue(reply(400, """{"error":"irgendwas_neues","error_description":"Detail"}"""))
        try {
            pkce.refresh(TEST_CLIENT, "rt")
            fail()
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("irgendwas_neues"))
            assertFalse(e is RefreshRejectedException)
        }
    }

    @Test
    fun queryParserDecodesAndDropsEmptyValues() {
        val parsed = parseQuery("code=a%2Fb&state=x+y&error=&flag")
        assertEquals("a/b", parsed["code"])
        assertEquals("x y", parsed["state"])
        assertFalse(parsed.containsKey("error"))
        assertFalse(parsed.containsKey("flag"))
    }
}
