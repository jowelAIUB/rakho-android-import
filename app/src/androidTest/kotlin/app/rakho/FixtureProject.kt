package app.rakho

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.data.GrantState
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.media.ProbeResult
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.InputStream
import java.util.UUID

/** The Dhaka Diaries fixture pushed by tools/ci/emulator_export.sh, imported as a real project. */
object FixtureProject {
    /**
     * Copies the pushed fixture into app storage through the instrumentation's shell identity:
     * apps may not read /data/local/tmp directly under SELinux, but the shell can. Skips the
     * test when no fixture was pushed.
     */
    fun dir(context: Context, args: Bundle): File {
        val remote = args.getString("fixtureDir") ?: "/data/local/tmp/rakho-fixture"
        val local = File(context.filesDir, "fixture-src").apply { deleteRecursively(); mkdirs() }
        val listing = shell("ls $remote").lines().map { it.trim() }.filter { it.isNotEmpty() }
        assumeTrue("fixture not pushed to $remote", "project.json" in listing)
        for (name in listing) File(local, name).outputStream().use { out -> shellStream("cat $remote/$name").use { it.copyTo(out) } }
        return local
    }

    /** Imports every clip of the fixture as a source and creates a project; returns its revision id and timeline. */
    fun import(graph: AppGraph, dir: File): Pair<String, Timeline> = runBlocking {
        val project = JSONObject(File(dir, "project.json").readText())
        val local = File(graph.appContext.filesDir, "fixture").apply { mkdirs() }
        val ids = mutableListOf<SourceId>()
        val clips = project.getJSONArray("clips")
        val infos = mutableMapOf<SourceId, SourceInfo>()
        for (i in 0 until clips.length()) {
            val name = clips.getJSONObject(i).getString("file")
            val copy = File(local, name).also { File(dir, name).copyTo(it, overwrite = true) }
            val id = SourceId("fixture-$i")
            val probe = graph.prober.probe(id, Uri.fromFile(copy)) as ProbeResult.Readable
            val info = probe.info.copy(contentDigest = graph.prober.digest(Uri.fromFile(copy)))
            graph.sources.save(info, Uri.fromFile(copy).toString(), name, "video/mp4", GrantState.PERSISTED)
            infos[id] = info
            ids += id
        }
        var n = 0
        val editor = TimelineEditor({ infos[it] }, IdGenerator { "e2e-${++n}" })
        val timeline = (editor.addClips(Timeline(), 0, ids) as EditResult.Applied).timeline
        val projectId = UUID.randomUUID().toString()
        val draft = graph.projects.create(projectId, "Dhaka Diaries e2e", timeline)
        draft.revision.id.toString() to timeline
    }

    /** The fixture's own canvas: the output size every emulator export test renders. */
    fun profile(dir: File): OutputProfile {
        val canvas = JSONObject(File(dir, "project.json").readText()).getJSONObject("canvas")
        val w = canvas.getInt("width")
        val h = canvas.getInt("height")
        return OutputProfile(width = w, height = h, videoBitrate = (w.toLong() * h * 6).toInt().coerceAtLeast(1_000_000))
    }

    private fun shellStream(command: String): InputStream =
        ParcelFileDescriptor.AutoCloseInputStream(InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command))

    private fun shell(command: String): String = shellStream(command).bufferedReader().readText()
}
