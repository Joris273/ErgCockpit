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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import kotlin.math.min

/**
 * Die Stimme der Fahrt. Sie spricht mit der natürlichen Stimme aus vorab gesprochenen Bausteinen ([BankVoice]); was
 * dort fehlt – und auf Wunsch alles – spricht die Sprachausgabe des Geräts ([DeviceVoice]).
 *
 * @param natural natürliche Stimme verwenden (Einstellung, wird bei jeder Ansage neu gelesen)
 * @param onUnavailable Meldung fürs Protokoll, wenn eine der beiden Stimmen nicht zur Verfügung steht
 * @param onStarted die natürliche Stimme setzt ein, so viele Millisekunden nach dem geplanten Zeitpunkt (Diagnose)
 */
class VoiceCoach(
    context: Context,
    private val ducker: AudioDucker,
    private val natural: () -> Boolean,
    onUnavailable: (String) -> Unit,
    onStarted: (lateMs: Long) -> Unit,
) {
    private val bankVoice = BankVoice(context.applicationContext, onUnavailable, onStarted)
    private val deviceVoice = DeviceVoice(context.applicationContext, onUnavailable)

    @Volatile
    private var busyUntil = 0L

    /** `true`, solange eine Ansage läuft oder gleich einsetzt. */
    val speaking: Boolean get() = SystemClock.uptimeMillis() < busyUntil

    /**
     * Zeit von der Anforderung bis zum letzten Laut von [text], samt Anlauf der Stimme: bei der natürlichen genau, bei
     * der des Geräts geschätzt.
     */
    fun durationMs(text: String): Long =
        (if (natural()) bankVoice.bank?.durationMs(text)?.plus(VoiceBank.START_MS) else null) ?: SpeechEstimate.ms(text)

    /**
     * Spricht [text] nach [delayMs] (z. B. erst nach dem Glockenschlag), die natürliche Stimme frühestens nach
     * [VoiceBank.START_MS]. Eine neue Ansage ersetzt eine noch laufende.
     *
     * @param volume Lautstärke 0..1 relativ zur Medienlautstärke
     * @param duck laufende Musik währenddessen leiser regeln
     */
    fun say(text: String, volume: Float, duck: Boolean, delayMs: Long = 0) {
        val parts = if (natural()) bankVoice.bank?.parts(text) else null
        if (parts != null) {
            val start = max(delayMs, VoiceBank.START_MS)
            occupy(start + parts.sumOf { (it.clip.durationMs + it.pauseMs).toLong() }, duck)
            deviceVoice.stop()
            bankVoice.play(parts, volume, SystemClock.uptimeMillis() + start, otherwise = { deviceVoice.say(text, volume, 0) })
        } else {
            occupy(delayMs + SpeechEstimate.ms(text), duck)
            bankVoice.stop()
            deviceVoice.say(text, volume, delayMs)
        }
    }

    /** Bricht eine laufende oder gleich beginnende Ansage ab, z. B. weil der Abschnitt übersprungen wurde. */
    fun hush() {
        if (speaking) ducker.shorten()
        busyUntil = 0
        bankVoice.stop()
        deviceVoice.stop()
    }

    private fun occupy(ms: Long, duck: Boolean) {
        busyUntil = SystemClock.uptimeMillis() + ms
        if (duck) ducker.duck(ms)
    }
}

/**
 * Natürliche Stimme: setzt die Ansage aus den Opus-Aufnahmen in `assets/stimme` zusammen.
 *
 * Dekodiert wird erst beim Sprechen, und zwar fortlaufend: Sobald der erste Baustein im [AudioTrack] liegt, geht es zum
 * geplanten Zeitpunkt los, die übrigen folgen während der Wiedergabe. Einen ganzen Satz vorab zu dekodieren dauert am
 * Tablet 0,4 bis über 1 s (gemessen: rund siebenmal so schnell wie gesprochen); die Stimme käme dann zu spät und
 * liefe bei langen Ansagen ins Einzählen. Der Puffer fasst den ganzen Satz, damit das Schreiben nie wartet, und jeder
 * Baustein bringt seine Pause mit, so entstehen auch keine Lücken.
 */
