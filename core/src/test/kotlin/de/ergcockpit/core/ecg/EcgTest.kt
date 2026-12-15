package de.ergcockpit.core.ecg

import de.ergcockpit.core.dsp.ArtifactType
import de.ergcockpit.core.dsp.RrBeat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

class EcgTest {

    /** Füllt den Puffer sekundenweise mit einer Rampe, deren Wert dem Sample-Index entspricht. */
    private fun fill(buffer: EcgRingBuffer, seconds: Int, startMs: Long = 100_000L, startIndex: Int = 0): Long {
        var index = startIndex
        var t = startMs
        repeat(seconds) {
            t += 1000
            buffer.add(IntArray(130) { index++ }, t)
        }
        return t
    }

    @Test
    fun `Ringpuffer liefert zeitlich richtige Ausschnitte`() {
        val buffer = EcgRingBuffer(seconds = 20)
        assertNull(buffer.latestMs)
        val end = fill(buffer, 12)
        assertEquals(end, buffer.latestMs)
        assertEquals(12 * 130, buffer.size)

        val (start, samples) = buffer.slice(end - 10_000, end)!!
        assertEquals(1301, samples.size)
        assertEquals(end - 10_000, start)
        assertEquals(12 * 130 - 1, samples.last())
        assertTrue(samples.toList().zipWithNext().all { (a, b) -> b == a + 1 })
    }

    @Test
    fun `Ringpuffer behaelt nur die letzten Sekunden und setzt nach Luecken neu auf`() {
        val buffer = EcgRingBuffer(seconds = 20)
        val end = fill(buffer, 45)
        assertEquals(20 * 130, buffer.size)
        assertNull("älter als der Puffer", buffer.slice(end - 40_000, end - 39_000))
        val (start, samples) = buffer.slice(end - 30_000, end)!!
        assertEquals(20 * 130, samples.size)
        assertTrue(abs(start - (end - 20_000)) <= 10)

        // 5 s Funkstille, danach stimmt die Zeit wieder mit der Ankunft überein
        buffer.add(IntArray(130) { -1 }, end + 6000)
        assertEquals(end + 6000, buffer.latestMs)
        buffer.clear()
        assertNull(buffer.latestMs)
    }

    @Test
    fun `Ausschnitt umfasst fuenf Sekunden vor und nach dem Ereignis`() {
        val buffer = EcgRingBuffer()
        val trigger = SnapshotTrigger()
        var t = fill(buffer, 10)
        val event = t
        assertTrue(trigger.onEvent(event, SnapshotReason.RR_ARTIFACT, powerW = 210, heartRate = 148))
        val beats = listOf(
            RrBeat(event - 400, 410.0), RrBeat(event, 820.0, ArtifactType.TOO_LONG), RrBeat(event - 60_000, 400.0),
        )
        // Solange die Nachlaufzeit fehlt, gibt es nichts
        repeat(4) {
            t = fill(buffer, 1, startMs = t)
            assertNull(trigger.poll(t, buffer, beats))
        }
        t = fill(buffer, 1, startMs = t)
        val snapshot = trigger.poll(t, buffer, beats)!!
        assertEquals(1301, snapshot.samplesUv.size)
        assertEquals(event - 5000, snapshot.startMs)
        assertEquals(10_000L, snapshot.durationMs, 10L)
        assertEquals(SnapshotReason.RR_ARTIFACT, snapshot.reason)
        assertEquals(210, snapshot.powerW)
        assertEquals(148, snapshot.heartRate)
        assertEquals(2, snapshot.beats.size)
        assertEquals(1, trigger.saved)
        assertNull(trigger.poll(t + 1000, buffer, beats))

        val csv = snapshot.toCsv().lines()
        assertEquals("time_ms;ecg_uV", csv[0])
        assertTrue(csv[1].startsWith("-5000;"))
        assertEquals(1302, csv.filter { it.isNotEmpty() }.size)
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Long) =
        assertTrue("erwartet $expected ± $tolerance, war $actual", abs(expected - actual) <= tolerance)

