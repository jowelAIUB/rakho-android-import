package app.rakho.speech

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URL
import java.util.Locale
import java.util.zip.ZipInputStream

/** One downloadable Vosk model for a spoken language (issue #112). */
data class VoskModel(val locale: Locale, val name: String, val url: String, val approxMb: Int)

/** The Vosk models Rakho offers, from assets/vosk-models.json (also checked in CI). */
object VoskCatalog {
    fun parse(json: String): List<VoskModel> {
        val root = JSONObject(json)
        val base = root.getString("base")
        val list = root.getJSONArray("models")
        return List(list.length()) { i ->
            val m = list.getJSONObject(i)
            VoskModel(Locale.forLanguageTag(m.getString("locale")), m.getString("name"), base + m.getString("name") + ".zip", m.getInt("mb"))
        }
    }

    /** The model for [locale]: the same language and country, else the same language. */
    fun forLocale(models: List<VoskModel>, locale: Locale): VoskModel? =
        models.firstOrNull { it.locale == locale } ?: models.firstOrNull { it.locale.language == locale.language }
}

/**
 * Downloads a model zip and unpacks it into [root]/<name> (issue #112). The model is only
 * "installed" once the whole archive is unpacked and a marker is written, so a cancelled or
 * failed download never leaves a half model that would crash the recogniser. Archive entries
 * that would escape the model folder are refused (zip slip), and unpacking stops at [maxBytes].
 */
class VoskModelStore(private val root: File, private val maxBytes: Long = 600L * 1024 * 1024) {
    fun dir(model: VoskModel) = File(root, model.name)

    fun isInstalled(model: VoskModel): Boolean = File(dir(model), READY).isFile

    fun installed(): List<String> = root.listFiles().orEmpty().filter { File(it, READY).isFile }.map { it.name }.sorted()

    fun delete(name: String) { File(root, name).deleteRecursively() }

    /** Fetches and unpacks [model]; [onProgress] gets bytes downloaded and the total when known. */
    fun install(model: VoskModel, onProgress: (Long, Long?) -> Unit = { _, _ -> }) {
        if (isInstalled(model)) return
        root.mkdirs()
        val zip = File(root, "${model.name}.zip.part")
        val staging = File(root, "${model.name}.staging")
        try {
            val connection = URL(model.url).openConnection().apply { connectTimeout = 20_000; readTimeout = 30_000 }
            val total = connection.contentLengthLong.takeIf { it > 0 }
            connection.getInputStream().use { input ->
                zip.outputStream().use { out ->
                    val buffer = ByteArray(1 shl 16)
                    var done = 0L
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw IOException("cancelled")
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                    if (total != null && done != total) throw IOException("download ended at $done of $total bytes")
                }
            }
            staging.deleteRecursively()
            unzip(zip, staging, model.name)
            val target = dir(model)
            target.deleteRecursively()
            if (!staging.renameTo(target)) throw IOException("could not install ${model.name}")
            File(target, READY).writeText(model.url)
        } finally {
            zip.delete()
            staging.deleteRecursively()
        }
    }

    /** Unpacks [zip] into [into], dropping the archive's top folder named [top] if it has one. */
    internal fun unzip(zip: File, into: File, top: String) {
        val base = into.canonicalFile.also { it.mkdirs() }
        var written = 0L
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val entry = z.nextEntry ?: break
                val relative = entry.name.removePrefix("$top/").removePrefix("/")
                if (relative.isEmpty()) continue
                val out = File(base, relative).canonicalFile
                if (!out.path.startsWith(base.path + File.separator)) throw IOException("unsafe entry ${entry.name}")
                if (entry.isDirectory) { out.mkdirs(); continue }
                out.parentFile?.mkdirs()
                out.outputStream().use { o ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        val n = z.read(buffer)
                        if (n < 0) break
                        written += n
                        if (written > maxBytes) throw IOException("model larger than ${maxBytes / (1024 * 1024)} MB")
                        o.write(buffer, 0, n)
                    }
                }
            }
        }
        if (written == 0L) throw IOException("empty model archive")
    }

    private companion object {
        const val READY = ".rakho-ready"
    }
}

/** Audio as Vosk wants it: 16 kHz mono 16-bit (issue #112). */
object Pcm16k {
    const val RATE = 16_000

    /**
     * Interleaved 16-bit [pcm] at [rate] Hz with [channels] channels, mixed to mono and
     * resampled to 16 kHz by linear interpolation (speech has little energy above 8 kHz).
     */
    fun convert(pcm: ShortArray, rate: Int, channels: Int): ShortArray {
        require(rate > 0 && channels > 0) { "bad audio format" }
        val frames = pcm.size / channels
        val mono = FloatArray(frames) { f -> (0 until channels).sumOf { pcm[f * channels + it].toInt() }.toFloat() / channels }
        if (rate == RATE) return ShortArray(frames) { mono[it].toInt().toShort() }
        val outFrames = (frames.toLong() * RATE / rate).toInt()
        return ShortArray(outFrames) { i ->
            val pos = i.toDouble() * rate / RATE
            val a = pos.toInt().coerceAtMost(frames - 1)
            val b = (a + 1).coerceAtMost(frames - 1)
            val t = (pos - a).toFloat()
            (mono[a] * (1 - t) + mono[b] * t).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }
}

/**
 * [Pcm16k.convert] in pieces, for audio decoded a buffer at a time: the read position carries
 * across pieces, so chunked output matches converting the whole recording at once.
 */
class Pcm16kStream(private val rate: Int, private val channels: Int) {
    init { require(rate > 0 && channels > 0) { "bad audio format" } }

    private val step = rate.toDouble() / Pcm16k.RATE
    /** Input frames received so far. */
    private var received = 0L
    /** Next output sample's position in input frames. */
    private var next = 0.0
    private var last = 0f

    fun push(pcm: ShortArray, size: Int = pcm.size): ShortArray {
        val frames = size / channels
        if (frames == 0) return ShortArray(0)
        val mono = FloatArray(frames) { f -> (0 until channels).sumOf { pcm[f * channels + it].toInt() }.toFloat() / channels }
        val start = received
        received += frames
        val out = ArrayList<Short>((frames / step).toInt() + 2)
        // Each output sample needs the input frame at or after its position: stop at the last full pair.
        while (next < received - 1 || (rate == Pcm16k.RATE && next < received)) {
            val a = kotlin.math.floor(next).toLong()
            val t = (next - a).toFloat()
            val sa = if (a < start) last else mono[(a - start).toInt()]
            val sb = if (a + 1 < start) last else if (a + 1 - start < frames) mono[(a + 1 - start).toInt()] else sa
            out += (sa * (1 - t) + sb * t).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            next += step
        }
        last = mono[frames - 1]
        return out.toShortArray()
    }
}
