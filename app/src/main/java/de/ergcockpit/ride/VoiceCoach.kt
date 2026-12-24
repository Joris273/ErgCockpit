package de.ergcockpit.ride

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import de.ergcockpit.core.sound.SpeechEstimate
import de.ergcockpit.core.sound.VoiceBank
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * Die Stimme der Fahrt. Sie spricht mit der natürlichen Stimme aus vorab gesprochenen Bausteinen ([BankVoice]); was
 * dort fehlt – und auf Wunsch alles – spricht die Sprachausgabe des Geräts ([DeviceVoice]).
 *
 * @param natural natürliche Stimme verwenden (Einstellung, wird bei jeder Ansage neu gelesen)
 * @param onUnavailable Meldung fürs Protokoll, wenn eine der beiden Stimmen nicht zur Verfügung steht
 */
class VoiceCoach(
    context: Context,
    private val ducker: AudioDucker,
    private val natural: () -> Boolean,
    onUnavailable: (String) -> Unit,
) {
    private val bankVoice = BankVoice(context.applicationContext, onUnavailable)
    private val deviceVoice = DeviceVoice(context.applicationContext, onUnavailable)

    @Volatile
    private var busyUntil = 0L

    /** `true`, solange eine Ansage läuft oder gleich einsetzt. */
    val speaking: Boolean get() = SystemClock.uptimeMillis() < busyUntil

    /** Dauer von [text] mit der gerade gewählten Stimme: bei der natürlichen genau, bei der des Geräts geschätzt. */
    fun durationMs(text: String): Long = (if (natural()) bankVoice.bank?.durationMs(text) else null) ?: SpeechEstimate.ms(text)

    /**
     * Spricht [text] nach [delayMs] (z. B. erst nach dem Glockenschlag). Eine neue Ansage ersetzt eine noch laufende.
     *
     * @param volume Lautstärke 0..1 relativ zur Medienlautstärke
     * @param duck laufende Musik währenddessen leiser regeln
     */
    fun say(text: String, volume: Float, duck: Boolean, delayMs: Long = 0) {
        val parts = if (natural()) bankVoice.bank?.parts(text) else null
        val length = delayMs + durationMs(text)
        busyUntil = SystemClock.uptimeMillis() + length
        if (duck) ducker.duck(length)
        if (parts != null) {
            deviceVoice.stop()
            bankVoice.play(parts, volume, delayMs, otherwise = { deviceVoice.say(text, volume, 0) })
        } else {
            bankVoice.stop()
            deviceVoice.say(text, volume, delayMs)
        }
    }
}

/**
 * Natürliche Stimme: setzt die Ansage aus den Opus-Aufnahmen in `assets/stimme` zusammen. Dekodiert wird erst beim
 * Sprechen (einige zehn Millisekunden), der fertige Satz liegt dann als ein Puffer im [AudioTrack] – ohne Lücken oder
 * Ruckeln zwischen den Bausteinen.
 */
