package app.rakho.domain.edit

import app.rakho.domain.DhakaDiaries
import app.rakho.domain.applied
import app.rakho.domain.export.Subtitles
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import org.junit.Test

/** Issue #105: one caption timing with a text per language. */
class CaptionLanguagesTest {
    private val editor = DhakaDiaries.editor()
    private val base = DhakaDiaries.timeline(editor)
    private val t = base.copy(captions = listOf(
        Caption(CaptionId("a"), FrameRange(30, 90), "Good morning"),
        Caption(CaptionId("b"), FrameRange(120, 210), "Dhaka at dawn"),
    ))
    private val a = CaptionId("a")
    private val b = CaptionId("b")

    private fun rejected(r: EditResult) = (r as EditResult.Rejected).reason

    @Test
    fun `a translation adds a language to every caption`() {
        val es = editor.setTranslations(t, "es", mapOf(a to " Buenos días ")).applied()
        assertThat(es.captionLanguages).containsExactly("es")
        assertThat(es.captions[0].textIn("es")).isEqualTo("Buenos días")
        // A caption without a translation keeps its original as that language's text.
        assertThat(es.captions[1].textIn("es")).isEqualTo("Dhaka at dawn")
        assertThat(es.captions[0].textIn(null)).isEqualTo("Good morning")
        assertThat(es.captions[0].textIn("fr")).isEqualTo("Good morning")
        // A later translation keeps earlier texts where it has none, and languages stay in order added.
        val more = editor.setTranslations(es, "es", mapOf(b to "Dhaka al amanecer", a to "")).applied()
        assertThat(more.captions.map { it.textIn("es") }).containsExactly("Buenos días", "Dhaka al amanecer").inOrder()
        assertThat(editor.setTranslations(more, "hi", emptyMap()).applied().captionLanguages).containsExactly("es", "hi").inOrder()
        assertThat(rejected(editor.setTranslations(t, " ", emptyMap()))).isEqualTo(EditRejection.UnknownLanguage(" "))
    }

    @Test
    fun `the shown language is what the preview and export use`() {
        val es = editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied()
        assertThat(es.shownCaptions.map { it.text }).containsExactly("Good morning", "Dhaka at dawn").inOrder()
        val shown = editor.setShownLanguage(es, "es").applied()
        assertThat(shown.shownCaptions.map { it.text }).containsExactly("Buenos días", "Dhaka at dawn").inOrder()
        // Timing is shared: the shown captions keep their ranges.
        assertThat(shown.shownCaptions.map { it.range }).isEqualTo(t.captions.map { it.range })
        assertThat(editor.setShownLanguage(shown, null).applied().shownLanguage).isNull()
        assertThat(rejected(editor.setShownLanguage(es, "fr"))).isEqualTo(EditRejection.UnknownLanguage("fr"))
    }

    @Test
    fun `editing text changes the shown language only`() {
        val es = editor.setShownLanguage(editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied(), "es").applied()
        val edited = editor.setCaptionText(es, a, "¡Buen día!").applied()
        assertThat(edited.captions[0].textIn("es")).isEqualTo("¡Buen día!")
        assertThat(edited.captions[0].text).isEqualTo("Good morning")
        val original = editor.setCaptionText(t, a, " Hello ").applied()
        assertThat(original.captions[0].text).isEqualTo("Hello")
        assertThat(rejected(editor.setCaptionText(t, a, " "))).isEqualTo(EditRejection.EmptyCaption)
        assertThat(rejected(editor.setCaptionText(t, CaptionId("x"), "y"))).isEqualTo(EditRejection.UnknownCaption(CaptionId("x")))
    }

    @Test
    fun `moving a caption moves it in every language`() {
        val es = editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied()
        val c = es.captions[0]
        val moved = editor.updateCaption(es, a, FrameRange(60, 120), c.text, c.style).applied()
        assertThat(moved.captions.first { it.id == a }.translations).containsExactly("es", "Buenos días")
    }

    @Test
    fun `removing a language removes it everywhere and shows the original`() {
        val es = editor.setShownLanguage(editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied(), "es").applied()
        val removed = editor.removeLanguage(es, "es").applied()
        assertThat(removed.captionLanguages).isEmpty()
        assertThat(removed.shownLanguage).isNull()
        val two = editor.setTranslations(es, "hi", emptyMap()).applied()
        assertThat(editor.removeLanguage(two, "hi").applied().shownLanguage).isEqualTo("es")
        assertThat(rejected(editor.removeLanguage(t, "es"))).isEqualTo(EditRejection.UnknownLanguage("es"))
    }

