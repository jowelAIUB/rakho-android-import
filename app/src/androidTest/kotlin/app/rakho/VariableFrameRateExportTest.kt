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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Camera-like clips on a device, made by the CI fixture step:
 * - vfr.mp4 (issue #52): a variable frame rate, 289 pictures in 10 s with 11 gaps. Sections hold
 *   fewer pictures than frames.
 * - fps60.mp4 (issue #54): 60 fps. Frames above the project rate are dropped before encoding.
 * Each must export at the exact project length.
 */
@RunWith(AndroidJUnit4::class)
class VariableFrameRateExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun variableFrameRateClipExportsAtTheExactLength(): Unit = runBlocking {
        val (_, samples) = exportSingleClip("vfr.mp4")
        assertTrue("$samples pictures", samples in 280..300)
    }

    /** Issue #54: 60 fps camera footage in a 30 fps project keeps one picture per project frame. */
    @Test
    fun sixtyFpsClipExportsAtTheProjectRate(): Unit = runBlocking {
        val (frames, samples) = exportSingleClip("fps60.mp4")
        assertTrue("$samples pictures for $frames frames", samples in (frames - 2)..frames)
    }

    /**
     * Imports [name] as a one-clip project, exports it at 360x640 and checks the video track lasts
     * exactly the project's length. Returns the project's frame count and the output's picture count.
     */
    private suspend fun exportSingleClip(name: String): Pair<Long, Int> {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val clip = File(dir, name)
        assumeTrue("$name not pushed", clip.isFile)
        val copy = File(File(context.filesDir, "fixture").apply { mkdirs() }, name).also { clip.copyTo(it, overwrite = true) }
        val uri = Uri.fromFile(copy)
        val id = SourceId(name)
        val info = (graph.prober.probe(id, uri) as ProbeResult.Readable).info.copy(contentDigest = graph.prober.digest(uri))
        graph.sources.save(info, uri.toString(), name, "video/mp4", GrantState.PERSISTED)
        val timeline = (TimelineEditor({ info }, IdGenerator { "$name-1" }).addClips(Timeline(), 0, listOf(id)) as EditResult.Applied).timeline
        val draft = graph.projects.create(UUID.randomUUID().toString(), name, timeline)
        val profile = OutputProfile(width = 360, height = 640, videoBitrate = 1_500_000)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
            draft.revision.id, profile, timeline.durationFrames, rescueEnabled = false).job

        val outcome = graph.coordinator.run(job.id)
        val done = graph.exports.get(job.id)!!
        assertEquals("job ended as $done\n${app.rakho.diagnostics.ExportReports.forJob(context, job.id)}", RunOutcome.COMPLETED, outcome)

        val out = File(File(context.filesDir, "e2e").apply { mkdirs() }, "export-$name")
        context.contentResolver.openInputStream(Uri.parse(done.outputUri))!!.use { input -> out.outputStream().use { input.copyTo(it) } }
        val extractor = MediaExtractor().apply { setDataSource(out.path) }
        try {
            val video = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            assertEquals(timeline.rate.startUs(timeline.durationFrames), extractor.getTrackFormat(video).getLong(MediaFormat.KEY_DURATION))
            extractor.selectTrack(video)
            var samples = 0
            while (extractor.sampleTime >= 0) {
                samples++
                extractor.advance()
            }
            return timeline.durationFrames to samples
        } finally {
            extractor.release()
        }
    }
}
