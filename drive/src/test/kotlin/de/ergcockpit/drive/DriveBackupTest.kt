package de.ergcockpit.drive

import de.ergcockpit.dyn.Dyn
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** Sicherung von FIT-Dateien: Unterordner, Binär-Upload ohne Duplikate, Netzfehler als eigene Ausnahme. */
class DriveBackupTest {
    private lateinit var server: MockWebServer
    private lateinit var store: InMemoryDriveStore
    private val fixedNow = 1_000_000L
    private val folderMime = "application/vnd.google-apps.folder"

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = InMemoryDriveStore(DriveToken("tok-ACCESS", "rt-REFRESH", fixedNow + 3_600_000))
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun sync() = DriveSync(store, TEST_CLIENT, endpointsFor(server), testHttp(), now = { fixedNow }, sleep = { })

    @Test
    fun subfolderIsSearchedAndCreatedInsideTheParent() {
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"SUB"}"""))
        assertEquals("SUB", sync().getOrCreateFolder("ErgCockpit_FIT", parentId = "F1"))

        val search = server.next()
        assertEquals(
            "name = 'ErgCockpit_FIT' and mimeType = '$folderMime' and trashed = false and 'F1' in parents",
            search.requestUrl!!.queryParameter("q"),
        )
        val create = server.next()
        assertEquals("POST", create.method)
        val meta = Dyn.obj(Dyn.parse(create.body.readUtf8()))!!
        assertEquals(listOf("F1"), meta["parents"])
        assertEquals("SUB", store.ids["folder:F1/ErgCockpit_FIT"])
    }

    @Test
    fun rememberedSubfolderIsVerifiedNotSearchedAgain() {
        store.ids = mapOf("folder:F1/ErgCockpit_FIT" to "SUB")
        server.enqueue(reply(200, """{"id":"SUB","trashed":false,"mimeType":"$folderMime"}"""))
        assertEquals("SUB", sync().getOrCreateFolder("ErgCockpit_FIT", allowCreate = true, parentId = "F1"))
        assertEquals(1, server.requestCount)
        assertEquals("/drive/v3/files/SUB", server.next().requestUrl!!.encodedPath)
    }

    @Test
    fun topLevelFolderKeepsItsOldRememberedKey() {
        store.ids = mapOf("folder:NotebookLM_Intervals" to "F1")
        server.enqueue(reply(200, """{"id":"F1","trashed":false,"mimeType":"$folderMime"}"""))
        assertEquals("F1", sync().getOrCreateFolder(allowCreate = false))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun binaryContentArrivesUnchanged() {
        val fit = byteArrayOf(14, 16, 0x52, 0x08, 0, 0, 0, 0, '.'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'T'.code.toByte(), 0xFF.toByte(), 0x80.toByte(), 0x0D, 0x0A, 0)
        server.enqueue(reply(200, """{"files":[]}"""))
        server.enqueue(reply(200, """{"id":"X1","webViewLink":"https://drive.example/X1"}"""))
        val info = sync().uploadOrUpdateBytes("2026-12-16_1800_Test.fit", fit, "application/vnd.ant.fit", "SUB")
        assertEquals("X1", info.id)

        val search = server.next()
        assertTrue(search.requestUrl!!.queryParameter("q")!!.contains("'SUB' in parents"))
        val upload = server.next()
        assertEquals("/upload/drive/v3/files", upload.requestUrl!!.encodedPath)
        val body = upload.body.readByteArray()
        assertTrue("FIT-Bytes unverändert im Upload", indexOf(body, fit) >= 0)
        assertTrue(String(body, Charsets.ISO_8859_1).contains("Content-Type: application/vnd.ant.fit"))
        assertEquals("X1", store.ids["SUB/2026-12-16_1800_Test.fit"])
    }

    @Test
    fun secondBackupOverwritesTheSameFile() {
        store.ids = mapOf("SUB/a.fit" to "X1")
        server.enqueue(reply(200, """{"id":"X1","trashed":false}"""))
        sync().uploadOrUpdateBytes("a.fit", byteArrayOf(1, 2, 3), "application/vnd.ant.fit", "SUB")
        val patch = server.next()
        assertEquals("PATCH", patch.method)
        assertEquals("/upload/drive/v3/files/X1", patch.requestUrl!!.encodedPath)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun unreachableServerRaisesUnreachableException() {
        val endpoints = endpointsFor(server)
        server.shutdown()
        val s = DriveSync(store, TEST_CLIENT, endpoints, testHttp(), now = { fixedNow }, sleep = { })
        try {
            s.uploadOrUpdateBytes("a.fit", byteArrayOf(1), "application/vnd.ant.fit", "SUB")
            fail("Erwartet: nicht erreichbar")
        } catch (e: DriveUnreachableException) {
            assertTrue(e.message!!.contains("nicht erreichbar"))
        }
    }

    @Test
    fun unreachableTokenEndpointDuringRefreshRaisesUnreachableException() {
        store.token = DriveToken("alt", "rt-REFRESH", fixedNow - 1)
        val endpoints = endpointsFor(server)
        server.shutdown()
        val s = DriveSync(store, TEST_CLIENT, endpoints, testHttp(), now = { fixedNow }, sleep = { })
        try {
            s.uploadOrUpdateBytes("a.fit", byteArrayOf(1), "application/vnd.ant.fit", "SUB")
            fail("Erwartet: nicht erreichbar")
        } catch (e: DriveUnreachableException) {
            // erwartet: später erneut versuchen statt endgültig fehlschlagen
        }
    }

    private val rateLimit403 =
        """{"error":{"code":403,"message":"User rate limit exceeded.","errors":[{"domain":"usageLimits","reason":"userRateLimitExceeded"}]}}"""

    @Test
    fun rateLimit403IsRetriedWithBackoff() {
        val sleeps = mutableListOf<Long>()
        store.ids = mapOf("SUB/a.fit" to "X1")
        server.enqueue(reply(403, rateLimit403))
        server.enqueue(reply(200, """{"id":"X1"}"""))
        DriveSync(store, TEST_CLIENT, endpointsFor(server), testHttp(), now = { fixedNow }, sleep = { sleeps += it })
            .uploadOrUpdateBytes("a.fit", byteArrayOf(1), "application/vnd.ant.fit", "SUB")
        assertEquals(2, server.requestCount)
        assertEquals(listOf(2_000L), sleeps)
    }

    @Test
    fun persistentRateLimitMeansTryLaterNotFailed() {
        store.ids = mapOf("SUB/a.fit" to "X1")
        repeat(3) { server.enqueue(reply(403, rateLimit403)) }
        try {
            sync().uploadOrUpdateBytes("a.fit", byteArrayOf(1), "application/vnd.ant.fit", "SUB")
            fail("Erwartet: vorübergehender Fehler")
        } catch (e: DriveUnreachableException) {
            assertTrue(e.message!!.contains("403"))
        }
        assertEquals(3, server.requestCount)
    }

    @Test
    fun otherForbiddenIsFinalAndNotRetried() {
        store.ids = mapOf("SUB/a.fit" to "X1")
        server.enqueue(reply(403, """{"error":{"code":403,"errors":[{"reason":"insufficientFilePermissions"}]}}"""))
        try {
            sync().uploadOrUpdateBytes("a.fit", byteArrayOf(1), "application/vnd.ant.fit", "SUB")
            fail("Erwartet: Fehler")
        } catch (e: DriveException) {
            assertTrue("kein Neuversuch später", e !is DriveUnreachableException)
        }
        assertEquals(1, server.requestCount)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
