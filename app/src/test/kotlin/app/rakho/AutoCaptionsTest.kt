package app.rakho

import app.rakho.domain.layout.TimedWord
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.speech.AutoCaptions
import app.rakho.speech.SpeechAvailability
import app.rakho.speech.SpeechEngine
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Locale

/** Issue #107: speech to captions, with a fake recogniser. */
class AutoCaptionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val timeline = Timeline(clips = listOf(Clip(ClipId("1"), SourceId("a"), 0, 300)), music = MusicTrack(SourceId("m")))

    private class Fake(var status: SpeechAvailability, private val words: List<TimedWord>) : SpeechEngine {
        val downloads = mutableListOf<Locale>()
        var heardFile: File? = null
        override suspend fun availability(locale: Locale) = status
        override suspend fun download(locale: Locale, onProgress: (Long, Long?) -> Unit) {
            onProgress(0, 100); onProgress(100, 100); downloads += locale; status = SpeechAvailability.AVAILABLE
        }
        override suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit): List<TimedWord> {
            heardFile = audio
            assertThat(audio.readText()).isEqualTo("speech")
            onHeard("Good morning")
            return words
        }
    }

    private val rendered = mutableListOf<Timeline>()
    private val render: suspend (Timeline, File) -> Unit = { t, f -> rendered += t; f.writeText("speech") }
    private val speech = listOf(TimedWord("Good", 1_000), TimedWord("morning.", 1_300), TimedWord("Welcome!", 2_600))

    @Test
    fun `speech becomes timed captions from the clips' own sound`(): Unit = runBlocking {
        val engine = Fake(SpeechAvailability.AVAILABLE, speech)
        val progress = mutableListOf<AutoCaptions.Progress>()
        val drafts = AutoCaptions(engine, render).run(timeline, hasSound = true, Locale.US, tmp.root) { progress += it }
        assertThat(drafts.map { it.text }).containsExactly("Good morning.", "Welcome!").inOrder()
        assertThat(drafts[0].range.start).isEqualTo(30)
        // Music is left out of what the recogniser hears; the temporary file is removed.
        assertThat(rendered.single().music).isNull()
        assertThat(engine.heardFile!!.exists()).isFalse()
        assertThat(engine.downloads).isEmpty()
        assertThat(progress).containsExactly(AutoCaptions.Progress.Preparing, AutoCaptions.Progress.Listening("Good morning")).inOrder()
    }

    @Test
    fun `a language that needs its model is downloaded first`(): Unit = runBlocking {
        val engine = Fake(SpeechAvailability.DOWNLOADABLE, speech)
        val progress = mutableListOf<AutoCaptions.Progress>()
        AutoCaptions(engine, render).run(timeline, true, Locale.US, tmp.root) { progress += it }
        assertThat(engine.downloads).containsExactly(Locale.US)
        assertThat(progress.first()).isEqualTo(AutoCaptions.Progress.Downloading(0, 100))
    }

    @Test
    fun `a language this phone can't do, no sound, or no words are explained`() {
        assertThrows(AutoCaptions.Failure.Unavailable::class.java) {
            runBlocking { AutoCaptions(Fake(SpeechAvailability.UNAVAILABLE, speech), render).run(timeline, true, Locale.US, tmp.root) }
        }
        assertThrows(AutoCaptions.Failure.NoSpeech::class.java) {
            runBlocking { AutoCaptions(Fake(SpeechAvailability.AVAILABLE, speech), render).run(timeline, false, Locale.US, tmp.root) }
        }
        assertThrows(AutoCaptions.Failure.NoSpeech::class.java) {
            runBlocking { AutoCaptions(Fake(SpeechAvailability.AVAILABLE, emptyList()), render).run(timeline, true, Locale.US, tmp.root) }
        }
        assertThat(tmp.root.listFiles().orEmpty().flatMap { it.listFiles().orEmpty().toList() }).isEmpty()
    }

    @Test
    fun `the offered languages are many and well formed`() {
        assertThat(AutoCaptions.CANDIDATES.size).isAtLeast(40)
        assertThat(AutoCaptions.CANDIDATES.map { it.language }).containsAtLeast("en", "bn", "hi", "es", "ar", "zh")
        assertThat(AutoCaptions.CANDIDATES.distinct()).hasSize(AutoCaptions.CANDIDATES.size)
    }
}
