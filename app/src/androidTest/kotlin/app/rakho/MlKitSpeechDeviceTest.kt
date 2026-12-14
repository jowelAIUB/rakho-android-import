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
import app.rakho.speech.MlKitSpeechEngine
import app.rakho.speech.SpeechAvailability
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Locale

/**
 * Issue #107 with the real Google ML Kit Speech Recognition. The fixture is synthesised English:
 * "Good morning. Welcome to Dhaka. Thank you very much." Where the device has on-device speech
 * recognition, the words come back in order and become timed captions. Where it hasn't (often an
 * emulator without AICore), automatic captions must say so cleanly instead of failing. The
 * outcome is written to files/e2e/speech-result.txt for the CI summary.
 */
@RunWith(AndroidJUnit4::class)
class MlKitSpeechDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun recognisesSpeechOrSaysItCant() {
        runBlocking {
            val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
            val speech = File(dir, "speech.m4a")
            assumeTrue("no speech fixture (ffmpeg without flite)", speech.isFile)
            val engine = MlKitSpeechEngine()
            val result = File(File(context.filesDir, "e2e").apply { mkdirs() }, "speech-result.txt")
            val status = runCatching { engine.availability(Locale.US) }.getOrElse { SpeechAvailability.UNAVAILABLE }
            val timeline = Timeline(clips = listOf(Clip(ClipId("s"), SourceId("s"), 0, 102)))
            val auto = AutoCaptions(engine) { _, out -> speech.copyTo(out, overwrite = true) }
            if (status == SpeechAvailability.UNAVAILABLE) {
                val failed = runCatching { auto.run(timeline, hasSound = true, Locale.US, context.cacheDir) }.exceptionOrNull()
                assertTrue("expected Unavailable, got $failed", failed is AutoCaptions.Failure.Unavailable)
                result.writeText("unavailable on API ${android.os.Build.VERSION.SDK_INT}: this device has no on-device speech recognition for en-US; Auto captions says so.\n")
                return@runBlocking
            }
            val drafts = withTimeout(5 * 60_000L) { auto.run(timeline, hasSound = true, Locale.US, context.cacheDir) }
            val text = drafts.joinToString(" ") { it.text.replace("\n", " ") }
            result.writeText("recognised on API ${android.os.Build.VERSION.SDK_INT} ($status): $text\n" +
                drafts.joinToString("\n") { "  ${it.range} ${it.text.replace("\n", " / ")}" } + "\n")
            val lower = text.lowercase()
            assertTrue("heard: $text", lower.indexOf("morning") in 0 until lower.indexOf("thank").coerceAtLeast(1))
            assertTrue("captions must not overlap: $drafts", drafts.zipWithNext().all { (a, b) -> a.range.end <= b.range.start })
        }
    }
}
