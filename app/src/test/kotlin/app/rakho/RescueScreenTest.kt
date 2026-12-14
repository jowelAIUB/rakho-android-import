package app.rakho

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.google.common.truth.Truth.assertThat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rakho.data.RakhoDatabase
import app.rakho.domain.export.FailureKind
import app.rakho.domain.export.JobEvent
import app.rakho.domain.export.JobFailure
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.ui.export.ExportScreen
import app.rakho.ui.theme.RakhoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Screen 16 rendered from durable job state: the Dhaka Diaries failure at 00:34. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class RescueScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun seededGraph(rescue: Boolean): Pair<AppGraph, String> = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = RakhoDatabase.build(Room.inMemoryDatabaseBuilder(context, RakhoDatabase::class.java))
        val graph = AppGraph(context, db)
        val seconds = listOf(7L, 8, 9, 8, 8)
        val timeline = Timeline(clips = seconds.mapIndexed { i, s -> Clip(ClipId("c$i"), SourceId("s$i"), 0, s * 30) })
        val draft = graph.projects.create("p", "Dhaka Diaries", timeline)
        val profile = OutputProfile(width = 1080, height = 1920, videoBitrate = 12_000_000)
        graph.exports.startOrGet("job", "a1", "p", draft.revision.id, profile, 1200, rescue)
        graph.exports.apply("job", JobEvent.BeginChecks("a1"))
        graph.exports.apply("job", JobEvent.ChecksPassed("a1"))
        graph.exports.apply("job", JobEvent.SectionVerified("a1", 960))
        graph.exports.apply("job", JobEvent.Failed("a1", JobFailure(FailureKind.DECODE_ERROR, frame = 1020)))
        graph to "job"
    }

    @Test
    fun `failure at 34 seconds shows the clip, the time, 80 percent saved and retry`() {
        val (graph, job) = seededGraph(rescue = true)
        compose.setContent { RakhoTheme { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) } }
        // The job arrives from Room on an IO thread, which Compose's idling does not track.
        compose.waitUntilExactlyOneExists(hasText("80% saved"), TIMEOUT_MS)
        // The clip number is a second load (the saved revision) after the job: wait for it too.
        compose.waitUntilAtLeastOneExists(hasText("in clip 5", substring = true), TIMEOUT_MS)
        compose.onNodeWithText("Export Rescue", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Stopped at 0:34.00", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Your phone couldn't process a frame in clip 5. The first 0:32.00 are saved.", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("80% saved", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Try again", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Your edit is saved on this phone.", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `without rescue the screen says the export starts again`() {
        val (graph, job) = seededGraph(rescue = false)
        compose.setContent { RakhoTheme { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) } }
        compose.waitUntilAtLeastOneExists(hasText("This export did not use Export Rescue", substring = true), TIMEOUT_MS)
        compose.onNodeWithText("This export did not use Export Rescue, so it starts again from the beginning.", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `technical details are shared from the failure screen when the export kept a report`() {
        val (graph, job) = seededGraph(rescue = true)
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        app.rakho.diagnostics.ExportReports.record(context, job,
            app.rakho.diagnostics.ExportReports.Context("DECODE_ERROR (4001) during section 11 of 12", encoder = "c2.android.avc.encoder"),
            IllegalStateException("codec gave up"))
        compose.setContent { RakhoTheme { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) } }
        compose.waitUntilExactlyOneExists(hasText("Share technical details"), TIMEOUT_MS)
        compose.onNodeWithText("Share technical details").performClick()
        val chooser = org.robolectric.Shadows.shadowOf(context as android.app.Application).nextStartedActivity
        assertThat(chooser.action).isEqualTo(android.content.Intent.ACTION_CHOOSER)
        @Suppress("DEPRECATION")
        val send = chooser.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT)!!
        assertThat(send.type).isEqualTo("text/plain")
        val text = send.getStringExtra(android.content.Intent.EXTRA_TEXT)!!
        assertThat(text).contains("DECODE_ERROR (4001) during section 11 of 12")
        assertThat(text).contains("Encoder chosen: c2.android.avc.encoder")
        assertThat(text).contains("codec gave up")
    }

    @Test
    fun `no technical details button when the failure left no report`() {
        val (graph, job) = seededGraph(rescue = true)
        compose.setContent { RakhoTheme { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) } }
        compose.waitUntilExactlyOneExists(hasText("80% saved"), TIMEOUT_MS)
        compose.onNodeWithText("Share technical details").assertDoesNotExist()
    }

    @Test
    fun `an HDR clip the phone can't convert is named, with what to do`(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = RakhoDatabase.build(Room.inMemoryDatabaseBuilder(context, RakhoDatabase::class.java))
        val graph = AppGraph(context, db)
        val timeline = Timeline(clips = listOf(7L, 8, 9).mapIndexed { i, s -> Clip(ClipId("c$i"), SourceId("s$i"), 0, s * 30) })
        val draft = graph.projects.create("p", "HDR", timeline)
        graph.exports.startOrGet("hdr", "a1", "p", draft.revision.id, OutputProfile(width = 1080, height = 1920, videoBitrate = 12_000_000), 720, false)
        graph.exports.apply("hdr", JobEvent.BeginChecks("a1"))
        graph.exports.apply("hdr", JobEvent.Failed("a1", JobFailure(FailureKind.HDR_UNSUPPORTED, frame = 450, code = "video/hevc")))
        compose.setContent { RakhoTheme { ExportScreen(graph, "hdr", onClose = {}, onOpenProject = {}) } }
        compose.waitUntilAtLeastOneExists(hasText("HDR video", substring = true), TIMEOUT_MS)
        compose.onNodeWithText("Clip 3 is HDR video, and this phone can't convert HDR to standard video. Remove the clip, or record it with HDR turned off.", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("couldn't process a frame", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    private companion object {
        const val TIMEOUT_MS = 10_000L
    }
}
