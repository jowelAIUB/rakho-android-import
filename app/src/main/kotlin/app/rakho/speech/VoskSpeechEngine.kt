package app.rakho.speech

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import app.rakho.domain.layout.TimedWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import java.io.File
import java.nio.ByteOrder
import java.util.Locale

/**
 * Offline speech recognition on any phone with Vosk (issue #112): one small model per
 * language, downloaded once into app storage, run on the CPU with per-word timings.
 */
class VoskSpeechEngine(context: Context) : SpeechEngine {
    val models: List<VoskModel> = VoskCatalog.parse(context.assets.open("vosk-models.json").bufferedReader().use { it.readText() })
    val store = VoskModelStore(File(context.filesDir, "speech-models"))

    override suspend fun availability(locale: Locale): SpeechAvailability {
        val model = VoskCatalog.forLocale(models, locale) ?: return SpeechAvailability.UNAVAILABLE
        return if (store.isInstalled(model)) SpeechAvailability.AVAILABLE else SpeechAvailability.DOWNLOADABLE
    }

    override suspend fun download(locale: Locale, onProgress: (Long, Long?) -> Unit) = withContext(Dispatchers.IO) {
        val model = VoskCatalog.forLocale(models, locale) ?: error("no speech model for $locale")
        store.install(model, onProgress)
    }

    override suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit): List<TimedWord> = withContext(Dispatchers.Default) {
        val model = VoskCatalog.forLocale(models, locale)?.takeIf(store::isInstalled) ?: error("speech model for $locale not installed")
        val words = mutableListOf<TimedWord>()
        Model(store.dir(model).path).use { m ->
            Recognizer(m, Pcm16k.RATE.toFloat()).use { r ->
                r.setWords(true)
                decode(audio) { pcm ->
                    if (pcm.isNotEmpty() && r.acceptWaveForm(pcm, pcm.size)) {
                        words += parse(r.result)
                        onHeard(words.joinToString(" ") { it.text }.takeLast(200))
                    }
                }
                words += parse(r.finalResult)
            }
        }
        words
    }

    /** Decodes the audio track of [file] to 16 kHz mono, a buffer at a time. */
    private suspend fun decode(file: File, onPcm: (ShortArray) -> Unit) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: error("no audio track")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                var stream: Pcm16kStream? = null
                val info = MediaCodec.BufferInfo()
                var inputDone = false
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (!inputDone) {
                        val i = codec.dequeueInputBuffer(10_000)
                        if (i >= 0) {
                            val n = extractor.readSampleData(codec.getInputBuffer(i)!!, 0)
                            if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                            else { codec.queueInputBuffer(i, 0, n, extractor.sampleTime, 0); extractor.advance() }
                        }
                    }
                    val o = codec.dequeueOutputBuffer(info, 10_000)
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) stream = null
                    if (o >= 0) {
                        if (stream == null) {
                            val out = codec.outputFormat
                            stream = Pcm16kStream(out.getInteger(MediaFormat.KEY_SAMPLE_RATE), out.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
                        }
                        val buffer = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val pcm = ShortArray(info.size / 2).also { buffer.get(it) }
                        codec.releaseOutputBuffer(o, false)
                        onPcm(stream.push(pcm))
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                }
            } finally {
                try { codec.stop() } catch (_: IllegalStateException) { }
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    companion object {
        /** Words with start times from a Vosk result: {"result":[{"word":"good","start":1.02,...}],"text":"..."}. */
        fun parse(json: String): List<TimedWord> {
            val result = JSONObject(json).optJSONArray("result") ?: return emptyList()
            return List(result.length()) { i ->
                val w = result.getJSONObject(i)
                TimedWord(w.getString("word"), (w.getDouble("start") * 1000).toLong())
            }
        }
    }
}

/**
 * Google's on-device engine where the phone has it (better quality), Vosk everywhere else
 * (issue #112). The choice is made per language and remembered for its download and run.
 */
class CompositeSpeechEngine(private val primary: SpeechEngine, private val fallback: SpeechEngine) : SpeechEngine {
    private val chosen = HashMap<Locale, SpeechEngine>()

    private suspend fun pick(locale: Locale): Pair<SpeechEngine, SpeechAvailability> {
        val first = try { primary.availability(locale) } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            SpeechAvailability.UNAVAILABLE
        }
        val pair = if (first != SpeechAvailability.UNAVAILABLE) primary to first else fallback to fallback.availability(locale)
        synchronized(chosen) { chosen[locale] = pair.first }
        return pair
    }

    private suspend fun engine(locale: Locale) = synchronized(chosen) { chosen[locale] } ?: pick(locale).first

    override suspend fun availability(locale: Locale) = pick(locale).second
    override suspend fun download(locale: Locale, onProgress: (Long, Long?) -> Unit) = engine(locale).download(locale, onProgress)
    override suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit) = engine(locale).transcribe(audio, locale, onHeard)
}
