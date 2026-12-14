package app.rakho

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.diagnostics.ExportReports
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.time.FrameRange
import app.rakho.export.RunOutcome
import app.rakho.media.CaptionOverlay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.abs

/**
 * Issue #71: a Bangla and mixed-script caption in the exported video is the picture the caption
 * renderer draws, pixel for pixel within encoding loss. The editor preview draws captions with
 * that same renderer (RenderGraph.full), so preview and export match. Shaping errors (broken
 * conjuncts, a fallback font) would move or change the glyph pixels and fail the comparison.
 */
@RunWith(AndroidJUnit4::class)
class CaptionExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun banglaCaptionInTheExportMatchesTheRenderer() {
        runBlocking {
            val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
            val (revision, imported) = FixtureProject.import(graph, dir)
            val project = graph.projects.loadRevision(revision.toLong())!!.first.projectId
            val editor = TimelineEditor({ null }, IdGenerator { "cap" })
            val timeline = (editor.addCaption(imported, FrameRange(30, 120), "ঢাকা ডায়েরি · শুভ সকাল 1080p") as EditResult.Applied).timeline
            val saved = graph.projects.commit(project, revision.toLong(), timeline, "caption")
            val newRevision = (saved as app.rakho.data.SaveResult.Saved).revisionId
            val profile = FixtureProject.profile(dir)
            val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), project,
                newRevision, profile, timeline.durationFrames, rescueEnabled = false).job
            assertEquals(ExportReports.forJob(context, job.id), RunOutcome.COMPLETED, graph.coordinator.run(job.id))
            val out = File(context.filesDir, "caption-export.mp4")
            context.contentResolver.openInputStream(Uri.parse(graph.exports.get(job.id)!!.outputUri))!!.use { i -> out.outputStream().use { i.copyTo(it) } }

            val frame = 60L
            val expected = CaptionOverlay(timeline.captions, profile.width, profile.height, timeline.rate, 0).getBitmap(timeline.rate.startUs(frame))
            val actual = MediaMetadataRetriever().run {
                setDataSource(out.path)
                // Midway through frame 60, so the closest frame is that one.
                val bitmap = getFrameAtTime(timeline.rate.startUs(frame) + 16_000, MediaMetadataRetriever.OPTION_CLOSEST)!!
                release()
                bitmap.copy(Bitmap.Config.ARGB_8888, false)
            }
            assertEquals(profile.width, actual.width)
            var opaque = 0
            var diff = 0L
            for (y in 0 until expected.height) for (x in 0 until expected.width) {
                val e = expected.getPixel(x, y)
                if (Color.alpha(e) < 255) continue
                val a = actual.getPixel(x, y)
                opaque++
                diff += abs(Color.red(e) - Color.red(a)) + abs(Color.green(e) - Color.green(a)) + abs(Color.blue(e) - Color.blue(a))
            }
            assertTrue("the renderer drew no caption", opaque > 500)
            val mean = diff.toDouble() / (opaque * 3)
            assertTrue("caption pixels differ from the renderer by $mean on average", mean < 20.0)
        }
    }
}
