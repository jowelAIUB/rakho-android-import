package app.rakho

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.formatTimecode
import app.rakho.ui.editor.EditorScreen
import app.rakho.ui.theme.RakhoTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #34 on a device: the real editor on the Dhaka Diaries fixture, with the device's own
 * decoders behind the trim view's preview and filmstrip. Trims clip 1 by its start handle, checks
 * the saved timeline is one second shorter, then undoes it. Run by tools/ci/emulator_export.sh.
 */
@RunWith(AndroidJUnit4::class)
class TrimEndToEndTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun trimClipOneInTheEditorThenUndo() {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, before) = FixtureProject.import(graph, dir)
        val projectId = runBlocking { graph.projects.loadRevision(revision.toLong())!!.first.projectId }
        val rate = before.rate
        val second = rate.frameAt(1_000_000)
        val clip = before.clips.first()

        compose.setContent { RakhoTheme { EditorScreen(graph, projectId, onBack = {}, onExportStarted = {}) } }
        // Clip tools appear once a clip is tapped on the timeline (issue #36).
        compose.waitUntilAtLeastOneExists(hasTestTag("clip_0"), TIMEOUT_MS)
        compose.onNodeWithTag("clip_0").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Trim") and hasClickAction(), TIMEOUT_MS)
        compose.onNodeWithText("Trim").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Trim clip 1"), TIMEOUT_MS)
        compose.onNodeWithText("Length ${formatTimecode(clip.frames, rate)}").assertExists()

        // Move the start handle to 1 s, as TalkBack would.
        compose.onNodeWithContentDescription("Trim start")
            .performSemanticsAction(SemanticsActions.SetProgress) { check(it(second.toFloat())) }
        val trimmed = clip.frames - second
        compose.onNodeWithText("Length ${formatTimecode(trimmed, rate)}").assertExists()
        compose.onNodeWithText("Done").performClick()

        compose.waitUntilAtLeastOneExists(hasText("Clip trimmed to ${formatTimecode(trimmed, rate)}"), TIMEOUT_MS)
        val saved = awaitSaved(projectId) { it.durationFrames == before.durationFrames - second }
        assertEquals(rate.startUs(second), saved.clips.first().sourceStartUs)
        assertEquals(trimmed, saved.clips.first().frames)
        assertEquals(before.clips.drop(1), saved.clips.drop(1))

        // The header's Undo restores the clip exactly.
        compose.onAllNodes(hasText("Undo") and hasClickAction())[0].performClick()
        val restored = awaitSaved(projectId) { it.durationFrames == before.durationFrames }
        assertEquals(before.clips, restored.clips)
    }

    /** The project's saved timeline once [done] holds; saves are asynchronous. */
    private fun awaitSaved(projectId: String, done: (Timeline) -> Boolean): Timeline = runBlocking {
        var last: Timeline? = null
        withTimeoutOrNull(TIMEOUT_MS) {
            while (last?.let(done) != true) {
                delay(100)
                last = graph.projects.load(projectId)?.timeline
            }
        }
        val saved = last
        assertTrue("timeline was not saved as expected: $saved", saved != null && done(saved))
        saved!!
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