    @Test
    fun `Rate-Limit gegen Speicherflut bei Dauerstoerung`() {
        val buffer = EcgRingBuffer()
        val trigger = SnapshotTrigger(minGapMs = 30_000, maxPerRide = 3)
        var t = fill(buffer, 10)
        var saved = 0
        // 10 min lang jede Sekunde ein Artefakt
        repeat(600) {
            trigger.onEvent(t, SnapshotReason.RR_ARTIFACT, 200, 150)
            t = fill(buffer, 1, startMs = t)
            if (trigger.poll(t, buffer, emptyList()) != null) saved++
        }
        assertEquals("Obergrenze je Einheit", 3, saved)
        assertEquals(3, trigger.saved)
        assertTrue(trigger.suppressed > 590)

        val spaced = SnapshotTrigger(minGapMs = 30_000, maxPerRide = 100)
        saved = 0
        repeat(300) {
            spaced.onEvent(t, SnapshotReason.HR_JUMP, null, null)
            t = fill(buffer, 1, startMs = t)
            if (spaced.poll(t, buffer, emptyList()) != null) saved++
        }
        assertEquals("höchstens einer je 30 s", 10, saved)

        // Von Hand ausgelöst gilt der Mindestabstand nicht
        assertTrue(spaced.onEvent(t, SnapshotReason.MANUAL, null, null))
    }

    @Test
    fun `ohne EKG-Daten wird das Ereignis verworfen statt ewig zu warten`() {
        val buffer = EcgRingBuffer()
        val trigger = SnapshotTrigger()
        assertTrue(trigger.onEvent(50_000, SnapshotReason.RR_ARTIFACT, null, null))
        assertNull(trigger.poll(52_000, buffer, emptyList()))
        assertNull(trigger.poll(60_000, buffer, emptyList()))
        assertEquals(0, trigger.saved)
        // Danach ist der Auslöser wieder frei
        assertTrue(trigger.onEvent(100_000, SnapshotReason.RR_ARTIFACT, null, null))
        assertFalse(trigger.onEvent(100_500, SnapshotReason.RR_ARTIFACT, null, null))
    }

    @Test
    fun `R-Zacken werden trotz T-Wellen und Rauschen an der richtigen Stelle gefunden`() {
        val random = Random(1)
        val n = 1300
        val signal = DoubleArray(n) { 15.0 * random.nextGaussian() }
        // Schläge bei 150 bpm mit leichter Unregelmäßigkeit; ein Schlag fehlt (Pause)
        val peaks = ArrayList<Int>()
        var position = 30.0
        var k = 0
        while (position < n - 40) {
            if (k != 9) peaks.add(position.roundToInt())
            position += 52.0 + 2.0 * random.nextGaussian()
            k++
        }
        for (p in peaks) {
            for (i in 0 until n) {
                val d = (i - p).toDouble()
                signal[i] += 1100.0 * exp(-0.5 * (d / 1.2) * (d / 1.2)) // R
                signal[i] -= 200.0 * exp(-0.5 * ((d - 3.2) / 1.2) * ((d - 3.2) / 1.2)) // S
                signal[i] += 260.0 * exp(-0.5 * ((d - 27.0) / 6.0) * ((d - 27.0) / 6.0)) // T
            }
        }
        val detected = RPeakDetector.detect(IntArray(n) { signal[it].roundToInt() })
        assertEquals(peaks.size, detected.size)
        for (i in peaks.indices) assertTrue("Zacke $i: ${detected[i]} statt ${peaks[i]}", abs(detected[i] - peaks[i]) <= 2)

        assertTrue(RPeakDetector.detect(IntArray(1300)).isEmpty())
        assertNotNull(RPeakDetector.detect(IntArray(50)))
    }
}