private class BankVoice(private val context: Context, private val onUnavailable: (String) -> Unit) {

    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "stimme").apply { isDaemon = true } }
    private var track: AudioTrack? = null

    /** Verzeichnis der Aufnahmen; `null`, wenn es fehlt oder unlesbar ist */
    val bank: VoiceBank? by lazy {
        try {
            context.assets.open(INDEX).bufferedReader().useLines(VoiceBank::parse)
        } catch (e: Exception) {
            onUnavailable("Natürliche Stimme nicht lesbar (${e.message}) – es spricht die Sprachausgabe des Geräts")
            null
        }
    }

    /** @param otherwise springt ein, wenn sich die Aufnahmen nicht abspielen lassen */
    fun play(parts: List<VoiceBank.Part>, volume: Float, delayMs: Long, otherwise: () -> Unit) {
        val startAt = SystemClock.uptimeMillis() + delayMs
        executor.execute {
            try {
                val pcm = assemble(parts)
                val wait = startAt - SystemClock.uptimeMillis()
                if (wait > 0) SystemClock.sleep(wait)
                release()
                track = create(pcm).also {
                    it.setVolume(volume.coerceIn(0f, 1f))
                    it.play()
                }
            } catch (e: Exception) {
                // Tonausgabe belegt oder Aufnahme beschädigt: der Ablauf der Fahrt darf daran nicht hängen
                release()
                onUnavailable("Natürliche Stimme nicht abspielbar (${e.javaClass.simpleName}: ${e.message}) – es spricht die Sprachausgabe des Geräts")
                otherwise()
            }
        }
    }

    fun stop() = executor.execute(::release)

    private fun release() {
        track?.let { runCatching { it.release() } }
        track = null
    }

    private fun assemble(parts: List<VoiceBank.Part>): ShortArray {
        val pcm = ShortArray(parts.sumOf { samples(it.clip.durationMs) + samples(it.pauseMs) })
        context.assets.openFd(AUDIO).use { file ->
            var at = 0
            for (part in parts) {
                val length = samples(part.clip.durationMs)
                decode(file, part.clip, pcm, at, length)
                at += length + samples(part.pauseMs)
            }
        }
        return pcm
    }

    private fun samples(ms: Int): Int = ms * (SAMPLE_RATE / 1000)

    /** Dekodiert eine Aufnahme nach [out] ab [at], höchstens [length] Werte; der Rest bleibt still. */
    private fun decode(file: AssetFileDescriptor, clip: VoiceBank.Clip, out: ShortArray, at: Int, length: Int) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.fileDescriptor, file.startOffset + clip.offset, clip.length.toLong())
            val format = extractor.getTrackFormat(0)
            extractor.selectTrack(0)
            codec = MediaCodec.createDecoderByType(requireNotNull(format.getString(MediaFormat.KEY_MIME)))
            codec.configure(format, null, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo()
            var written = 0
            var inputDone = false
            while (written < length) {
                if (!inputDone) {
                    val i = codec.dequeueInputBuffer(TIMEOUT_US)
                    if (i >= 0) {
                        val n = extractor.readSampleData(requireNotNull(codec.getInputBuffer(i)), 0)
                        if (n < 0) {
                            codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, TIMEOUT_US)
                if (o < 0) continue
                if (written == 0) {
                    val f = codec.outputFormat
                    check(f.getInteger(MediaFormat.KEY_SAMPLE_RATE) == SAMPLE_RATE && f.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1) { "unerwartetes Format $f" }
                }
                written += copy(requireNotNull(codec.getOutputBuffer(o)), info, out, at + written, length - written)
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private fun copy(from: ByteBuffer, info: MediaCodec.BufferInfo, out: ShortArray, at: Int, room: Int): Int {
        from.position(info.offset)
        from.limit(info.offset + info.size)
        val values = from.order(ByteOrder.nativeOrder()).asShortBuffer()
        val n = min(values.remaining(), room)
        values.get(out, at, n)
        return n
    }

    private fun create(pcm: ShortArray): AudioTrack {
        val track = AudioTrack.Builder()
            .setAudioAttributes(CUE_ATTRIBUTES)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build()
        track.write(pcm, 0, pcm.size)
        return track
    }

    private companion object {
        const val INDEX = "stimme/ansagen.tsv"

        /** Endung `.ogg`, damit der Build die Datei nicht komprimiert: Nur so lässt sich ein Ausschnitt direkt öffnen */
        const val AUDIO = "stimme/ansagen.ogg"

        /** Der Opus-Dekoder von Android liefert immer 48 kHz */
        const val SAMPLE_RATE = 48_000
        const val TIMEOUT_US = 5_000L
    }
}

/**
 * Sprachausgabe des Geräts (deutsch). Sie startet erst, wenn sie bereit ist; vorher eintreffende Ansagen entfallen,
 * statt verspätet nachzukommen.
 */
private class DeviceVoice(context: Context, private val onUnavailable: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())

    @Volatile
    private var ready = false
    private var counter = 0
    private val tts: TextToSpeech = TextToSpeech(context) { status ->
        if (status != TextToSpeech.SUCCESS) {
            onUnavailable("Sprachausgabe des Geräts nicht verfügbar")
            return@TextToSpeech
        }
        main.post { configure() }
    }

    private fun configure() {
        val result = tts.setLanguage(Locale.GERMANY)
        if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
            onUnavailable("Keine deutsche Stimme in der Sprachausgabe des Geräts installiert")
            return
        }
        tts.setAudioAttributes(CUE_ATTRIBUTES)
        tts.setSpeechRate(SPEECH_RATE)
        ready = true
    }

    fun say(text: String, volume: Float, delayMs: Long) {
        main.postDelayed({
            if (!ready) return@postDelayed
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "cue-${counter++}")
        }, delayMs)
    }

    fun stop() {
        main.post { if (ready) tts.stop() }
    }

    private companion object {
        /** Tempo, für das [SpeechEstimate] die Dauer schätzt */
        const val SPEECH_RATE = 1.1f
    }
}
