package app.rakho

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.diagnostics.ExportReports
import app.rakho.domain.export.QualityChoice
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.export.RunOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Issue #87: "Smaller file" exports HEVC at the same width and height, through the real section
 * render, verification and join. The test takes the largest size this device's HEVC encoder
 * accepts: the sheet's 1080p or 720p where it can (phones), otherwise a 288x512 canvas (the
 * emulator's software HEVC encoder may be limited to 512x512). A device with no HEVC encoder at
 * all (the Android 10 emulator) must have the sheet's switch disabled for every quality, and writes
 * "unsupported" so CI skips the file checks there. Every section and the joined file
 * are checked by SectionVerifier, which requires the HEVC codec; tools/fixture/verify.py then
 * checks every frame, the codec and the displayed size, and that the HEVC video stays within its
 * requested (half) bitrate. The H.264 export at the same size is checked too and its bitrate reported.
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
            val dir = File(context.filesDir, "e2e").apply { mkdirs() }
            val chosen = candidates.firstOrNull { (_, p) -> graph.capabilities.check(p, emptyList()).encoderSupportsProfile }
            if (chosen == null) {
                val supported = Quality.entries.associateWith { true }
                val smaller = Quality.entries.associateWith { q ->
                    graph.capabilities.check(OutputProfile.of(q, Aspect.PORTRAIT_9_16, smaller = true), emptyList()).encoderSupportsProfile
                }
                assertTrue("the sheet must not offer Smaller file without an HEVC encoder",
                    QualityChoice.of(supported, 1080, smaller).first.none { it.smallerSupported })
                File(dir, "smaller-result.txt").writeText("unsupported\n")
                return@runBlocking
            }
            val (name, hevc) = chosen
            export(hevc, File(dir, "smaller-hevc.mp4"))
            // The H.264 file at the same size and the bitrate it would use, reported beside it.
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
