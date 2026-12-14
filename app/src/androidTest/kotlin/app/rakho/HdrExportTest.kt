package app.rakho

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.data.GrantState
import app.rakho.diagnostics.ExportReports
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
 * Issue #65: an HLG HDR clip (10-bit HEVC, BT.2020, made by tools/fixture/hdr_check.py in CI) is
 * recognised as HDR and exported as SDR H.264. CI checks the output with hdr_check.py: 8-bit,
 * not tagged HDR, and converted (far from the washed-out picture).
 */
@RunWith(AndroidJUnit4::class)
class HdrExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun hlgClipExportsAsSdr(): Unit = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val name = "hdr-hlg.mp4"
        assumeTrue("$name not pushed", File(dir, name).isFile)
        val copy = File(File(context.filesDir, "fixture").apply { mkdirs() }, name).also { File(dir, name).copyTo(it, overwrite = true) }
        val uri = Uri.fromFile(copy)
        val id = SourceId(name)
        val info = (graph.prober.probe(id, uri) as ProbeResult.Readable).info.copy(contentDigest = graph.prober.digest(uri))
        assertTrue("the prober must recognise HLG as HDR: $info", info.isHdr)
        graph.sources.save(info, uri.toString(), name, "video/mp4", GrantState.PERSISTED)
        val timeline = (TimelineEditor({ info }, IdGenerator { "hdr-1" }).addClips(Timeline(), 0, listOf(id)) as EditResult.Applied).timeline
        val draft = graph.projects.create(UUID.randomUUID().toString(), "HDR", timeline)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
            draft.revision.id, OutputProfile(width = 360, height = 640, videoBitrate = 2_000_000), timeline.durationFrames, rescueEnabled = false).job
        val outcome = graph.coordinator.run(job.id)
        assertEquals("ended as ${graph.exports.get(job.id)}\n${ExportReports.forJob(context, job.id)}", RunOutcome.COMPLETED, outcome)
        // tools/ci/emulator_export.sh pulls this; CI runs hdr_check.py on it.
        context.contentResolver.openInputStream(Uri.parse(graph.exports.get(job.id)!!.outputUri))!!
            .use { input -> File(File(context.filesDir, "e2e").apply { mkdirs() }, "hdr-export.mp4").outputStream().use { input.copyTo(it) } }
    }
}
