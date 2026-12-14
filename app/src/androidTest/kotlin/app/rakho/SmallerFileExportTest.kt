package app.rakho

import android.content.Context
import android.net.Uri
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
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Issue #87: "Smaller file" exports HEVC at the same width and height, through the real section
 * render, verification and join. The test takes the largest size this device's HEVC encoder
 * accepts: the sheet's 1080p or 720p where it can (phones), otherwise a 288x512 canvas (the
 * emulator's software HEVC encoder may be limited to 512x512). Every section and the joined file
 * are checked by SectionVerifier, which requires the HEVC codec; tools/fixture/verify.py then
 * checks every frame, the codec and the displayed size, and that the file is smaller than the
 * H.264 export at the same size.
 */
@RunWith(AndroidJUnit4::class)
class SmallerFileExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun exportsHevcAtTheSameSize() {
        runBlocking {
            val candidates = listOf(
                "1080p" to OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16, smaller = true),
                "720p" to OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16, smaller = true),
                "288x512" to OutputProfile(width = 288, height = 512, videoMime = OutputProfile.HEVC, videoBitrate = 500_000),
            )
            val (name, hevc) = candidates.firstOrNull { (_, p) -> graph.capabilities.check(p, emptyList()).encoderSupportsProfile }
                .also { assertNotNull("no HEVC encoder takes even 288x512 on this device", it) }!!
            val dir = File(context.filesDir, "e2e").apply { mkdirs() }
            export(hevc, File(dir, "smaller-hevc.mp4"))
            // The H.264 file at the same size and the bitrate it would use, for the size comparison.
            val avc = hevc.copy(videoMime = OutputProfile.AVC, videoBitrate = maxOf(hevc.videoBitrate * 2, 1_000_000))
            export(avc, File(dir, "smaller-avc.mp4"))
            File(dir, "smaller-result.txt").writeText("$name\n${hevc.id} ${hevc.videoBitrate}\n${avc.id} ${avc.videoBitrate}\n")
        }
    }

    private suspend fun export(profile: OutputProfile, out: File) {
        val fixture = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, timeline) = FixtureProject.import(graph, fixture)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
            revision.toLong(), profile, timeline.durationFrames, rescueEnabled = false).job
        val outcome = graph.coordinator.run(job.id)
        assertEquals("${profile.id} ended as ${graph.exports.get(job.id)}\n${ExportReports.forJob(context, job.id)}",
            RunOutcome.COMPLETED, outcome)
        context.contentResolver.openInputStream(Uri.parse(graph.exports.get(job.id)!!.outputUri))!!
            .use { input -> out.outputStream().use { input.copyTo(it) } }
    }
}
