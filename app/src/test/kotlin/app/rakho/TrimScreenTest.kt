package app.rakho

import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import app.rakho.domain.time.FrameRate
import app.rakho.ui.editor.TrimEnd
import app.rakho.ui.editor.TrimScreen
import app.rakho.ui.editor.TrimSelection
import app.rakho.ui.editor.TrimmedNotice
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The trim view (issue #34): handles, live labels, accessibility actions, Done, Cancel and Undo. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class TrimScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val rate = FrameRate(30, 1)

    private class Outcome {
        var selection: TrimSelection? = null
        var lastEnd: TrimEnd? = null
        var done = 0
        var cancelled = 0
    }

    /** A 10-second source with the clip using 1 s to 4 s. */
    private fun show(initial: TrimSelection = TrimSelection(30, 120, 300)): Outcome {
        val out = Outcome()
        compose.setContent {
            RakhoTheme {
                var sel by remember { mutableStateOf(initial) }
                TrimScreen(
                    title = "Trim clip 2", rate = rate, selection = sel, aspect = 9f / 16f,
                    thumbnails = List(10) { null }, playing = false,
                    onChange = { next, end -> sel = next; out.selection = next; out.lastEnd = end },
                    onTogglePlay = {}, onCancel = { out.cancelled++ }, onDone = { out.done++ },
                )
            }
        }
        return out
    }

    private fun stateOf(description: String) =
        compose.onNodeWithContentDescription(description).fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.setProgress(value: Float) {
        performSemanticsAction(SemanticsActions.SetProgress) { check(it(value)) }
    }

    @Test
    fun `shows the clip's start, end and new length`() {
        show()
        compose.onNodeWithText("Trim clip 2").assertExists()
        compose.onNodeWithText("Length 0:03.00").assertExists()
        compose.onNodeWithText("Start  0:01.00").assertExists()
        compose.onNodeWithText("End  0:04.00").assertExists()
        assertThat(stateOf("Trim start")).isEqualTo("0:01.00")
        assertThat(stateOf("Trim end")).isEqualTo("0:04.00")
    }

    @Test
    fun `TalkBack can set a handle and the length follows`() {
        val out = show()
        compose.onNodeWithContentDescription("Trim start").setProgress(60f)
        compose.onNodeWithText("Length 0:02.00").assertExists()
        assertThat(out.selection).isEqualTo(TrimSelection(60, 120, 300))
        assertThat(out.lastEnd).isEqualTo(TrimEnd.START)
        compose.onNodeWithContentDescription("Trim start").assert(
            SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo,
                androidx.compose.ui.semantics.ProgressBarRangeInfo(60f, 0f..300f)))
    }

    @Test
    fun `a handle cannot pass the other one or the end of the source`() {
        val out = show()
        compose.onNodeWithContentDescription("Trim start").setProgress(250f)
        assertThat(out.selection).isEqualTo(TrimSelection(119, 120, 300))
        compose.onNodeWithText("Length 0:00.01").assertExists()
        compose.onNodeWithContentDescription("Trim end").setProgress(1000f)
        assertThat(out.selection).isEqualTo(TrimSelection(119, 300, 300))
    }

    @Test
    fun `accessibility actions step a handle by a frame or a second`() {
        val out = show()
        val actions = compose.onNodeWithContentDescription("Trim end").fetchSemanticsNode()
            .config[SemanticsActions.CustomActions].associateBy { it.label }
        assertThat(actions.keys).containsExactly("1 frame earlier", "1 frame later", "1 second earlier", "1 second later")
        fun perform(label: String) {
            compose.runOnUiThread { actions.getValue(label).action() }
            compose.waitForIdle()
        }
        perform("1 frame later")
        assertThat(out.selection!!.end).isEqualTo(121)
        // The same action objects keep working: they read the selection as it is now.
        perform("1 second earlier")
        perform("1 second earlier")
        assertThat(out.selection!!.end).isEqualTo(61)
        assertThat(out.lastEnd).isEqualTo(TrimEnd.END)
    }

    @Test
    fun `dragging the handles moves the in and out points`() {
        val out = show(TrimSelection(0, 300, 300))
        compose.onNodeWithContentDescription("Trim start").performTouchInput { swipeRight(centerX, centerX + 200f) }
        val afterStart = out.selection!!
        assertThat(afterStart.start).isGreaterThan(0)
        assertThat(afterStart.end).isEqualTo(300)
        compose.onNodeWithContentDescription("Trim end").performTouchInput { swipeLeft(centerX, centerX - 200f) }
        assertThat(out.selection!!.end).isLessThan(300)
        assertThat(out.selection!!.start).isEqualTo(afterStart.start)
    }

    @Test
    fun `steppers move by one frame and one second`() {
        val out = show()
        compose.onAllNodes(hasText("+1f"))[0].performClick()
        assertThat(out.selection).isEqualTo(TrimSelection(31, 120, 300))
        compose.onAllNodes(hasText("−1s"))[1].performClick()
        assertThat(out.selection).isEqualTo(TrimSelection(31, 90, 300))
    }

    @Test
    fun `Done applies and the close button cancels`() {
        val out = show()
        compose.onNodeWithText("Done").performClick()
        assertThat(out.done).isEqualTo(1)
        compose.onNodeWithContentDescription("Cancel").performClick()
        assertThat(out.cancelled).isEqualTo(1)
        assertThat(out.selection).isNull()
    }

    @Test
    fun `after Done the editor says how long the clip is now and offers Undo`() {
        var undone = 0
        var dismissed = 0
        compose.setContent {
            RakhoTheme {
                val host = remember { SnackbarHostState() }
                TrimmedNotice(150, rate, host, onUndo = { undone++ }, onDismiss = { dismissed++ })
                SnackbarHost(host)
            }
        }
        compose.onNodeWithText("Clip trimmed to 0:05.00").assertExists()
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertThat(undone).isEqualTo(1)
        assertThat(dismissed).isEqualTo(0)
    }

    @Test
    fun `no message when nothing was trimmed`() {
        compose.setContent {
            RakhoTheme {
                val host = remember { SnackbarHostState() }
                TrimmedNotice(null, rate, host, onUndo = {}, onDismiss = {})
                SnackbarHost(host)
            }
        }
        compose.onNodeWithText("Clip trimmed", substring = true).assertDoesNotExist()
    }
}
