package de.ergcockpit.ride

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.sound.Note
import java.util.concurrent.Executors

/**
 * Gemeinsame Audio-Eigenschaften von Ton und Stimme: wie Navigations- oder Trainingsansagen. Sie laufen über die
 * Medienlautstärke (auch in Bluetooth-Kopfhörer) und dürfen laufende Musik leiser regeln.
 */
internal val CUE_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()

/**
 * Regelt laufende Musik (Spotify & Co.) während eines Signals leiser: kurzzeitiger Audiofokus mit „Ducking“.
 * Überlappende Signale verlängern die Absenkung; danach geht die Musik von selbst wieder auf ihre Lautstärke.
 */
class AudioDucker(context: Context) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(CUE_ATTRIBUTES)
        .setWillPauseWhenDucked(false)
        .setOnAudioFocusChangeListener { }
        .build()
    private var held = false
    private var refusalLogged = false
    private var releaseAt = 0L
    private val release = Runnable { releaseIfDue() }

    /** Hält die Absenkung mindestens [durationMs] ab jetzt. */
    fun duck(durationMs: Long) = main.post {
        val until = android.os.SystemClock.uptimeMillis() + durationMs + HOLD_MS
        if (until > releaseAt) releaseAt = until
        if (!held) {
            held = runCatching { audio?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED }.getOrDefault(false)
            // Android 17 verweigert Audiofokus (und schaltet Töne stumm) ohne sichtbare App bzw. Vordergrunddienst
            // mit While-in-use-Recht. Einmal je Verweigerungsfolge protokollieren, damit es auffällt.
            if (!held && !refusalLogged) Log.w("Töne", "Audiofokus verweigert – Signale bleiben womöglich stumm")
            refusalLogged = !held
        }
        main.removeCallbacks(release)
        main.postAtTime(release, releaseAt)
    }

    /** Die Stimme wurde abgebrochen: Die Musik kommt gleich wieder hoch, nicht erst nach der geplanten Dauer. */
    fun shorten() = main.post {
        if (!held) return@post
        releaseAt = minOf(releaseAt, android.os.SystemClock.uptimeMillis() + HOLD_MS)
        main.removeCallbacks(release)
        main.postAtTime(release, releaseAt)
    }

    private fun releaseIfDue() {
        if (android.os.SystemClock.uptimeMillis() < releaseAt) {
            main.postAtTime(release, releaseAt)
            return
        }
        if (held) runCatching { audio?.abandonAudioFocusRequest(request) }
        held = false
    }

    private companion object {
        /**
         * Die Musik kommt erst nach dem Ausklang wieder hoch. Länger als der Abstand der Zählticks (1 s), damit sie
         * über den ganzen Einzähler bis zum Signal leise bleibt, statt im Sekundentakt zu „pumpen“.
         */
        const val HOLD_MS = 1100L
    }
}

/**
 * Spielt die Signaltöne der Fahrt ([CueSounds]). Jedes Signal liegt als fertig berechneter Puffer in einem eigenen
 * [AudioTrack], damit es ohne Verzögerung einsetzt.
 */
class CuePlayer(private val ducker: AudioDucker) {

    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "cue-player").apply { isDaemon = true } }
    private val tracks = HashMap<List<Note>, AudioTrack>()

    /**
     * @param volume Lautstärke 0..1 relativ zur Medienlautstärke
     * @param duck laufende Musik währenddessen leiser regeln
     */
    fun play(notes: List<Note>?, volume: Float, duck: Boolean) {
        if (notes.isNullOrEmpty() || volume <= 0f) return
        if (duck) ducker.duck(CueSounds.durationMs(notes).toLong())
        executor.execute {
            try {
                val track = tracks[notes] ?: create(notes).also { tracks[notes] = it }
                // Ein statischer Puffer muss vor jeder Wiedergabe zurückgespult werden
                if (track.playState != AudioTrack.PLAYSTATE_STOPPED) track.stop()
                track.reloadStaticData()
                track.setVolume(volume.coerceIn(0f, 1f))
                track.play()
            } catch (e: RuntimeException) {
                // Tonausgabe belegt oder nicht verfügbar: der Ablauf der Fahrt darf daran nicht hängen
                tracks.remove(notes)?.let { runCatching { it.release() } }
            }
        }
    }

    private fun create(notes: List<Note>): AudioTrack {
        val pcm = CueSounds.render(notes)
        val track = AudioTrack.Builder()
            .setAudioAttributes(CUE_ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(CueSounds.SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        return track
    }
}
