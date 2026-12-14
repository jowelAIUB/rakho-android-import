package app.rakho

import android.graphics.Bitmap
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.click
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.ui.editor.EditorTimeline
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #36: the editor timeline's states and interactions. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w400dp-h800dp")
class EditorTimelineTest {
    @get:Rule
    val compose = createComposeRule()

    private val a = SourceId("a")
    private val b = SourceId("b")

    /** Three clips: 3 s and 2 s of source a, 4 s of source b; a caption and music. */
    private val three = Timeline(
        clips = listOf(
            Clip(ClipId("1"), a, 0, 90),
            Clip(ClipId("2"), a, 5_000_000, 60, muted = true),
            Clip(ClipId("3"), b, 0, 120),
        ),
        captions = listOf(Caption(CaptionId("c"), FrameRange(30, 90), "ঢাকা")),
        music = MusicTrack(SourceId("m")),
    )

    private class Calls {
        val scrubs = mutableListOf<Long>()
        val selects = mutableListOf<Int?>()
        val thumbs = mutableListOf<Pair<SourceId, Long>>()
        var captions = 0
        var music = 0
    }

    private fun show(timeline: Timeline, selected: Int? = null, playhead: Long = 0): Pair<Calls, (Long) -> Unit> {
        val calls = Calls()
        var head by mutableLongStateOf(playhead)
        var sel by mutableStateOf(selected)
        val image: ImageBitmap = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888).asImageBitmap()
        compose.setContent {
            RakhoTheme {
                EditorTimeline(
                    timeline, head, sel, emptySet(),
                    thumbnail = { s, us -> calls.thumbs += s to us; image },
                    onScrub = { calls.scrubs += it; head = it },
                    onSelect = { calls.selects += it; sel = it },
                    onCaptions = { calls.captions++ },
                    onMusic = { calls.music++ },
                    modifier = Modifier.width(400.dp),
                )
            }
        }
        return calls to { f: Long -> head = f }
    }

    @Test
    fun `an empty project shows the playhead and no clips`() {
        show(Timeline())
        compose.onNodeWithTag("playhead", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("clip_0").assertDoesNotExist()
        compose.onNodeWithTag("timeline_music").assertDoesNotExist()
    }

    @Test
    fun `every clip is a labelled filmstrip of its own source frames`() {
        val (calls, _) = show(three)
        compose.onNodeWithContentDescription("1 · 0:03.00").assertIsNotSelected()
        compose.onNodeWithContentDescription("2 · 0:02.00, Muted").assertExists()
        compose.onNodeWithContentDescription("3 · 0:04.00").assertExists()
        compose.waitForIdle()
        // Clip 2 starts 5 s into source a: its tiles show 5 s onwards, not the start of the file.
        assertThat(calls.thumbs.filter { it.first == a }.map { it.second }).containsAtLeast(5_500_000L, 6_500_000L)
        assertThat(calls.thumbs.map { it.first }.toSet()).containsExactly(a, b)
    }

    @Test
    fun `tapping a clip selects it and tapping empty space clears the selection`() {
        val (calls, _) = show(three)
        compose.onNodeWithTag("clip_1").performClick()
        compose.onNodeWithTag("clip_1").assertIsSelected()
        compose.onNodeWithTag("clip_0").assertIsNotSelected()
        // The empty half-screen before the first clip.
        compose.onNodeWithTag("timeline").performTouchInput { click(androidx.compose.ui.geometry.Offset(20f, centerLeft.y)) }
        compose.onNodeWithTag("clip_1").assertIsNotSelected()
        assertThat(calls.selects).containsExactly(1, null).inOrder()
    }

    @Test
    fun `dragging the timeline scrubs the playhead forward`() {
        val (calls, _) = show(three)
        compose.onNodeWithTag("timeline").performTouchInput { swipeLeft(startX = right - 10f, endX = left + 10f) }
        compose.waitForIdle()
        assertThat(calls.scrubs).isNotEmpty()
        assertThat(calls.scrubs.last()).isGreaterThan(0L)
        assertThat(calls.scrubs.last()).isLessThan(three.durationFrames)
    }

    @Test
    fun `playback moves the timeline without reporting a scrub`() {
        val (calls, setPlayhead) = show(three)
        compose.runOnIdle { setPlayhead(200) }
        compose.waitForIdle()
        assertThat(calls.scrubs).isEmpty()
    }

    @Test
    fun `caption and music rows open their tools`() {
        val (calls, _) = show(three)
        compose.onNodeWithTag("timeline_music").performClick()
        compose.onNodeWithTag("timeline_captions").performClick()
        assertThat(calls.music).isEqualTo(1)
        assertThat(calls.captions).isEqualTo(1)
    }

    @Test
    @Config(fontScale = 2f)
    fun `at 200 percent text every clip is still there and selectable`() {
        show(three)
        compose.onNodeWithContentDescription("3 · 0:04.00").assertExists()
        compose.onNodeWithTag("clip_0").performClick()
        compose.onNodeWithTag("clip_0").assertIsSelected()
    }

    @Test
    fun `long-press and drag moves a clip past the clips it crosses`() {
        val moves = mutableListOf<Pair<Int, Int>>()
        compose.setContent {
            RakhoTheme {
                EditorTimeline(three, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, Modifier.width(400.dp),
                    onMove = { from, to -> moves += from to to })
            }
        }
        // Clip 1 (90 dp) held and dragged 200 dp right: past clip 2's centre (120) and clip 3's (210).
        compose.onNodeWithTag("clip_0").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(20) { moveBy(androidx.compose.ui.geometry.Offset(10f * density, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertThat(moves).containsExactly(0 to 2)
    }

    @Test
    fun `a quick drag scrolls instead of moving a clip`() {
        val moves = mutableListOf<Pair<Int, Int>>()
        compose.setContent {
            RakhoTheme {
                EditorTimeline(three, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, Modifier.width(400.dp),
                    onMove = { from, to -> moves += from to to })
            }
        }
        compose.onNodeWithTag("clip_0").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertThat(moves).isEmpty()
    }

    @Test
    fun `TalkBack can move a clip earlier or later`() {
        val moves = mutableListOf<Pair<Int, Int>>()
        compose.setContent {
            RakhoTheme {
                EditorTimeline(three, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, Modifier.width(400.dp),
                    onMove = { from, to -> moves += from to to })
            }
        }
        fun actions(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().config
            .getOrElse(androidx.compose.ui.semantics.SemanticsActions.CustomActions) { emptyList() }
        assertThat(actions("clip_0").map { it.label }).containsExactly("Move later")
        assertThat(actions("clip_2").map { it.label }).containsExactly("Move earlier")
        compose.runOnIdle {
            assertThat(actions("clip_1").first { it.label == "Move earlier" }.action()).isTrue()
            assertThat(actions("clip_1").first { it.label == "Move later" }.action()).isTrue()
        }
        assertThat(moves).containsExactly(1 to 0, 1 to 2).inOrder()
    }
}
