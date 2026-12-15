package de.ergcockpit.core.sound

import de.ergcockpit.core.engine.LoadChange
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ein Ton eines Signals.
 *
 * @param startMs Einsatz ab Beginn des Signals
 * @param gain Lautstärke relativ zu den anderen Tönen (0..1)
 */
data class Note(val frequencyHz: Double, val durationMs: Int, val startMs: Int = 0, val gain: Double = 1.0)

/**
 * Die Signaltöne der Fahrt. Sie zählen einen Lastwechsel ein und sagen dabei an, in welche Richtung es
 * geht: Vor mehr Last steigen drei kurze Töne an und enden in einem hohen, langen Ton; vor weniger Last
 * (und vor dem Ende) fallen sie ab und enden in einem tiefen, langen Ton. So ist ohne Blick auf den
 * Bildschirm klar, ob Last auf die Beine kommt oder weggeht.
 *
 * Die Töne sind weiche Glockentöne (Sinus mit wenig Obertönen, sanfter Einsatz, ausklingend) statt
 * harter Pieptöne, damit sie auch neben einem Film nicht stören.
 */
object CueSounds {

    const val SAMPLE_RATE = 44_100

    /** Töne der C-Dur-Tonleiter um C5 */
    private const val G4 = 392.00
    private const val A4 = 440.00
    private const val C5 = 523.25
    private const val D5 = 587.33
    private const val E5 = 659.25
    private const val G5 = 783.99
    private const val C6 = 1046.50

    /** so viele Sekunden vor dem Wechsel beginnt das Einzählen */
    const val COUNT_IN_SECONDS = 3

    private const val TICK_MS = 150
    private const val LONG_MS = 600

    /**
     * Einzählton [secondsLeft] Sekunden vor einem Wechsel oder `null`, wenn in dieser Sekunde keiner
     * fällig ist. Ohne spürbaren Lastwechsel wird nicht eingezählt.
     */
    fun countIn(change: LoadChange, secondsLeft: Int): List<Note>? {
        if (secondsLeft !in 1..COUNT_IN_SECONDS) return null
        val rising = listOf(C5, D5, E5)
        val pitch = when (change) {
            LoadChange.UP -> rising[COUNT_IN_SECONDS - secondsLeft]
            LoadChange.DOWN, LoadChange.END -> rising[secondsLeft - 1]
            LoadChange.SAME -> return null
        }
        return listOf(Note(pitch, TICK_MS, gain = 0.8))
    }

    /** Ton im Augenblick des Wechsels: hoch = Last ist da, tief = Last ist weg, kurz = neuer Abschnitt. */
    fun stepStart(change: LoadChange): List<Note> = when (change) {
        LoadChange.UP -> listOf(Note(G5, LONG_MS), Note(C6, LONG_MS, gain = 0.35))
        LoadChange.DOWN, LoadChange.END -> listOf(Note(G4, LONG_MS), Note(C5, LONG_MS, gain = 0.25))
        LoadChange.SAME -> listOf(Note(D5, 220, gain = 0.7))
    }

    /** Abschluss des Workouts: ruhiger, aufsteigender Dreiklang. */
    fun finished(): List<Note> = listOf(
        Note(C5, 500, startMs = 0, gain = 0.8),
        Note(E5, 500, startMs = 160, gain = 0.8),
        Note(G5, 800, startMs = 320, gain = 0.9),
    )

    /** HR+ beginnt zu drosseln: zwei kurze, tiefe Töne. */
    fun limiterEngaged(): List<Note> = listOf(
        Note(A4, 130, startMs = 0, gain = 0.7),
        Note(G4, 220, startMs = 170, gain = 0.7),
    )

    /**
     * Erzeugt das Signal als 16-Bit-Mono-PCM mit [SAMPLE_RATE]. Jeder Ton setzt weich ein, klingt aus und
     * endet bei null, damit es beim Abspielen nicht knackt.
     */
    fun render(notes: List<Note>): ShortArray {
        if (notes.isEmpty()) return ShortArray(0)
        val totalMs = notes.maxOf { it.startMs + it.durationMs }
        val mix = DoubleArray((totalMs * SAMPLE_RATE / 1000.0).roundToInt())
        for (note in notes) {
            val offset = (note.startMs * SAMPLE_RATE / 1000.0).roundToInt()
            val length = min((note.durationMs * SAMPLE_RATE / 1000.0).roundToInt(), mix.size - offset)
            val attack = (ATTACK_MS * SAMPLE_RATE / 1000.0)
            val release = (RELEASE_MS * SAMPLE_RATE / 1000.0)
            val decay = note.durationMs / 1000.0 / DECAY_TIME_CONSTANTS
            for (i in 0 until length) {
                val t = i.toDouble() / SAMPLE_RATE
                val phase = 2.0 * PI * note.frequencyHz * t
                val wave = sin(phase) + SECOND_HARMONIC * sin(2.0 * phase) + THIRD_HARMONIC * sin(3.0 * phase)
                val envelope = min(1.0, i / attack) * exp(-t / decay) * min(1.0, (length - 1 - i) / release)
                mix[offset + i] += PEAK * note.gain * wave * envelope
            }
        }
        // Überlagerte Töne dürfen nicht übersteuern
        val peak = mix.maxOf { abs(it) }
        val scale = if (peak > MAX_LEVEL) MAX_LEVEL / peak else 1.0
        return ShortArray(mix.size) { (mix[it] * scale * Short.MAX_VALUE).roundToInt().toShort() }
    }

    private const val ATTACK_MS = 8.0
    private const val RELEASE_MS = 20.0

    /** der Ton fällt über seine Dauer um so viele Zeitkonstanten ab */
    private const val DECAY_TIME_CONSTANTS = 2.5
    private const val SECOND_HARMONIC = 0.22
    private const val THIRD_HARMONIC = 0.08
    private const val PEAK = 0.55
    private const val MAX_LEVEL = 0.8
}
