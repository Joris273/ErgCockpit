package de.ergcockpit.export

import de.ergcockpit.dyn.Dyn
import de.ergcockpit.dyn.Obj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Golden-Vergleich gegen das Python-Original (`intervalls_abruf_final`): derselbe Knopf „Nach dem
 * Training" mit denselben Fixture-Antworten. Verglichen wird textgenau: JSON-Ausgaben, Markdown,
 * Cache, Anfragen (Methode, Pfad, Parameter), Wartezeiten und Statusmeldungen.
 */
class PostRideGoldenTest {

    // Der Vergleich ist zeichengenau, auch beim Vorzeichen der Null (`-0.0`, `-0.0%`).

    private fun resultObj(r: PostRideResult): LinkedHashMap<String, Any?> = linkedMapOf(
        "quick_count" to r.quickCount,
        "window_ids" to r.windowIds,
        "skipped" to r.skipped,
        "incomplete" to r.incomplete,
        "removed" to r.removed,
        "backfilled" to r.backfilled,
        "backfill_pending" to r.backfillPending,
        "cancelled" to r.cancelled,
        "save_failed" to r.saveFailed,
        "duplicates" to r.duplicates,
        "wellness_error" to r.wellnessError,
        "detail_count" to r.detailCount,
        "quick_activities" to r.quickActivities,
        "wellness_map" to r.wellnessMap,
    )

    private fun runScenario(name: String, cacheJson: String?, h: Harness): PostRideResult =
        PostRideExport(h.api, Golden.conf(name), h.sleep).run(
            cacheJson = cacheJson,
            today = Golden.today,
            now = Golden.now,
            shouldCancel = { false },
            status = { progress, text -> h.statuses += listOf(progress, text) },
            saveCache = { h.saves += it; true },
        )

    private fun checkScenario(name: String, cacheJson: String?) {
        Harness(name).use { h ->
            val result = runScenario(name, cacheJson, h)
            val names = result.files.map { it.name }

            val actual = LinkedHashMap<String, Any?>()
            actual["requests"] = h.requests()
            actual["waits_ms"] = h.waits.toList()
            actual["status"] = h.statuses.toList()
            actual["plan"] = linkedMapOf<String, Any?>("note" to result.planNote)
            actual["cache_migrated"] = result.cacheMigrated
            actual["cache_saves"] = h.saves.size.toLong()
            actual["files"] = names
            actual["result"] = resultObj(result)
            val okSummary = result.summary(names, emptyList())
            actual["summary_ok"] = linkedMapOf<String, Any?>("text" to okSummary.first, "is_error" to okSummary.second)
            actual["details_ok"] = result.detailLines(names, emptyList())
            val errSummary = result.summary(names.take(1), listOf("Drive-Fehler 503"))
            actual["summary_err"] = linkedMapOf<String, Any?>("text" to errSummary.first, "is_error" to errSummary.second)

            val expected = Golden.expected(name)
            assertEquals("Schlüsselmenge", expected.keys, actual.keys)
            val differences = mutableListOf<String>()
            for (key in expected.keys) {
                val want = Dyn.stringify(expected[key], 2)
                val got = Dyn.stringify(actual[key], 2)
                if (want != got) differences += "[$name] Abweichung bei '$key'"
            }

            // Dateien: Namen, Reihenfolge und Inhalt.
            val expectedFiles = Dyn.list(expected["files"])!!.map { it as String }
            if (expectedFiles != names) differences += "[$name] Dateiliste ${names} statt $expectedFiles"
            for (file in result.files) {
                if (Golden.text("golden/$name/${file.name}") != file.content) {
                    differences += "[$name] Inhalt von ${file.name} weicht ab"
                }
            }

            // Cache: wie die Python-Ausgabe.
            if (Golden.text("golden/$name/cache.json") != result.cacheJson) {
                differences += "[$name] Cache weicht ab"
            }
            assertEquals("Abweichungen gegen das Python-Original", emptyList<String>(), differences)

            // Der Schlüssel darf in keiner Meldung stehen.
            (h.logs + h.statuses.map { it[1] as String } + listOf(h.api.toString(), result.planNote, result.cacheJson))
                .forEach { assertFalse(it.contains(Golden.apiKey)) }
        }
    }

    @Test
    fun run1_frischerCache_wieDasPythonOriginal() = checkScenario("run1", cacheJson = null)

    @Test
    fun run2_mitCacheAusRun1_ladeKeineVollstaendigenEinheitenNeu() {
        Harness("run2").use { h ->
            val cache = Golden.text("golden/run1/cache.json")
            val result = runScenario("run2", cache, h)
            assertFalse("Cache aus Schema 2 darf nicht migriert werden", result.cacheMigrated)
            val paths = h.requests().map { Dyn.obj(it)!!["path"] as String }
            assertFalse("bereits vollständige Einheit o2001 wurde neu geladen",
                paths.any { it.startsWith("/activity/o2001") })
            assertFalse("bereits vollständige Einheit o2002 wurde neu geladen",
                paths.any { it.startsWith("/activity/o2002") })
        }
        checkScenario("run2", cacheJson = Golden.text("golden/run1/cache.json"))
    }

    @Test
    fun run3_wellnessAusgefallen_meldetFehlerOhneAbbruch() = checkScenario("run3", cacheJson = null)

    @Test
    fun abbruchUeberShouldCancel_liefertKeinenQuickExport() {
        Harness("run1").use { h ->
            val result = PostRideExport(h.api, Golden.conf("run1"), h.sleep).run(
                cacheJson = null,
                today = Golden.today,
                now = Golden.now,
                shouldCancel = { true },
                saveCache = { true },
            )
            assertTrue(result.cancelled)
            assertNull(result.quickMarkdown)
            assertTrue(result.files.none { it.name == PostRideExport.QUICK_MD_FILE })
            val paths = h.requests().map { Dyn.obj(it)!!["path"] as String }
            assertFalse("nach Abbruch wurde noch eine Einheit geladen", paths.any { it.startsWith("/activity/") })
        }
    }

    @Test
    fun trainingsplanFehlt_kippt_den_Export_nicht() {
        val events404 = linkedMapOf<String, Any?>("status" to 404L, "body" to null)
        Harness("run1", linkedMapOf<String, Any?>("/athlete/i4242/events" to listOf(events404))).use { h ->
            val result = runScenario("run1", null, h)
            assertEquals(" · Trainingsplan nicht aktualisiert (Daten nicht gefunden (404).)", result.planNote)
            assertTrue(result.files.none { it.name == PostRideExport.PLAN_MD_FILE })
            assertTrue(result.files.any { it.name == PostRideExport.QUICK_MD_FILE })
            assertEquals(7L, result.quickCount)
        }
    }

    @Test
    fun schemaMigration_wirdErkannt() {
        assertTrue(PostRideExport.needsMigration("{\"activities\":[]}"))
        assertFalse(PostRideExport.needsMigration("{\"meta\":{\"schema\":2},\"activities\":[]}"))
        assertFalse(PostRideExport.needsMigration(null))
    }
}