    @Test
    fun `projects saved before languages load unchanged`() {
        val json = Json { ignoreUnknownKeys = true }
        val old = """{"captions":[{"id":"a","range":{"start":30,"end":90},"text":"Good morning"}]}"""
        val loaded = json.decodeFromString(Timeline.serializer(), old)
        assertThat(loaded.captions.single().translations).isEmpty()
        assertThat(loaded.shownLanguage).isNull()
        assertThat(loaded.captionLanguage).isNull()
        val withLanguages = editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied().copy(captionLanguage = "en", shownLanguage = "es")
        assertThat(json.decodeFromString(Timeline.serializer(), Json.encodeToString(Timeline.serializer(), withLanguages))).isEqualTo(withLanguages)
    }

    @Test
    fun `subtitle files list captions in time order with SubRip times`() {
        val es = editor.setTranslations(t, "es", mapOf(a to "Buenos días", b to "Dhaka al\namanecer")).applied()
        val rate = FrameRate.FPS_30
        assertThat(Subtitles.srt(es.captions.reversed(), rate, "es")).isEqualTo(
            "1\n00:00:01,000 --> 00:00:03,000\nBuenos días\n\n" +
                "2\n00:00:04,000 --> 00:00:07,000\nDhaka al\namanecer\n\n",
        )
        assertThat(Subtitles.srt(es.captions, rate, null)).startsWith("1\n00:00:01,000 --> 00:00:03,000\nGood morning\n\n")
        val long = listOf(Caption(CaptionId("l"), FrameRange(3_600L * 30 + 15, 3_661L * 30), "x"), Caption(CaptionId("e"), FrameRange(0, 1), " "))
        assertThat(Subtitles.srt(long, rate, null)).isEqualTo("1\n01:00:00,500 --> 01:01:01,000\nx\n\n")
    }

    @Test
    fun `subtitle file names are safe and say their language`() {
        assertThat(Subtitles.fileName("Dhaka Diaries", "es")).isEqualTo("Dhaka Diaries.es.srt")
        assertThat(Subtitles.fileName("Dhaka Diaries", null)).isEqualTo("Dhaka Diaries.srt")
        assertThat(Subtitles.fileName("a/b:c*?", "zh-TW")).isEqualTo("a_b_c__.zh-TW.srt")
        assertThat(Subtitles.fileName("  ", null)).isEqualTo("Rakho.srt")
        assertThat(Subtitles.fileName("x".repeat(200), null)).hasLength(84)
    }

    @Test
    fun `translating again keeps captions typed by hand unless asked`() {
        val es = editor.setShownLanguage(editor.setTranslations(t, "es", mapOf(a to "Buenos días")).applied(), "es").applied()
        val typed = editor.setCaptionText(es, a, "¡Buen día!").applied()
        assertThat(typed.captions[0].edited).containsExactly("es")
        val again = editor.setTranslations(typed, "es", mapOf(a to "Buenos días", b to "Dhaka al amanecer")).applied()
        assertThat(again.captions.map { it.textIn("es") }).containsExactly("¡Buen día!", "Dhaka al amanecer").inOrder()
        val replaced = editor.setTranslations(typed, "es", mapOf(a to "Buenos días"), replaceEdited = true).applied()
        assertThat(replaced.captions[0].textIn("es")).isEqualTo("Buenos días")
        assertThat(replaced.captions[0].edited).isEmpty()
        // Editing the original marks nothing; removing a language forgets its edits.
        assertThat(editor.setCaptionText(t, a, "Hi").applied().captions[0].edited).isEmpty()
        assertThat(editor.removeLanguage(typed, "es").applied().captions[0].edited).isEmpty()
    }

    @Test
    fun `the captions' own language is recorded`() {
        assertThat(editor.setCaptionLanguage(t, "en").applied().captionLanguage).isEqualTo("en")
        assertThat(editor.setCaptionLanguage(t, null).applied().captionLanguage).isNull()
        assertThat(rejected(editor.setCaptionLanguage(t, " "))).isEqualTo(EditRejection.UnknownLanguage(" "))
    }
}
