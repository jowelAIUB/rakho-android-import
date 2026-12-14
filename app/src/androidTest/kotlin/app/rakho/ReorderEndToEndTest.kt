package app.rakho

import android.content.Context
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.domain.model.Timeline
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
 * Issue #70 in the real editor: select clip 1, Move later, and the saved revision has clips 1
 * and 2 swapped with the clip still selected; the message's Undo restores the saved order.
 */
@RunWith(AndroidJUnit4::class)
class ReorderEndToEndTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun moveClipOneLaterThenUndo() {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, before) = FixtureProject.import(graph, dir)
        val projectId = runBlocking { graph.projects.loadRevision(revision.toLong())!!.first.projectId }

        compose.setContent { RakhoTheme { EditorScreen(graph, projectId, onBack = {}, onExportStarted = {}) } }
        compose.waitUntilAtLeastOneExists(hasTestTag("clip_0"), TIMEOUT_MS)
        compose.onNodeWithTag("clip_0").performClick()
        compose.waitUntilAtLeastOneExists(hasText("Move later") and hasClickAction(), TIMEOUT_MS)
        // The clip toolbar scrolls sideways; Move later is past the screen's edge on a phone.
        compose.onNodeWithText("Move later").performScrollTo().performClick()

        val swapped = listOf(before.clips[1], before.clips[0]) + before.clips.drop(2)
        val moved = awaitSaved(projectId) { it.clips == swapped }
        assertEquals(before.durationFrames, moved.durationFrames)
        compose.waitUntilAtLeastOneExists(hasText("Clip moved"), TIMEOUT_MS)

        compose.onAllNodes(hasText("Undo") and hasClickAction())[0].performClick()
        awaitSaved(projectId) { it.clips == before.clips }
    }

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
