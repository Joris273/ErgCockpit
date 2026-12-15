package de.ergcockpit.drive

import de.ergcockpit.dyn.Dyn
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.mockwebserver.MockWebServer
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
import java.util.concurrent.TimeUnit

class DriveSyncTest {
    private lateinit var server: MockWebServer
    private lateinit var store: InMemoryDriveStore
    private val sleeps = mutableListOf<Long>()
    private val fixedNow = 1_000_000L
    private val executor: ExecutorService = Executors.newCachedThreadPool()

    private val folderMime = "application/vnd.google-apps.folder"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = InMemoryDriveStore(DriveToken("tok-ACCESS", "rt-REFRESH", fixedNow + 3_600_000))
    }

    @After
    fun tearDown() {
        executor.shutdownNow()
        server.shutdown()
    }

    private fun sync(s: InMemoryDriveStore = store): DriveSync = DriveSync(
        s, TEST_CLIENT, endpointsFor(server), testHttp(),
        now = { fixedNow },
        sleep = { ms -> sleeps.add(ms) },
    )

    private fun filesJson(vararg ids: String): String =
        "{\"files\":[" + ids.joinToString(",") { "{\"id\":\"$it\"}" } + "]}"

    // --- Verbindungsstatus und Zugangsdaten ---

    @Test
    fun notConnectedWithoutTokenMakesNoRequest() {
        store.token = null
        val result = sync().syncFiles(listOf(DriveFile("a.md", "x")), folderId = "F1")
        assertTrue(result.errors.single().contains("nicht verbunden"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun beginAuthWithoutClientFails() {
        val s = DriveSync(store, null, endpointsFor(server), testHttp(), now = { fixedNow }, sleep = { })
        try {
            s.beginAuth()
            fail("Erwartet: keine Zugangsdaten")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("keine Google-Zugangsdaten"))
        }
    }

    @Test
    fun disconnectClearsTokenAndStatus() {
        val s = sync()
        assertTrue(s.isConnected())
        s.disconnect()
        assertNull(store.token)
        assertFalse(s.isConnected())
    }

    @Test
    fun escapeQueryValueMatchesPythonVersion() {
        assertEquals("Jan\\'s Ordner", escapeQueryValue("Jan's Ordner"))
        assertEquals("Pfad\\\\mit\\\\Backslash", escapeQueryValue("Pfad\\mit\\Backslash"))
    }

    // --- Ordnerprüfung und Schutz vor einem zweiten Ordner ---

    @Test
    fun inspectFolderByNameListsFilesAndCreatesNothing() {
        server.enqueue(reply(200, """{"files":[{"id":"F1","name":"NotebookLM_Intervals","createdTime":"2026-09-01T08:00:00Z"},{"id":"F2"}]}"""))
        server.enqueue(reply(200, """{"files":[{"name":"gemini_quick_export.md","modifiedTime":"2026-12-14T19:00:00Z","size":"4500"}]}"""))
        val check = sync().inspectFolder()
        assertTrue(check.found)
        assertEquals("F1", check.folderId)
        assertEquals(2, check.sameNameCount)
        assertEquals(RemoteFile("gemini_quick_export.md", "2026-12-14T19:00:00Z", 4500), check.files.single())
        server.next()
        val listing = server.next()
        assertEquals("'F1' in parents and trashed = false", listing.requestUrl!!.queryParameter("q"))
        assertEquals(2, server.requestCount)
        assertTrue("nichts gemerkt", store.ids.isEmpty())
    }

    @Test
    fun inspectFolderReportsMissingFolderWithoutCreating() {
        server.enqueue(reply(200, """{"files":[]}"""))
        val check = sync().inspectFolder("Anderer Ordner")
        assertFalse(check.found)
        assertEquals("Anderer Ordner", check.name)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun inspectFolderByIdTreatsInvisibleFolderAsMissing() {
        server.enqueue(reply(404, """{"error":{"code":404}}"""))
        val check = sync().inspectFolder(folderId = "FREMD")
        assertFalse(check.found)
        assertEquals("/drive/v3/files/FREMD", server.next().requestUrl!!.encodedPath)
    }

    @Test
    fun syncWithoutCreatePermissionNeverPostsAFolder() {
        server.enqueue(reply(200, """{"files":[]}"""))
        val result = sync().syncFiles(listOf(DriveFile("a.md", "x")), allowCreate = false)
        assertTrue(result.errors.single().contains("nicht gefunden"))
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.next().method)
    }

    // --- Authorization-Header, Refresh, 401, Wiederholungen ---

    @Test
    fun validTokenIsSentAsBearer() {
        server.enqueue(reply(200, filesJson("F1")))
        assertEquals("F1", sync().getOrCreateFolder())
        val req = server.next()
        assertEquals("GET", req.method)
        assertEquals("Bearer tok-ACCESS", req.getHeader("Authorization"))
        assertEquals("/drive/v3/files", req.requestUrl!!.encodedPath)
        assertEquals(
            "name = 'NotebookLM_Intervals' and mimeType = '$folderMime' and trashed = false",
            req.requestUrl!!.queryParameter("q"),
        )
    }

    @Test
    fun expiredTokenIsRefreshedBeforeTheCall() {
        store.token = DriveToken("alt", "rt-REFRESH", fixedNow - 1)
        server.enqueue(reply(200, """{"access_token":"neu","expires_in":3600}"""))
        server.enqueue(reply(200, filesJson("F1")))
        sync().getOrCreateFolder()

        val token = server.next()
        assertEquals("/token", token.path)
        val form = formOf(token.body.readUtf8())
        assertEquals("refresh_token", form.queryParameter("grant_type"))
        assertEquals("rt-REFRESH", form.queryParameter("refresh_token"))
        assertEquals(TEST_CLIENT.clientId, form.queryParameter("client_id"))
        assertEquals(TEST_CLIENT.clientSecret, form.queryParameter("client_secret"))
        assertEquals("Bearer neu", server.next().getHeader("Authorization"))

        assertEquals("neu", store.token!!.accessToken)
        assertEquals(fixedNow + 3_600_000, store.token!!.expiryTimeMs)
        assertEquals("rt-REFRESH", store.token!!.refreshToken)
    }

    @Test
    fun unauthorizedOnceRefreshesAndRetriesTheCall() {
        server.enqueue(reply(401, """{"error":"invalid_credentials"}"""))
        server.enqueue(reply(200, """{"access_token":"neu","expires_in":3600}"""))
        server.enqueue(reply(200, filesJson("F1")))
        assertEquals("F1", sync().getOrCreateFolder())
        assertEquals("Bearer tok-ACCESS", server.next().getHeader("Authorization"))
        assertEquals("/token", server.next().path)
        assertEquals("Bearer neu", server.next().getHeader("Authorization"))
        assertEquals(3, server.requestCount)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun rejectedRefreshMarksLoginExpiredAndStopsCalls() {
        store.token = DriveToken("alt", "rt-REFRESH", fixedNow - 1)
        server.enqueue(reply(400, """{"error":"invalid_grant","error_description":"Token has been expired"}"""))
        val s = sync()
        try {
            s.getOrCreateFolder()
            fail("Erwartet: Anmeldung abgelaufen")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("neu verbinden"))
        }
        assertFalse(s.isConnected())
        assertTrue(s.isLoginExpired())
        assertEquals(1, server.requestCount)

        try {
            s.getOrCreateFolder()
            fail("Erwartet: weiterhin abgelaufen")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("neu verbinden"))
        }
        assertEquals(1, server.requestCount)
    }

    @Test
    fun serverErrorIsRetriedWithBackoff() {
        server.enqueue(reply(503))
        server.enqueue(reply(200, filesJson("F1")))
        assertEquals("F1", sync().getOrCreateFolder())
        assertEquals(listOf(2_000L), sleeps)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun rateLimitGivesUpAfterThreeAttempts() {
        repeat(3) { server.enqueue(reply(429, """{"error":"rateLimitExceeded"}""")) }
        try {
            sync().getOrCreateFolder()
            fail("Erwartet: Fehler")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("Drive-Ordnersuche fehlgeschlagen"))
            assertTrue(e.message!!.contains("nichts neu angelegt"))
        }
        assertEquals(3, server.requestCount)
        assertEquals(listOf(2_000L, 4_000L), sleeps)
    }

    // --- Ordner ---

    @Test
    fun folderIsResolvedOnlyOnceForSeveralFiles() {
        server.enqueue(reply(200, filesJson("F1")))
        for (id in listOf("A", "B", "C")) {
            server.enqueue(reply(200, """{"files":[]}"""))
            server.enqueue(reply(200, """{"id":"$id"}"""))
        }
        val files = listOf(
            DriveFile("a.md", "# A"),
            DriveFile("b.md", "# B"),
            DriveFile("c.json", "{}", "application/json"),
        )
        val result = sync().syncFiles(files)
        assertEquals(listOf("a.md", "b.md", "c.json"), result.uploaded)
        assertTrue(result.errors.isEmpty())

        val requests = (1..7).map { server.next() }
        val folderSearches = requests.count {
            it.method == "GET" && it.requestUrl!!.queryParameter("q")!!.contains(folderMime)
        }
        assertEquals(1, folderSearches)
        val uploads = requests.filter { it.method == "POST" && it.requestUrl!!.encodedPath == "/upload/drive/v3/files" }
        assertEquals(3, uploads.size)
        assertTrue(uploads.all { it.getHeader("Content-Type")!!.startsWith("multipart/related; boundary=") })
    }

    @Test
    fun rememberedFolderIdIsVerifiedNotSearched() {
        store.ids = mapOf("folder:NotebookLM_Intervals" to "F9")
        server.enqueue(reply(200, """{"id":"F9","trashed":false,"mimeType":"$folderMime"}"""))
        assertEquals("F9", sync().getOrCreateFolder())
        assertEquals("/drive/v3/files/F9", server.next().requestUrl!!.encodedPath)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun trashedRememberedFolderFallsBackToSearch() {
        store.ids = mapOf("folder:NotebookLM_Intervals" to "F9")
        server.enqueue(reply(200, """{"id":"F9","trashed":true,"mimeType":"$folderMime"}"""))
        server.enqueue(reply(200, filesJson("F2")))
        assertEquals("F2", sync().getOrCreateFolder())
        assertEquals("F2", store.ids["folder:NotebookLM_Intervals"])
    }

    @Test
    fun folderSearchFailureCreatesNothing() {
        repeat(3) { server.enqueue(reply(500, """{"error":"backend"}""")) }
        try {
            sync().getOrCreateFolder()
            fail("Erwartet: Fehler")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("nichts neu angelegt"))
        }
        val requests = (1..3).map { server.next() }
        assertTrue(requests.all { it.method == "GET" })
    }

    @Test
    fun folderIsCreatedWhenSearchIsEmpty() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"NEWF"}"""))
        assertEquals("NEWF", sync().getOrCreateFolder())
        server.next()
        val post = server.next()
        assertEquals("POST", post.method)
        assertEquals("application/json; charset=UTF-8", post.getHeader("Content-Type"))
        val body = Dyn.obj(Dyn.parse(post.body.readUtf8()))!!
        assertEquals("NotebookLM_Intervals", body["name"])
        assertEquals(folderMime, body["mimeType"])
        assertEquals("NEWF", store.ids["folder:NotebookLM_Intervals"])
    }

    @Test
    fun apostropheInFolderNameIsEscapedInQuery() {
        server.enqueue(reply(200, filesJson("F1")))
        sync().getOrCreateFolder("Jan's Ordner")
        val q = server.next().requestUrl!!.queryParameter("q")
        assertEquals("name = 'Jan\\'s Ordner' and mimeType = '$folderMime' and trashed = false", q)
    }

    // --- Dateien ---

    @Test
    fun knownFileIdIsPatchedInPlace() {
        store.ids = mapOf("F1/a.md" to "FILE1")
        server.enqueue(reply(200, """{"id":"FILE1","trashed":false,"webViewLink":"https://drive.example.test/f"}"""))
        val info = sync().uploadOrUpdateFile(DriveFile("a.md", "Inhalt ä"), folderId = "F1")
        assertEquals("FILE1", info.id)
        assertEquals("https://drive.example.test/f", info.webViewLink)

        val req = server.next()
        assertEquals("PATCH", req.method)
        assertEquals("/upload/drive/v3/files/FILE1", req.requestUrl!!.encodedPath)
        assertEquals("media", req.requestUrl!!.queryParameter("uploadType"))
        assertTrue(req.getHeader("Content-Type")!!.startsWith("text/markdown"))
        assertEquals("Inhalt ä", req.body.readUtf8())
        assertEquals("Bearer tok-ACCESS", req.getHeader("Authorization"))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun trashedKnownFileFallsBackToOldestMatch() {
        store.ids = mapOf("F1/a.md" to "ALT")
        server.enqueue(reply(200, """{"id":"ALT","trashed":true}"""))
        server.enqueue(reply(200, filesJson("OK1", "OK2")))
        server.enqueue(reply(200, """{"id":"OK1","trashed":false}"""))
        val logs = mutableListOf<String>()
        sync().uploadOrUpdateFile(DriveFile("a.md", "x"), folderId = "F1", log = { logs.add(it) })
        assertEquals("OK1", store.ids["F1/a.md"])
        assertTrue(logs.any { it.contains("2×") })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun goneKnownFileIsCreatedAgainWithNewId() {
        store.ids = mapOf("F1/a.md" to "OLD")
        server.enqueue(reply(404, """{"error":"notFound"}"""))
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"NEW1"}"""))
        val info = sync().uploadOrUpdateFile(DriveFile("a.md", "x"), folderId = "F1")
        assertEquals("NEW1", info.id)
        assertEquals("NEW1", store.ids["F1/a.md"])
        assertEquals("PATCH", server.next().method)
        assertEquals("GET", server.next().method)
        assertEquals("POST", server.next().method)
    }

    @Test
    fun searchFailureCreatesNoDuplicate() {
        server.enqueue(reply(403, """{"error":"rateLimit"}"""))
        try {
            sync().uploadOrUpdateFile(DriveFile("a.md", "x"), folderId = "F1")
            fail("Erwartet: Fehler")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("keine zweite Datei"))
        }
        assertEquals(1, server.requestCount)
        assertEquals("GET", server.next().method)
    }

    @Test
    fun multipartUploadHasDocumentedStructure() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"NEW"}"""))
        val content = "# Titel\nText"
        sync().uploadOrUpdateFile(DriveFile("bericht.md", content), folderId = "F1")

        server.next()
        val req = server.next()
        assertEquals("POST", req.method)
        assertEquals("/upload/drive/v3/files", req.requestUrl!!.encodedPath)
        assertEquals("multipart", req.requestUrl!!.queryParameter("uploadType"))
        val contentType = req.getHeader("Content-Type")!!
        assertTrue(contentType.startsWith("multipart/related;"))
        val boundary = contentType.substringAfter("boundary=")

        val body = req.body.readUtf8()
        assertTrue(body.startsWith("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n"))
        assertTrue(body.endsWith("\r\n--$boundary\r\nContent-Type: text/markdown\r\n\r\n$content\r\n--$boundary--\r\n"))
        val metaStart = body.indexOf("\r\n\r\n") + 4
        val metaEnd = body.indexOf("\r\n--$boundary\r\n")
        val meta = Dyn.obj(Dyn.parse(body.substring(metaStart, metaEnd)))!!
        assertEquals("bericht.md", meta["name"])
        assertEquals(listOf("F1"), meta["parents"])
    }

    @Test
    fun specialCharactersAreEscapedInSearchAndRoundTripInMetadata() {
        val name = "It's Ü \\ x.md"
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"X"}"""))
        sync().uploadOrUpdateFile(DriveFile(name, "x"), folderId = "F1")

        val search = server.next()
        assertEquals("name = 'It\\'s Ü \\\\ x.md' and 'F1' in parents and trashed = false", search.requestUrl!!.queryParameter("q"))

        val body = server.next().body.readUtf8()
        val metaStart = body.indexOf("\r\n\r\n") + 4
        val metaEnd = body.indexOf("\r\n--", metaStart)
        val meta = Dyn.obj(Dyn.parse(body.substring(metaStart, metaEnd)))!!
        assertEquals(name, meta["name"])
    }

    // --- Sync-Lauf ---

    @Test
    fun partialFailureDoesNotStopTheRun() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"A","webViewLink":"https://x"}"""))
        server.enqueue(reply(400, """{"error":"badRequest"}"""))
        val result = sync().syncFiles(listOf(DriveFile("a.md", "x"), DriveFile("b.md", "y")), folderId = "F1")
        assertEquals(listOf("a.md"), result.uploaded)
        assertEquals("https://x", result.outcomes[0].link)
        assertEquals(1, result.errors.size)
        assertTrue(result.errors[0].startsWith("b.md: "))
        assertTrue(result.errors[0].contains("keine zweite Datei"))
    }

    @Test
    fun folderFailureMarksAllFilesAsErrors() {
        repeat(3) { server.enqueue(reply(500)) }
        val result = sync().syncFiles(listOf(DriveFile("a.md", "x"), DriveFile("b.md", "y")))
        assertEquals(2, result.errors.size)
        assertTrue(result.errors.all { it.contains("Drive-Ordnersuche fehlgeschlagen") })
        assertEquals(3, server.requestCount)
    }

    @Test
    fun logsAndErrorsNeverContainSecrets() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"A"}"""))
        val logs = mutableListOf<String>()
        val result = sync().syncFiles(listOf(DriveFile("a.md", "x")), folderId = "F1", log = { logs.add(it) })
        assertTrue(result.errors.isEmpty())
        assertTrue(logs.isNotEmpty())
        val all = (logs + result.errors).joinToString("\n")
        assertFalse(all.contains("tok-ACCESS"))
        assertFalse(all.contains("rt-REFRESH"))
        assertFalse(all.contains(TEST_CLIENT.clientSecret))
    }

    @Test
    fun syncStopsBeforeNextFileWhenCancelled() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"A"}"""))
        var calls = 0
        val result = sync().syncFiles(
            listOf(DriveFile("a.md", "x"), DriveFile("b.md", "y")),
            folderId = "F1",
            shouldCancel = { ++calls > 1 },
        )
        assertEquals(listOf("a.md"), result.uploaded)
        assertEquals("Abgebrochen.", result.outcomes[1].error)
        assertEquals(2, server.requestCount)
    }

    // --- Anmeldung end-to-end ---

    @Test
    fun completeAuthStoresTokenAndConnects() {
        store.token = null
        val s = sync()
        val pending = s.beginAuth()
        val state = pending.authUrl.toHttpUrl().queryParameter("state")!!
        server.enqueue(reply(200, """{"access_token":"at-new","refresh_token":"rt-new","expires_in":3600}"""))
        val browser = executor.submit(Callable { browserGet("${pending.redirectUri}/?code=c1&state=$state") })

        s.completeAuth(pending, timeoutMs = 5_000)

        assertEquals(200, browser.get(5, TimeUnit.SECONDS).first)
        assertEquals("at-new", store.token!!.accessToken)
        assertEquals("rt-new", store.token!!.refreshToken)
        assertEquals(fixedNow + 3_600_000, store.token!!.expiryTimeMs)
        assertFalse(store.token!!.refreshRejected)
        assertTrue(s.isConnected())
        assertTrue(isPortClosed(pending.redirectUri))
    }
}
