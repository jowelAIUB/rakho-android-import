package app.rakho

import app.rakho.domain.layout.TimedWord
import app.rakho.speech.CompositeSpeechEngine
import app.rakho.speech.Pcm16k
import app.rakho.speech.Pcm16kStream
import app.rakho.speech.SpeechAvailability
import app.rakho.speech.SpeechEngine
import app.rakho.speech.VoskCatalog
import app.rakho.speech.VoskModel
import app.rakho.speech.VoskModelStore
import app.rakho.speech.VoskSpeechEngine
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Issue #112: offline speech recognition with Vosk where Google's isn't on the phone. */
@RunWith(RobolectricTestRunner::class)
class VoskFallbackTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `the shipped catalog lists well formed models, English first`() {
        val json = File("src/main/assets/vosk-models.json").readText()
        val models = VoskCatalog.parse(json)
        assertThat(models.size).isAtLeast(15)
        assertThat(models.first().locale).isEqualTo(Locale.US)
        assertThat(models.all { it.url.startsWith("https://alphacephei.com/vosk/models/vosk-model-") && it.url.endsWith(".zip") }).isTrue()
        assertThat(models.map { it.locale }.distinct()).hasSize(models.size)
        // Country first, then language.
        assertThat(VoskCatalog.forLocale(models, Locale.forLanguageTag("en-IN"))!!.name).contains("en-in")
        assertThat(VoskCatalog.forLocale(models, Locale.forLanguageTag("en-AU"))!!.name).contains("en-us")
        assertThat(VoskCatalog.forLocale(models, Locale.forLanguageTag("xx-YY"))).isNull()
    }

    private fun zip(vararg entries: Pair<String, String>): File = tmp.newFile("m${System.nanoTime()}.zip").also { f ->
        ZipOutputStream(f.outputStream()).use { z -> for ((name, body) in entries) { z.putNextEntry(ZipEntry(name)); z.write(body.toByteArray()); z.closeEntry() } }
    }

    private fun model(file: File) = VoskModel(Locale.US, "vosk-model-test", file.toURI().toURL().toString(), 1)

    @Test
    fun `a model installs from its archive, with progress, and only then counts as installed`() {
        val archive = zip("vosk-model-test/am/final.mdl" to "acoustic", "vosk-model-test/conf/model.conf" to "conf")
        val store = VoskModelStore(tmp.newFolder("models"))
        val m = model(archive)
        assertThat(store.isInstalled(m)).isFalse()
        var last = 0L
        store.install(m) { done, _ -> last = done }
        assertThat(last).isEqualTo(archive.length())
        assertThat(store.isInstalled(m)).isTrue()
        assertThat(File(store.dir(m), "am/final.mdl").readText()).isEqualTo("acoustic")
        assertThat(store.installed()).containsExactly("vosk-model-test")
        store.delete("vosk-model-test")
        assertThat(store.isInstalled(m)).isFalse()
    }

    @Test
    fun `an archive that would write outside its folder, is empty, or too big is refused and leaves nothing`() {
        val root = tmp.newFolder("models")
        val store = VoskModelStore(root, maxBytes = 100)
        assertThrows(IOException::class.java) { store.install(model(zip("vosk-model-test/../../evil" to "x"))) }
        assertThrows(IOException::class.java) { store.install(model(zip("vosk-model-test/" to ""))) }
        assertThrows(IOException::class.java) { store.install(model(zip("vosk-model-test/big" to "x".repeat(200)))) }
        assertThrows(IOException::class.java) { store.install(model(File(tmp.root, "missing.zip"))) }
        assertThat(root.listFiles().orEmpty()).isEmpty()
        assertThat(File(tmp.root.parentFile, "evil").exists()).isFalse()
    }

    @Test
    fun `audio becomes 16 kHz mono`() {
        // 48 kHz stereo, left 300 and right 100: mono 200, a third as many frames.
        val stereo = ShortArray(4800 * 2) { if (it % 2 == 0) 300 else 100 }
        val out = Pcm16k.convert(stereo, 48_000, 2)
        assertThat(out.size).isEqualTo(1600)
        assertThat(out.all { it.toInt() == 200 }).isTrue()
        assertThat(Pcm16k.convert(shortArrayOf(1, 2, 3), 16_000, 1).toList()).containsExactly(1.toShort(), 2.toShort(), 3.toShort()).inOrder()
        assertThat(Pcm16k.convert(ShortArray(441) { 7 }, 44_100, 1).size).isEqualTo(160)
        assertThrows(IllegalArgumentException::class.java) { Pcm16k.convert(shortArrayOf(1), 0, 1) }
    }

    @Test
    fun `converting in pieces matches converting the whole recording`() {
        for ((rate, channels) in listOf(48_000 to 2, 44_100 to 1, 16_000 to 1, 22_050 to 2)) {
            val frames = rate / 5
            val pcm = ShortArray(frames * channels) { (kotlin.math.sin(it / 7.0) * 8000).toInt().toShort() }
            val whole = Pcm16kStream(rate, channels).push(pcm)
            val stream = Pcm16kStream(rate, channels)
            val pieces = pcm.toList().chunked(channels * 997).flatMap { stream.push(it.toShortArray()).toList() }
            assertThat(pieces).isEqualTo(whole.toList())
            // About a fifth of a second at 16 kHz.
            assertThat(whole.size).isIn(3195..3200)
        }
        assertThat(Pcm16kStream(48_000, 2).push(ShortArray(1))).isEmpty()
    }

    @Test
    fun `Vosk results become words with start times`() {
        val json = """{"result":[{"conf":1.0,"end":1.29,"start":1.02,"word":"good"},{"conf":0.9,"end":1.8,"start":1.3,"word":"morning"}],"text":"good morning"}"""
        assertThat(VoskSpeechEngine.parse(json)).containsExactly(TimedWord("good", 1020), TimedWord("morning", 1300)).inOrder()
        assertThat(VoskSpeechEngine.parse("""{"text":""}""")).isEmpty()
    }

    private class Fixed(val status: SpeechAvailability, val name: String, val fail: Boolean = false) : SpeechEngine {
        val used = mutableListOf<String>()
        override suspend fun availability(locale: Locale): SpeechAvailability { if (fail) error("no AICore"); return status }
        override suspend fun download(locale: Locale, onProgress: (Long, Long?) -> Unit) { used += "download" }
        override suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit): List<TimedWord> { used += "transcribe"; return listOf(TimedWord(name, 0)) }
    }

    @Test
    fun `Google's engine is used where the phone has it, Vosk everywhere else`(): Unit = runBlocking {
        val google = Fixed(SpeechAvailability.AVAILABLE, "google")
        val vosk = Fixed(SpeechAvailability.DOWNLOADABLE, "vosk")
        val both = CompositeSpeechEngine(google, vosk)
        assertThat(both.availability(Locale.US)).isEqualTo(SpeechAvailability.AVAILABLE)
        assertThat(both.transcribe(File("x"), Locale.US) {}.single().text).isEqualTo("google")

        val missing = CompositeSpeechEngine(Fixed(SpeechAvailability.UNAVAILABLE, "google"), vosk)
        assertThat(missing.availability(Locale.US)).isEqualTo(SpeechAvailability.DOWNLOADABLE)
        missing.download(Locale.US) { _, _ -> }
        assertThat(missing.transcribe(File("x"), Locale.US) {}.single().text).isEqualTo("vosk")
        assertThat(vosk.used).containsExactly("download", "transcribe").inOrder()

        // A phone where asking Google's engine fails (no AICore at all) falls back too.
        val broken = CompositeSpeechEngine(Fixed(SpeechAvailability.AVAILABLE, "google", fail = true), Fixed(SpeechAvailability.AVAILABLE, "vosk"))
        assertThat(broken.transcribe(File("x"), Locale.US) {}.single().text).isEqualTo("vosk")
    }
}
