package de.ergcockpit.core.sound

import de.ergcockpit.core.engine.LoadChange
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

/** Klangfarbe eines Tons. */
enum class Timbre {
    /** weicher Ton (Sinus mit wenig Obertönen) – Probeton und neutrale Hinweise */
    TONE,

    /** Holzblock: kurzer, trockener Schlag mit klarem Einsatz – Einzählen */
    TICK,

    /** Ringglocke wie beim Boxen: unharmonische Teiltöne, heller Anschlag, langer Nachklang – Last kommt */
    BELL,

    /** tiefer, ruhiger Gong mit langsamem Einsatz – Erholung */
    GONG,

    /** Blechbläser: obertonreich und tragend – Abschluss und Warnung */
    BRASS,
}

/**
 * Ein Ton eines Signals.
 *
 * @param startMs Einsatz ab Beginn des Signals
 * @param gain Lautstärke relativ zu den anderen Tönen (0..1)
 */
data class Note(
    val frequencyHz: Double,
    val durationMs: Int,
    val startMs: Int = 0,
    val gain: Double = 1.0,
    val timbre: Timbre = Timbre.TONE,
)

/**
 * Die Signaltöne der Fahrt – gebaut, um neben Musik im Kopfhörer zu bestehen und die Richtung des
 * Lastwechsels ohne Blick auf den Bildschirm klarzumachen:
 *
 * - Einzählen der letzten drei Sekunden (vor einer neuen Phase eines FTP-Tests: fünf) mit trockenen
 *   Holzblock-Schlägen, steigend vor mehr Last, fallend vor weniger Last. Perkussive Klänge mit kräftigem Einsatz setzen sich gegen Musik durch, ohne zu piepsen.
 * - Last kommt: dreifache Ringglocke wie zum Rundenbeginn beim Boxen.
 * - Last geht: tiefer, ruhiger Gong zum Durchatmen.
 * - Ende: kurze Fanfare; HR+ greift ein: zwei tiefe Bläserstöße.
 *
 * Jedes Signal wird auf fast vollen Pegel gebracht und weich begrenzt: Das hebt die mittlere Lautheit, ohne
 * zu übersteuern. Die Lautstärke regelt der Nutzer in den Einstellungen und am Gerät (Medienlautstärke).
 */
object CueSounds {

    const val SAMPLE_RATE = 44_100

    private const val A3 = 220.00
    private const val C4 = 261.63
    private const val E4 = 329.63
    private const val G4 = 392.00
    private const val A4 = 440.00
    private const val CS5 = 554.37
    private const val C5 = 523.25
    private const val E5 = 659.25
    private const val A5 = 880.00

    /** so viele Sekunden vor dem Wechsel beginnt das Einzählen */
    const val COUNT_IN_SECONDS = 3

    /** … und so viele vor einer neuen Phase eines FTP-Tests */
    const val PHASE_COUNT_IN_SECONDS = 5

    private const val TICK_MS = 140
    private const val BELL_MS = 900
    private const val BELL_GAP_MS = 170
    private const val GONG_MS = 1500

    fun countInSeconds(phaseChange: Boolean): Int = if (phaseChange) PHASE_COUNT_IN_SECONDS else COUNT_IN_SECONDS

    /**
     * Einzählton [secondsLeft] Sekunden vor einem Wechsel oder `null`, wenn in dieser Sekunde keiner
     * fällig ist. Ohne spürbaren Lastwechsel wird nicht eingezählt. Vor einer neuen Testphase ([phaseChange]) gehen
     * den drei Schlägen zwei auf dem ersten Ton voraus.
     */
    fun countIn(change: LoadChange, secondsLeft: Int, phaseChange: Boolean = false): List<Note>? {
        if (secondsLeft !in 1..countInSeconds(phaseChange)) return null
        val rising = listOf(A4, CS5, E5)
        val beat = min(secondsLeft, COUNT_IN_SECONDS)
        val pitch = when (change) {
            LoadChange.UP -> rising[COUNT_IN_SECONDS - beat]
            LoadChange.DOWN, LoadChange.END -> rising[beat - 1]
            LoadChange.SAME -> return null
        }
        return listOf(Note(pitch, TICK_MS, timbre = Timbre.TICK))
    }

    /** Signal im Augenblick des Wechsels: Glocke = Last ist da, Gong = Last ist weg, kurzer Schlag = neuer Abschnitt. */
    fun stepStart(change: LoadChange): List<Note> = when (change) {
        LoadChange.UP -> List(3) { Note(A5, BELL_MS, startMs = it * BELL_GAP_MS, gain = 1.0 - 0.1 * it, timbre = Timbre.BELL) }
        LoadChange.DOWN, LoadChange.END -> listOf(
            Note(G4, GONG_MS, timbre = Timbre.GONG),
            Note(C4, GONG_MS, startMs = 280, gain = 0.9, timbre = Timbre.GONG),
        )
        LoadChange.SAME -> listOf(Note(E5, 400, gain = 0.8, timbre = Timbre.BELL))
    }

    /** Abschluss des Workouts: kurze, aufsteigende Fanfare. */
    fun finished(): List<Note> = listOf(
        Note(C4, 220, startMs = 0, gain = 0.8, timbre = Timbre.BRASS),
        Note(E4, 220, startMs = 180, gain = 0.8, timbre = Timbre.BRASS),
        Note(G4, 220, startMs = 360, gain = 0.85, timbre = Timbre.BRASS),
        Note(C5, 900, startMs = 540, gain = 1.0, timbre = Timbre.BRASS),
        Note(G4, 900, startMs = 540, gain = 0.5, timbre = Timbre.BRASS),
    )

