package app.rakho

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.ui.editor.CaptionEdit
import app.rakho.ui.editor.CaptionEditor
import app.rakho.ui.editor.EditorTimeline
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #71: typing captions on the preview, and moving and resizing them on the timeline. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w400dp-h800dp")
class CaptionEditingTest {
    @get:Rule
    val compose = createComposeRule()

    private var done: Pair<String, Float>? = null
    private var cancelled = 0

    private fun editor(edit: CaptionEdit) {
        compose.setContent {
            RakhoTheme {
                Box(Modifier.size(360.dp, 640.dp)) { CaptionEditor(edit, onDone = { t, p -> done = t to p }, onCancel = { cancelled++ }) }
            }
        }
    }

    @Test
    fun `a new caption is typed on the preview and saved with Done`() {
        editor(CaptionEdit(null, "", 0.78f))
        compose.onNodeWithText("Type your caption").assertExists()
        compose.onNodeWithTag("caption_field").performTextInput("ঢাকা ডায়েরি 1080p")
        compose.onNodeWithText("Done").performClick()
        assertThat(done).isEqualTo("ঢাকা ডায়েরি 1080p" to 0.78f)
    }

    @Test
    fun `cancel leaves the caption alone`() {
        editor(CaptionEdit(CaptionId("c"), "আগের লেখা", 0.5f))
        compose.onNodeWithText("আগের লেখা").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(cancelled).isEqualTo(1)
        assertThat(done).isNull()
    }

    @Test
    fun `the grip places the caption higher, by drag or by TalkBack`() {
        editor(CaptionEdit(CaptionId("c"), "hello", 0.5f))
        val up = compose.onNodeWithTag("caption_grip").fetchSemanticsNode().config[SemanticsActions.CustomActions].first { it.label == "Move up" }
        compose.runOnIdle { assertThat(up.action()).isTrue() }
        compose.onNodeWithText("Done").performClick()
        assertThat(done!!.second).isWithin(1e-4f).of(0.45f)
        // Dragged far up: stops at the top limit, not off the frame.
        compose.onNodeWithTag("caption_grip").performTouchInput { swipeUp(startY = centerY, endY = centerY - 2_000f) }
        compose.onNodeWithText("Done").performClick()
        assertThat(done!!.second).isWithin(1e-4f).of(0.1f)
    }

    // ---- Timeline caption blocks ------------------------------------------------------------

    private val timeline = Timeline(
        clips = listOf(Clip(ClipId("1"), SourceId("a"), 0, 300)),
        captions = listOf(Caption(CaptionId("c"), FrameRange(30, 90), "ঢাকা")),
    )

    private val retimes = mutableListOf<FrameRange>()
    private val selects = mutableListOf<CaptionId>()

    private fun track(selected: CaptionId? = null) {
        compose.setContent {
            RakhoTheme {
                EditorTimeline(timeline, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, Modifier.width(400.dp),
                    selectedCaption = selected, onSelectCaption = { selects += it }, onRetimeCaption = { _, r -> retimes += r })
            }
        }
    }

    @Test
    fun `tapping a caption selects it and names its text and times`() {
        track()
        compose.onNodeWithTag("caption_0").performClick()
        assertThat(selects).containsExactly(CaptionId("c"))
        assertThat(compose.onNodeWithTag("caption_0").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription])
            .containsExactly("Caption: ঢাকা, 0:01.00 to 0:03.00")
    }

    @Test
    fun `long-press and drag slides the caption once on release`() {
        track()
        compose.onNodeWithTag("caption_0").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(10) { moveBy(Offset(3f * density, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertThat(retimes).hasSize(1)
        assertThat(retimes.single().length).isEqualTo(60)
        assertThat(retimes.single().start).isGreaterThan(30L)
    }

    @Test
    fun `a selected caption's end handle makes it longer`() {
        track(selected = CaptionId("c"))
        compose.onNodeWithTag("caption_0").assertIsSelected()
        compose.onNodeWithTag("caption_end", useUnmergedTree = true).performTouchInput {
            down(center)
            repeat(10) { moveBy(Offset(4f * density, 0f)) }
            up()
        }
        compose.waitForIdle()
        assertThat(retimes).hasSize(1)
        assertThat(retimes.single().start).isEqualTo(30L)
        assertThat(retimes.single().end).isGreaterThan(90L)
    }

    @Test
    fun `TalkBack moves and resizes by half a second`() {
        track()
        val actions = compose.onNodeWithTag("caption_0").fetchSemanticsNode().config[SemanticsActions.CustomActions].associateBy { it.label }
        assertThat(actions.keys).containsExactly("Move earlier", "Move later", "Longer", "Shorter")
        compose.runOnIdle {
            for (label in listOf("Move earlier", "Move later", "Longer", "Shorter")) assertThat(actions.getValue(label).action()).isTrue()
        }
        assertThat(retimes).containsExactly(FrameRange(15, 75), FrameRange(45, 105), FrameRange(30, 105), FrameRange(30, 75)).inOrder()
    }
}
