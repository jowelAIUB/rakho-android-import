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
import app.rakho.domain.export.FailureKind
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
 * recognised as HDR. Where the device can decode 10-bit HDR and tone-map on its GPU, it exports as
 * SDR H.264 and CI checks the output with hdr_check.py (8-bit, not tagged HDR, far from the
 * washed-out picture). Where it can't (the CI emulators: API 29 has no Main10 decoder, API 36's
 * software GPU lacks GL_EXT_YUV_target), the export must stop before rendering with HDR_UNSUPPORTED.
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
        val profile = OutputProfile(width = 360, height = 640, videoBitrate = 2_000_000)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
            draft.revision.id, profile, timeline.durationFrames, rescueEnabled = false).job
        val unsupported = graph.capabilities.check(profile, listOf(info)).hdrUnsupported.isNotEmpty()
        val outcome = graph.coordinator.run(job.id)
        val done = graph.exports.get(job.id)!!
        val evidence = File(context.filesDir, "e2e").apply { mkdirs() }
        if (unsupported) {
            // This device can't decode 10-bit HDR or tone-map on its GPU: the export must stop
            // before rendering, with the HDR message, not fail mid-render.
            assertEquals("ended as $done", RunOutcome.FAILED, outcome)
            assertEquals(FailureKind.HDR_UNSUPPORTED, done.failure?.kind)
            assertEquals(0L, done.verifiedFrames)
            File(evidence, "hdr-result.txt").writeText("unsupported\n${ExportReports.forJob(context, job.id)}")
            return@runBlocking
        }
        assertEquals("ended as $done\n${ExportReports.forJob(context, job.id)}", RunOutcome.COMPLETED, outcome)
        // tools/ci/emulator_export.sh pulls these; CI runs hdr_check.py on the export.
        context.contentResolver.openInputStream(Uri.parse(done.outputUri))!!
            .use { input -> File(evidence, "hdr-export.mp4").outputStream().use { input.copyTo(it) } }
        File(evidence, "hdr-result.txt").writeText("converted\n")
    }
}
