package app.rakho.domain.layout

import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Issue #107: recognised words into readable, timed captions. */
class CaptionSegmenterTest {
    private val rate = FrameRate.FPS_30
    private fun words(vararg w: Pair<String, Long>) = w.map { TimedWord(it.first, it.second) }

    @Test
    fun `a sentence ends a caption and the next starts with the next word`() {
        val drafts = CaptionSegmenter.segment(
            words("Good" to 1_000, "morning." to 1_300, "Welcome" to 2_500, "to" to 2_800, "Dhaka!" to 3_000),
            rate, durationFrames = 300,
        )
        assertThat(drafts.map { it.text }).containsExactly("Good morning.", "Welcome to Dhaka!").inOrder()
        assertThat(drafts[0].range.start).isEqualTo(30)
        // Ends when the last word has had time to be said: 1.3 s + 0.7 s, at least 1 s long.
        assertThat(drafts[0].range.end).isEqualTo(60)
        assertThat(drafts[1].range).isEqualTo(FrameRange(75, 111))
    }

    @Test
    fun `a pause ends a caption`() {
        val drafts = CaptionSegmenter.segment(words("so" to 0, "then" to 300, "later" to 2_000, "on" to 2_200), rate, 300)
        assertThat(drafts.map { it.text }).containsExactly("so then", "later on").inOrder()
    }

    @Test
    fun `long speech is split into captions of at most two lines and six seconds`() {
        val many = (0 until 40).map { TimedWord("word$it", it * 250L) }
        val drafts = CaptionSegmenter.segment(many, rate, 900)
        assertThat(drafts.size).isGreaterThan(3)
        for (d in drafts) {
            val lines = d.text.split("\n")
            assertThat(lines.size).isAtMost(2)
            assertThat(lines.all { it.length <= 42 }).isTrue()
            assertThat(d.range.length).isAtMost(180)
        }
        // Back to back, never overlapping, every word kept in order.
        assertThat(drafts.zipWithNext().all { (a, b) -> a.range.end <= b.range.start }).isTrue()
        assertThat(drafts.flatMap { it.text.split(" ", "\n") }).isEqualTo(many.map { it.text })
    }

    @Test
    fun `a quick caption still shows for a second, unless the next one starts`() {
        val alone = CaptionSegmenter.segment(words("Hi." to 0), rate, 300)
        assertThat(alone.single().range).isEqualTo(FrameRange(0, 30))
        val crowded = CaptionSegmenter.segment(words("Hi." to 0, "Hello." to 400), rate, 300)
        assertThat(crowded[0].range).isEqualTo(FrameRange(0, 12))
        assertThat(crowded[1].range.start).isEqualTo(12)
    }

    @Test
    fun `captions stay inside the timeline and ignore empty words`() {
        val drafts = CaptionSegmenter.segment(words("  " to 0, "end" to 9_500, "beyond" to 12_000), rate, durationFrames = 300)
        assertThat(drafts.single().text).isEqualTo("end")
        assertThat(drafts.single().range).isEqualTo(FrameRange(285, 300))
        assertThat(CaptionSegmenter.segment(emptyList(), rate, 300)).isEmpty()
        assertThat(CaptionSegmenter.segment(words("x" to 0), rate, 0)).isEmpty()
    }

    @Test
    fun `Bangla and other sentence marks end captions`() {
        val drafts = CaptionSegmenter.segment(words("শুভ" to 0, "সকাল।" to 300, "আজ" to 1_200, "কেমন?" to 1_500), rate, 300)
        assertThat(drafts.map { it.text }).containsExactly("শুভ সকাল।", "আজ কেমন?").inOrder()
    }

    @Test
    fun `two lines are balanced at a space`() {
        assertThat(CaptionSegmenter.wrap(listOf("short"), 42)).isEqualTo("short")
        assertThat(CaptionSegmenter.wrap(listOf("a".repeat(50)), 42)).isEqualTo("a".repeat(50))
        val text = CaptionSegmenter.wrap("the quick brown fox jumps over the lazy dog again and again".split(" "), 42)
        val (a, b) = text.split("\n")
        assertThat(a.length).isAtMost(42)
        assertThat(b.length).isAtMost(42)
        assertThat(kotlin.math.abs(a.length - b.length)).isAtMost(8)
    }
}
