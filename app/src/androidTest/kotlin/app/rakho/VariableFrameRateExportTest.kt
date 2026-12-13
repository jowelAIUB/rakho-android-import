package app.rakho

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.data.GrantState
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.export.RunOutcome
import app.rakho.media.ProbeResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Issue #52 on a device: a clip recorded at a variable frame rate, as phone cameras do (289
 * pictures in 10 s with 11 gaps; made by tools/ci/emulator_export.sh's fixture step). Sections
 * hold fewer pictures than frames; the export must still complete at the exact project length.
 */
@RunWith(AndroidJUnit4::class)
class VariableFrameRateExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun variableFrameRateClipExportsAtTheExactLength() = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val clip = File(dir, "vfr.mp4")
        assumeTrue("vfr.mp4 not pushed", clip.isFile)
        val copy = File(File(context.filesDir, "fixture").apply { mkdirs() }, "vfr.mp4").also { clip.copyTo(it, overwrite = true) }
        val uri = Uri.fromFile(copy)
        val id = SourceId("vfr")
        val info = (graph.prober.probe(id, uri) as ProbeResult.Readable).info.copy(contentDigest = graph.prober.digest(uri))
        graph.sources.save(info, uri.toString(), "vfr.mp4", "video/mp4", GrantState.PERSISTED)
        val timeline = (TimelineEditor({ info }, IdGenerator { "vfr-1" }).addClips(Timeline(), 0, listOf(id)) as EditResult.Applied).timeline
        val draft = graph.projects.create(UUID.randomUUID().toString(), "Variable frame rate", timeline)
        val profile = OutputProfile(width = 360, height = 640, videoBitrate = 1_500_000)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
            draft.revision.id, profile, timeline.durationFrames, rescueEnabled = false).job

        val outcome = graph.coordinator.run(job.id)
        val done = graph.exports.get(job.id)!!
        assertEquals("job ended as $done\n${app.rakho.diagnostics.ExportReports.forJob(context, job.id)}", RunOutcome.COMPLETED, outcome)

        // The video track lasts exactly the project's length.
        val out = File(File(context.filesDir, "e2e").apply { mkdirs() }, "vfr-export.mp4")
        context.contentResolver.openInputStream(Uri.parse(done.outputUri))!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        val extractor = MediaExtractor().apply { setDataSource(out.path) }
        try {
            val video = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            assertEquals(timeline.rate.startUs(timeline.durationFrames), extractor.getTrackFormat(video).getLong(MediaFormat.KEY_DURATION))
        } finally {
            extractor.release()
        }
    }
}
