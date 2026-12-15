package de.ergcockpit.ride

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import de.ergcockpit.core.sound.CueSounds
import de.ergcockpit.core.sound.Note
import java.util.concurrent.Executors

/**
 * Spielt die Signaltöne der Fahrt ([CueSounds]).
 *
 * Die Töne laufen über den Medienkanal und fordern keinen Audiofokus an: Sie mischen sich in eine laufende
 * Wiedergabe (Musik, Video im Splitscreen), ohne sie zu unterbrechen oder leiser zu regeln, und folgen der
 * Medienlautstärke samt Bluetooth-Kopfhörer. Jedes Signal liegt als fertig berechneter Puffer in einem
 * eigenen [AudioTrack], damit es ohne Verzögerung einsetzt.
 */
class CuePlayer {

    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "cue-player").apply { isDaemon = true } }
    private val tracks = HashMap<List<Note>, AudioTrack>()

    /**
     * @param volume Lautstärke 0..1 relativ zur Medienlautstärke
     */
    fun play(notes: List<Note>?, volume: Float) {
        if (notes.isNullOrEmpty() || volume <= 0f) return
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
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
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
