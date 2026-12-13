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
 * Issue #47: the export sheet's portrait qualities on a device, not just the fixture's
 * 360x640 canvas. A failure prints the job's technical report, which lists every encoder's
 * fit for the exact size in portrait and landscape.
 */
@RunWith(AndroidJUnit4::class)
class PortraitQualityExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    private fun export(quality: Quality) = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, timeline) = FixtureProject.import(graph, dir)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        val profile = OutputProfile.of(quality, Aspect.PORTRAIT_9_16)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
            revision.toLong(), profile, timeline.durationFrames, rescueEnabled = false).job
        val outcome = graph.coordinator.run(job.id)
        assertEquals("${profile.id} ended as ${graph.exports.get(job.id)}\n${ExportReports.forJob(context, job.id)}",
            RunOutcome.COMPLETED, outcome)
    }

    @Test
    fun exports720pPortrait() = export(Quality.P720)

    @Test
    fun exports1080pPortrait() = export(Quality.P1080)
}
