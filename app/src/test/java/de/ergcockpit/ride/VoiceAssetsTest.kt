package de.ergcockpit.ride

import de.ergcockpit.core.domain.StepKind
import de.ergcockpit.core.engine.LoadChange
import de.ergcockpit.core.engine.RideEvent
import de.ergcockpit.core.engine.SeriesPreview
import de.ergcockpit.core.engine.StepPreview
import de.ergcockpit.core.sound.AnnouncementTiming
import de.ergcockpit.core.sound.Announcements
import de.ergcockpit.core.sound.VoiceBank
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Die Aufnahmen der natürlichen Stimme in `assets/stimme`: passen Datei und Verzeichnis zusammen, fehlt nichts? */
class VoiceAssetsTest {

    private val index = File("src/main/assets/stimme/ansagen.tsv").readLines()
    private val bank = VoiceBank.parse(index.asSequence())
    private val clips = index.filter { it.isNotBlank() && !it.startsWith("#") }.map { line ->
        val (text, offset, length, ms) = line.split('\t')
        VoiceBank.Clip(text, offset.toInt(), length.toInt(), ms.toInt())
    }

    private fun step(
        seconds: Int? = 240, from: Int? = 280, to: Int? = from, cadence: Int? = null, kind: StepKind = StepKind.WORK,
        rep: Int? = null, reps: Int? = null, series: SeriesPreview? = null,
    ) = StepPreview("", kind, seconds, from, to, rep = rep, reps = reps, series = series, cadenceRpm = cadence)

    @Test
    fun `jede uebliche Ansage kommt vollstaendig aus Aufnahmen`() {
        val missing = LinkedHashSet<String>()
        fun check(text: String?) {
            if (text != null && bank.parts(text) == null) missing += text
        }

        fun announce(change: LoadChange, next: StepPreview?) {
            check(Announcements.upcoming(change, next))
            check(Announcements.upcomingShort(change, next))
        }
        for (change in LoadChange.entries) for (kind in StepKind.entries) announce(change, step(kind = kind))
        announce(LoadChange.UP, step(seconds = null, from = null))
        announce(LoadChange.DOWN, step(from = null, kind = StepKind.FREE, cadence = 90))
        // jede Dauer bis vier Stunden, auch krumme
        for (s in 1..4 * 3600 - 151) announce(LoadChange.UP, step(seconds = s))
        for (w in 20..800) {
            announce(LoadChange.UP, step(from = w))
            announce(LoadChange.UP, step(from = w, cadence = 65))
            announce(LoadChange.DOWN, step(from = w, to = 820 - w, kind = StepKind.COOLDOWN))
            announce(LoadChange.DOWN, step(from = w, to = 820 - w, cadence = 90))
        }
        for (rpm in 40..130) announce(LoadChange.SAME, step(cadence = rpm))
        for (reps in 2..40) for (rep in 1..reps) announce(LoadChange.UP, step(rep = rep, reps = reps))
        for (reps in 2..60) {
            announce(LoadChange.UP, step(series = SeriesPreview(reps, 30, 330, 15, 150)))
            announce(LoadChange.UP, step(series = SeriesPreview(reps, 40, null, 20, null)))
            for (rep in 1..reps) check(Announcements.forEvent(RideEvent.StepStarted(1, "", false, rep = rep, reps = reps, shortSeries = true)))
        }
        check(Announcements.forEvent(RideEvent.StepStarted(1, "", false, afterSeries = true)))
        check(Announcements.forEvent(RideEvent.Halfway(120)))
        check(Announcements.forEvent(RideEvent.Finished))
        check(Announcements.LIMITER)
        // FTP-Tests: freie Testblöcke ohne Watt, Rampe ohne Dauer
        for (seconds in listOf(60, 720)) announce(LoadChange.UP, step(seconds = seconds, from = null))
        announce(LoadChange.SAME, step(seconds = 30, from = null, kind = StepKind.FREE).copy(leadIn = true))
        for (w in 80..800) for (next in listOf(true, false)) announce(LoadChange.UP, step(seconds = null, from = w).copy(nextRampStage = next))
        assertTrue("${missing.size} ohne Aufnahme, z. B. ${missing.take(8)}", missing.isEmpty())
    }

    @Test
    fun `Verzeichnis und Tondatei gehoeren zusammen`() {
        val audio = File("src/main/assets/stimme/ansagen.ogg").readBytes()
        val data = ByteBuffer.wrap(audio).order(ByteOrder.LITTLE_ENDIAN)
        var expected = 0
        for (clip in clips) {
            assertEquals("${clip.text}: schließt nicht an", expected, clip.offset)
            expected += clip.length
            // Opus-Kopf auf der ersten Seite: Kennung, Kanäle, Vorlauf
            assertEquals(clip.text, "OpusHead", String(audio, clip.offset + 28, 8, Charsets.US_ASCII))
            assertEquals(clip.text, 1, audio[clip.offset + 37].toInt())
            val preSkip = data.getShort(clip.offset + 38).toInt()
            var at = clip.offset
            var samples = 0L
            while (at < expected) {
                assertEquals("${clip.text}: Ogg-Seite bei $at", "OggS", String(audio, at, 4, Charsets.US_ASCII))
                samples = data.getLong(at + 6)
                val segments = audio[at + 26].toInt() and 0xFF
                at += 27 + segments + (0 until segments).sumOf { audio[at + 27 + it].toInt() and 0xFF }
            }
            assertEquals("${clip.text}: Seiten enden nicht mit der Aufnahme", expected, at)
            val ms = (samples - preSkip) / 48
            assertTrue("${clip.text}: ${clip.durationMs} ms im Verzeichnis, $ms ms in der Datei", abs(ms - clip.durationMs) <= 25)
        }
        assertEquals(audio.size, expected)
        assertEquals("doppelte Einträge", clips.size, bank.size)
    }

    @Test
    fun `jeder Baustein ist kurz genug, um bis zum Sprechbeginn dekodiert zu sein`() {
        // am Tablet gemessen, Prozessor im Leerlauf: rund 50 ms fester Anteil, 115 ms je Sekunde Aufnahme
        val slowest = clips.maxBy { it.durationMs }
        val ms = 50 + slowest.durationMs * 115 / 1000
        assertTrue("„${slowest.text}“ (${slowest.durationMs} ms) braucht etwa $ms ms", ms <= VoiceBank.START_MS)
    }

    @Test
    fun `auch lange Ansagen sind vor dem Einzaehlen zu Ende`() {
        val speech: (String) -> Long = { VoiceBank.START_MS + requireNotNull(bank.durationMs(it)) }
        val long = listOf(
            step(seconds = 14 * 60 + 55, from = 283, cadence = 65, rep = 12, reps = 15),
            step(seconds = 630, from = 197, to = 113, cadence = 85, kind = StepKind.COOLDOWN),
            step(series = SeriesPreview(13, 30, 337, 15, 177)),
        )
        for (next in long) {
            val lead = AnnouncementTiming.leadSeconds(RideEvent.Upcoming(0, LoadChange.UP, next), speech)
            val text = requireNotNull(AnnouncementTiming.text(RideEvent.Upcoming(lead, LoadChange.UP, next), speech))
            assertEquals("ausführliche Fassung", Announcements.upcoming(LoadChange.UP, next), text)
            assertTrue("„$text“ braucht $lead s Vorlauf", lead < AnnouncementTiming.MAX_LEAD_S)
        }
    }
}