    /** HR+ beginnt zu drosseln: zwei tiefe Bläserstöße. */
    fun limiterEngaged(): List<Note> = listOf(
        Note(A3, 260, startMs = 0, gain = 0.9, timbre = Timbre.BRASS),
        Note(A3, 360, startMs = 360, gain = 0.9, timbre = Timbre.BRASS),
    )

    /** Länge eines Signals in Millisekunden. */
    fun durationMs(notes: List<Note>): Int = notes.maxOfOrNull { it.startMs + it.durationMs } ?: 0

    /**
     * Erzeugt das Signal als 16-Bit-Mono-PCM mit [SAMPLE_RATE]. Jeder Ton setzt ohne Sprung ein, klingt aus
     * und endet bei null, damit es beim Abspielen nicht knackt.
     */
    fun render(notes: List<Note>): ShortArray {
        if (notes.isEmpty()) return ShortArray(0)
        val mix = DoubleArray((durationMs(notes) * SAMPLE_RATE / 1000.0).roundToInt())
        for (note in notes) {
            val offset = (note.startMs * SAMPLE_RATE / 1000.0).roundToInt()
            val length = min((note.durationMs * SAMPLE_RATE / 1000.0).roundToInt(), mix.size - offset)
            val shape = Shape.of(note.timbre, note.durationMs)
            val attack = shape.attackMs * SAMPLE_RATE / 1000.0
            val release = RELEASE_MS * SAMPLE_RATE / 1000.0
            for (i in 0 until length) {
                val t = i.toDouble() / SAMPLE_RATE
                var wave = 0.0
                for (k in shape.ratios.indices) {
                    // leichtes Vibrato macht Bläser lebendig; die anderen Klangfarben bleiben ruhig
                    val vibrato = if (note.timbre == Timbre.BRASS) 1.0 + 0.004 * sin(2.0 * PI * 5.5 * t) else 1.0
                    wave += shape.amps[k] * sin(2.0 * PI * note.frequencyHz * shape.ratios[k] * vibrato * t) *
                        exp(-t / (shape.decayS * shape.partialDecay[k]))
                }
                val envelope = min(1.0, i / attack) * min(1.0, (length - 1 - i) / release)
                mix[offset + i] += note.gain * wave * envelope
            }
        }
        // auf vollen Pegel bringen und weich begrenzen: lauter, ohne zu übersteuern
        val peak = mix.maxOf { abs(it) }
        if (peak <= 0.0) return ShortArray(mix.size)
        val norm = tanh(DRIVE)
        return ShortArray(mix.size) { (MAX_LEVEL * tanh(DRIVE * mix[it] / peak) / norm * Short.MAX_VALUE).roundToInt().toShort() }
    }

    /** Teiltöne (Verhältnis zur Grundfrequenz, Lautstärke, relative Abklingzeit) und Hüllkurve einer Klangfarbe. */
    private class Shape(
        val ratios: DoubleArray,
        val amps: DoubleArray,
        val partialDecay: DoubleArray,
        val attackMs: Double,
        val decayS: Double,
    ) {
        companion object {
            fun of(timbre: Timbre, durationMs: Int): Shape {
                val d = durationMs / 1000.0
                return when (timbre) {
                    Timbre.TONE -> Shape(doubleArrayOf(1.0, 2.0, 3.0), doubleArrayOf(1.0, 0.22, 0.08), doubleArrayOf(1.0, 1.0, 1.0), 8.0, d / 2.5)
                    // Holzblock: Grundton mit zwei unharmonischen Teiltönen, die schneller verklingen
                    Timbre.TICK -> Shape(doubleArrayOf(1.0, 1.58, 2.42), doubleArrayOf(1.0, 0.55, 0.3), doubleArrayOf(1.0, 0.6, 0.4), 2.0, d / 4.0)
                    // Glocke: typische Teiltonreihe einer Ringglocke, obere Teiltöne klingen kürzer
                    Timbre.BELL -> Shape(
                        doubleArrayOf(1.0, 2.0, 2.76, 4.07), doubleArrayOf(1.0, 0.6, 0.45, 0.22),
                        doubleArrayOf(1.0, 0.7, 0.55, 0.4), 2.0, d / 3.0,
                    )
                    // Gong: tief, leicht verstimmte Obertöne (Schwebung), weicher Einsatz
                    Timbre.GONG -> Shape(
                        doubleArrayOf(1.0, 1.006, 2.0, 2.98), doubleArrayOf(1.0, 0.6, 0.45, 0.2),
                        doubleArrayOf(1.0, 1.0, 0.7, 0.5), 25.0, d / 3.0,
                    )
                    // Bläser: harmonische Reihe mit fallenden Obertönen, trägt über Musik
                    Timbre.BRASS -> Shape(
                        doubleArrayOf(1.0, 2.0, 3.0, 4.0, 5.0, 6.0), doubleArrayOf(1.0, 0.7, 0.5, 0.35, 0.22, 0.12),
                        DoubleArray(6) { 1.0 }, 30.0, d / 2.5,
                    )
                }
            }
        }
    }

    private const val RELEASE_MS = 20.0

    /** Stärke der weichen Begrenzung: hebt leise Anteile an */
    private const val DRIVE = 1.6
    private const val MAX_LEVEL = 0.95
}
