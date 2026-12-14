package app.rakho

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.debug.FaultInjection
import app.rakho.domain.export.FailureKind
import app.rakho.domain.export.JobState
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.export.RunOutcome
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * End-to-end export of the Dhaka Diaries fixture on a device or emulator with the production
 * coordinator, Media3 and the device's own codecs. Run by tools/ci/emulator_export.sh, which
 * pushes the fixture, passes `fixtureDir` and pulls the exported files for tools/fixture/verify.py.
 *
 * 1. Standard export: one pass, published to the gallery.
 * 2. Rescue export with a failure injected at input frame 1,020: ten sections (960 frames)
 *    are committed, the job fails at 1,020, a resume renders only the last two and the
 *    result is published once.
 */
@RunWith(AndroidJUnit4::class)
class ExportEndToEndTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph
    private val args = InstrumentationRegistry.getArguments()

    @org.junit.Before
    @org.junit.After
    fun disarm() {
        // A test that stops early must not leave a fault armed for the next one.
        FaultInjection.armedFrame = null
    }

    private fun fixtureDir(): File = FixtureProject.dir(context, args)

    private fun importFixture(dir: File): Pair<String, Timeline> = FixtureProject.import(graph, dir)

    private fun profileFor(dir: File): OutputProfile = FixtureProject.profile(dir)

    /** Results go to app-private storage; the CI script reads them with `run-as`. */
    private fun pullable(name: String, uri: String) {
        val out = File(File(context.filesDir, "e2e").apply { mkdirs() }, name)
        context.contentResolver.openInputStream(Uri.parse(uri))!!.use { input -> out.outputStream().use { input.copyTo(it) } }
    }

    /**
     * Opens the real editor on the fixture project and plays the preview. Preview 0.1.14 crashed
     * here: CompositionPlayer requires each item's source duration, which export does not.
     */
    @Test
    fun editorPreviewPlays(): Unit = runBlocking {
        val dir = fixtureDir()
        val (revision, _) = importFixture(dir)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        val vm = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { app.rakho.ui.editor.EditorViewModel(graph, projectId) }
        try {
            val ready = kotlinx.coroutines.withTimeoutOrNull(30_000) {
                while (true) {
                    val state = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        Triple(vm.state.value.loading, vm.state.value.previewUnavailable, vm.player.playbackState)
                    }
                    assertEquals("preview reported unavailable", false, state.second)
                    if (!state.first && state.third == androidx.media3.common.Player.STATE_READY) break
                    kotlinx.coroutines.delay(100)
                }
            }
            assertEquals("preview never became ready", Unit, ready)
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.player.play() }
            kotlinx.coroutines.delay(1_500)
            val position = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.player.currentPosition }
            assertEquals("preview did not advance (position $position ms)", true, position > 200)
            assertEquals(false, vm.state.value.previewUnavailable)
        } finally {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { vm.player.release() }
        }
    }

    /** Repeated because the failure it guards against was intermittent (see docs/export-rescue-proof.md). */
    @Test
    fun standardExport(): Unit = runBlocking {
        val dir = fixtureDir()
        repeat(REPEATS) { i ->
            val (revision, timeline) = importFixture(dir)
            val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(),
                graph.projects.loadRevision(revision.toLong())!!.first.projectId, revision.toLong(), profileFor(dir),
                timeline.durationFrames, rescueEnabled = false).job
            val outcome = graph.coordinator.run(job.id)
            assertEquals("job ended as ${graph.exports.get(job.id)}", RunOutcome.COMPLETED, outcome)
            pullable("standard-${i + 1}.mp4", graph.exports.get(job.id)!!.outputUri!!)
        }
    }

    @Test
    fun rescueAfterFailureAtFrame1020(): Unit = runBlocking {
        val dir = fixtureDir()
        val (revision, timeline) = importFixture(dir)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
            revision.toLong(), profileFor(dir), timeline.durationFrames, rescueEnabled = true).job

        FaultInjection.armedFrame = 1020
        assertEquals(RunOutcome.FAILED, graph.coordinator.run(job.id))
        val failed = graph.exports.get(job.id)!!
        assertEquals(JobState.FAILED, failed.state)
        assertEquals("failure was ${failed.failure}", FailureKind.DECODE_ERROR, failed.failure!!.kind)
        assertEquals(1020L, failed.failure!!.frame)
        assertEquals(960L, failed.verifiedFrames)
        // Sections never cross a cut: everything before 32 s is 10 sections (960 frames).
        val before = graph.exports.sections(job.id)
        assertEquals(10, before.size)
        // The failure screen can share what failed (issue #48).
        val report = app.rakho.diagnostics.ExportReports.forJob(context, job.id)
        assertEquals("report: $report", true, report?.contains("DECODE_ERROR") == true && report.contains("section 11 of") &&
            report.contains("Encoder chosen: ") && report.contains("Frame: 1020"))

        graph.coordinator.resume(job.id)
        val outcome = graph.coordinator.run(job.id)
        assertEquals("job ended as ${graph.exports.get(job.id)}", RunOutcome.COMPLETED, outcome)
        val done = graph.exports.get(job.id)!!
        assertEquals(JobState.COMPLETED, done.state)
        pullable("rescued.mp4", done.outputUri!!)
        // Report what was reused for the evidence artifact.
        File(File(context.filesDir, "e2e").apply { mkdirs() }, "rescue.json").writeText(
            JSONObject(mapOf("reusedSections" to before.size, "verifiedBeforeResume" to failed.verifiedFrames,
                "failureFrame" to failed.failure!!.frame, "attempts" to done.attemptNumber)).toString(),
        )
    }

    private companion object {
        const val REPEATS = 3
    }
}
