package app.rakho

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.speech.AutoCaptions
import app.rakho.speech.SpeechAvailability
import app.rakho.speech.VoskSpeechEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Issue #112 on a device: the offline engine works where Google's isn't there. The English
 * model downloads from alphacephei.com (about 40 MB), installs, and recognises the synthesised
 * fixture ("Good morning. Welcome to Dhaka. Thank you very much.") with words in order; the
 * whole Auto captions pipeline then makes non-overlapping captions. The outcome goes to
 * files/e2e/vosk-result.txt for the CI summary.
 */
@RunWith(AndroidJUnit4::class)
class VoskSpeechDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun downloadsTheEnglishModelAndRecognisesSpeech() {
        runBlocking {
            val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
            val speech = File(dir, "speech.m4a")
            assumeTrue("no speech fixture (ffmpeg without flite)", speech.isFile)
            val engine = VoskSpeechEngine(context)
            val model = engine.models.first { it.locale == Locale.US }
            engine.store.delete(model.name)
            assertEquals(SpeechAvailability.DOWNLOADABLE, engine.availability(Locale.US))
            var downloaded = 0L
            withTimeout(10 * 60_000L) { engine.download(Locale.US) { done, _ -> downloaded = done } }
            assertEquals(SpeechAvailability.AVAILABLE, engine.availability(Locale.US))

            val started = System.nanoTime()
            val words = withTimeout(5 * 60_000L) { engine.transcribe(speech, Locale.US) {} }
            val seconds = (System.nanoTime() - started) / 1e9
            val text = words.joinToString(" ") { it.text }
            val drafts = AutoCaptions(engine) { _, out -> speech.copyTo(out, overwrite = true) }
                .run(Timeline(clips = listOf(Clip(ClipId("s"), SourceId("s"), 0, 102))), hasSound = true, Locale.US, context.cacheDir)
            File(File(context.filesDir, "e2e").apply { mkdirs() }, "vosk-result.txt").writeText(
                "API ${android.os.Build.VERSION.SDK_INT}: model ${model.name} (${downloaded / 1_000_000} MB), recognised in %.1f s: \"%s\"\n".format(seconds, text) +
                    drafts.joinToString("\n") { "  ${it.range} ${it.text.replace("\n", " / ")}" } + "\n",
            )
            val lower = text.lowercase()
            assertTrue("heard: $text", lower.contains("morning") && lower.contains("thank"))
            assertTrue("in order: $text", lower.indexOf("morning") < lower.indexOf("thank"))
            assertTrue("word times rise: $words", words.zipWithNext().all { (a, b) -> a.startMs <= b.startMs })
            assertTrue("captions: $drafts", drafts.isNotEmpty() && drafts.zipWithNext().all { (a, b) -> a.range.end <= b.range.start })
        }
    }
}
