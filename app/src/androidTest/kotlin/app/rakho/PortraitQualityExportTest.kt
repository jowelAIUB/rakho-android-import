package app.rakho

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.diagnostics.ExportReports
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.export.RunOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Issue #47: the export sheet's portrait qualities on a device, not just the fixture's 360x640
 * canvas. Android 10's software encoder states its limits for landscape only ([16,1920]x[16,1088]),
 * so there the export is landscape pixels plus a rotation tag; elsewhere upright pixels. Either way
 * the frame verifier checks every frame at the displayed size. A failure prints the job's
 * technical report, which lists every encoder's fit for the size in portrait and landscape.
 */
@RunWith(AndroidJUnit4::class)
class PortraitQualityExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    private fun export(quality: Quality): Unit = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, timeline) = FixtureProject.import(graph, dir)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        val profile = OutputProfile.of(quality, Aspect.PORTRAIT_9_16)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
            revision.toLong(), profile, timeline.durationFrames, rescueEnabled = false).job
        val outcome = graph.coordinator.run(job.id)
        assertEquals("${profile.id} ended as ${graph.exports.get(job.id)}\n${ExportReports.forJob(context, job.id)}",
            RunOutcome.COMPLETED, outcome)
        // tools/ci/emulator_export.sh pulls this for the frame verifier (--profile checks the displayed size).
        val out = java.io.File(java.io.File(context.filesDir, "e2e").apply { mkdirs() }, "portrait-${quality.shortEdge}p.mp4")
        context.contentResolver.openInputStream(android.net.Uri.parse(graph.exports.get(job.id)!!.outputUri))!!
            .use { input -> out.outputStream().use { input.copyTo(it) } }
    }

    // Block bodies: JUnit requires void test methods (an expression body returned the copy's Long).
    @Test
    fun exports720pPortrait() {
        export(Quality.P720)
    }

    @Test
    fun exports1080pPortrait() {
        export(Quality.P1080)
    }
}