private class BankVoice(
    private val context: Context,
    private val onUnavailable: (String) -> Unit,
    private val onStarted: (lateMs: Long) -> Unit,
) {
    private val executor = Executors.newSingleThreadExecutor { task -> Thread(task, "stimme").apply { isDaemon = true } }

    /** Nummer der jüngsten Anforderung (auch [stop] zählt): Eine ältere bricht beim nächsten Baustein ab. */
    private val latest = AtomicInteger()
    private val lock = Any()

    /** laufende Wiedergabe; gelesen und gesetzt nur unter [lock], freigegeben nur auf dem Strang der Stimme */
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

    /**
     * @param startAt Zeitpunkt des ersten Lauts ([SystemClock.uptimeMillis])
     * @param otherwise springt ein, wenn sich die Aufnahmen nicht abspielen lassen
     */
    fun play(parts: List<VoiceBank.Part>, volume: Float, startAt: Long, otherwise: () -> Unit) {
        val ticket = latest.incrementAndGet()
        executor.execute {
            try {
                speak(parts, volume, startAt, ticket)
            } catch (e: Exception) {
                // Abgebrochen, während gerade geschrieben wurde: kein Fehler
                if (ticket != latest.get()) return@execute
                // Tonausgabe belegt oder Aufnahme beschädigt: der Ablauf der Fahrt darf daran nicht hängen
                release()
                onUnavailable("Natürliche Stimme nicht abspielbar (${e.javaClass.simpleName}: ${e.message}) – es spricht die Sprachausgabe des Geräts")
                otherwise()
            }
        }
    }

    /** Verstummt sofort. */
    fun stop() {
        latest.incrementAndGet()
        synchronized(lock) {
            track?.let {
                runCatching {
                    it.pause()
                    it.flush()
                }
            }
        }
        executor.execute(::release)
    }

    private fun release() = synchronized(lock) {
        track?.let { runCatching { it.release() } }
        track = null
    }

    private fun speak(parts: List<VoiceBank.Part>, volume: Float, startAt: Long, ticket: Int) {
        if (ticket != latest.get()) return
        val next = create(parts.sumOf(::frames))
        var playing = false
        try {
            context.assets.openFd(AUDIO).use { file ->
                for (part in parts) {
                    val pcm = ShortArray(frames(part))
                    decode(file, part.clip, pcm, frames(part.clip.durationMs))
                    if (ticket != latest.get()) return
                    val written = next.write(pcm, 0, pcm.size)
                    check(written == pcm.size) { "nur $written von ${pcm.size} Werten geschrieben" }
                    if (playing) continue

                    next.setVolume(volume.coerceIn(0f, 1f))
                    next.startThresholdInFrames = pcm.size
                    val wait = startAt - SystemClock.uptimeMillis()
                    if (wait > 0) SystemClock.sleep(wait)
                    synchronized(lock) {
                        if (ticket != latest.get()) return
                        release()
                        track = next
                        next.play()
                    }
                    playing = true
                    onStarted(SystemClock.uptimeMillis() - startAt)
                }
            }
            // Ende des Stroms: Was geschrieben ist, spielt noch zu Ende
            synchronized(lock) { if (ticket == latest.get()) next.stop() }
        } finally {
            if (!playing) next.release()
        }
    }

    private fun frames(ms: Int): Int = ms * (SAMPLE_RATE / 1000)

    private fun frames(part: VoiceBank.Part): Int = frames(part.clip.durationMs + part.pauseMs)

    /** Dekodiert eine Aufnahme an den Anfang von [out], höchstens [length] Werte; der Rest bleibt still. */
    private fun decode(file: AssetFileDescriptor, clip: VoiceBank.Clip, out: ShortArray, length: Int) {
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
                written += copy(requireNotNull(codec.getOutputBuffer(o)), info, out, written, length - written)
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

    private fun create(frames: Int): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(CUE_ATTRIBUTES)
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build(),
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(frames * 2)
        .build()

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

    /** wartende Ansage (nur auf dem Hauptstrang) */
    private var queued: Runnable? = null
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
        val startAt = SystemClock.uptimeMillis() + delayMs
        main.post {
            queued?.let(main::removeCallbacks)
            queued = Runnable {
                if (!ready) return@Runnable
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume.coerceIn(0f, 1f)) }
                tts.speak(text, TextToSpeech.QUEUE_FLUSH, params, "cue-${counter++}")
            }.also { main.postAtTime(it, startAt) }
        }
    }

    fun stop() {
        main.post {
            queued?.let(main::removeCallbacks)
            queued = null
            if (ready) tts.stop()
        }
    }

    private companion object {
        /** Tempo, für das [SpeechEstimate] die Dauer schätzt */
        const val SPEECH_RATE = 1.1f
    }
}
