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
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Fit
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.export.RunOutcome
import app.rakho.media.ProbeResult
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/**
 * Issue #68: every source orientation and shape into every canvas, through the real export.
 * Sources (made by tools/fixture/orientation.py in CI) show red, green, blue and yellow quadrants
 * as displayed; rotated ones store turned pixels plus a rotation tag, as phone cameras do. Each
 * export is written with a manifest that CI checks with orientation.py: colours in the right
 * places for the canvas and fit, black bars only where "fit" leaves them.
 */
@RunWith(AndroidJUnit4::class)
class OrientationMatrixExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    /** File name in the fixture dir, and the size it displays at. */
    private data class Source(val file: String, val display: String)

    private val sources = listOf(
        Source("orient-640x360-r0.mp4", "640x360"),   // landscape 16:9
        Source("orient-480x360-r0.mp4", "480x360"),   // 4:3
        Source("orient-360x360-r0.mp4", "360x360"),   // square
        Source("orient-360x640-r0.mp4", "360x640"),   // portrait, upright pixels
        Source("orient-360x640-r90.mp4", "360x640"),  // phone portrait: landscape pixels + 90° tag
        Source("orient-360x640-r270.mp4", "360x640"), // phone portrait held the other way
        Source("orient-640x360-r180.mp4", "640x360"), // landscape recorded upside down
    )

    private val canvases = listOf(
        Canvas(Aspect.PORTRAIT_9_16, Fit.FILL) to (360 to 640),
        Canvas(Aspect.PORTRAIT_9_16, Fit.FIT) to (360 to 640),
        Canvas(Aspect.SQUARE_1_1, Fit.FILL) to (360 to 360),
        Canvas(Aspect.LANDSCAPE_16_9, Fit.FIT) to (640 to 360),
    )

    @Test
    fun everySourceIntoEveryCanvas(): Unit = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        assumeTrue("orientation sources not pushed", File(dir, sources.first().file).isFile)
        val outDir = File(context.filesDir, "e2e").apply { mkdirs() }
        val manifest = JSONArray()
        val failed = mutableListOf<String>()
        for (source in sources) {
            val copy = File(File(context.filesDir, "fixture").apply { mkdirs() }, source.file)
            File(dir, source.file).copyTo(copy, overwrite = true)
            val uri = Uri.fromFile(copy)
            val id = SourceId(source.file)
            val info = (graph.prober.probe(id, uri) as ProbeResult.Readable).info.copy(contentDigest = graph.prober.digest(uri))
            graph.sources.save(info, uri.toString(), source.file, "video/mp4", GrantState.PERSISTED)
            for ((canvas, size) in canvases) {
                val name = "orient-${source.file.removePrefix("orient-").removeSuffix(".mp4")}-" +
                    "${canvas.aspect.widthRatio}x${canvas.aspect.heightRatio}-${canvas.fit.name.lowercase()}.mp4"
                val timeline = (TimelineEditor({ info }, IdGenerator { UUID.randomUUID().toString() })
                    .addClips(Timeline(canvas = canvas), 0, listOf(id)) as EditResult.Applied).timeline
                val draft = graph.projects.create(UUID.randomUUID().toString(), name, timeline)
                val profile = OutputProfile(width = size.first, height = size.second, videoBitrate = 2_000_000)
                val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
                    draft.revision.id, profile, timeline.durationFrames, rescueEnabled = false).job
                if (graph.coordinator.run(job.id) != RunOutcome.COMPLETED) {
                    failed += "$name: ${graph.exports.get(job.id)?.failure}\n${ExportReports.forJob(context, job.id)}"
                    continue
                }
                context.contentResolver.openInputStream(Uri.parse(graph.exports.get(job.id)!!.outputUri))!!
                    .use { input -> File(outDir, name).outputStream().use { input.copyTo(it) } }
                manifest.put(JSONObject().put("file", name).put("source", source.display).put("fit", canvas.fit.name.lowercase()))
            }
        }
        // tools/ci/emulator_export.sh pulls the manifest and every file it names; CI checks them.
        File(outDir, "orientation.json").writeText(manifest.toString(2))
        assertTrue("exports failed:\n${failed.joinToString("\n")}", failed.isEmpty())
    }
}
