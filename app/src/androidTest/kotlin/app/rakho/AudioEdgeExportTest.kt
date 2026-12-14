package app.rakho

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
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
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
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
 * Issue #66: the fixture's five clips with their audio re-encoded the way phones and messengers
 * deliver it (made by the CI fixture step):
 *   audio-1 mono 44.1 kHz, audio-2 5.1 48 kHz, audio-3 no audio track, audio-4 stereo 44.1 kHz,
 *   audio-5 unchanged.
 * The export keeps the fixture's flashes and clicks, so CI verifies it with verify.py: every frame,
 * a click within one frame of every flash at every join, and silence where clip 3 plays (15-24 s).
 */
@RunWith(AndroidJUnit4::class)
class AudioEdgeExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    private suspend fun import(names: List<String>): Pair<List<SourceId>, Map<SourceId, SourceInfo>> {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        assumeTrue("audio edge clips not pushed", File(dir, names.first()).isFile)
        val local = File(context.filesDir, "fixture").apply { mkdirs() }
        val infos = linkedMapOf<SourceId, SourceInfo>()
        for (name in names) {
            val copy = File(local, name).also { File(dir, name).copyTo(it, overwrite = true) }
            val uri = Uri.fromFile(copy)
            val id = SourceId(name)
            val info = (graph.prober.probe(id, uri) as ProbeResult.Readable).info.copy(contentDigest = graph.prober.digest(uri))
            graph.sources.save(info, uri.toString(), name, "video/mp4", GrantState.PERSISTED)
            infos[id] = info
        }
        return infos.keys.toList() to infos
    }

    private suspend fun export(timeline: Timeline, name: String): File {
        val draft = graph.projects.create(UUID.randomUUID().toString(), name, timeline)
        val profile = FixtureProject.profile(FixtureProject.dir(context, InstrumentationRegistry.getArguments()))
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), draft.project.id,
            draft.revision.id, profile, timeline.durationFrames, rescueEnabled = false).job
        val outcome = graph.coordinator.run(job.id)
        assertEquals("$name ended as ${graph.exports.get(job.id)}\n${ExportReports.forJob(context, job.id)}", RunOutcome.COMPLETED, outcome)
        val out = File(File(context.filesDir, "e2e").apply { mkdirs() }, name)
        context.contentResolver.openInputStream(Uri.parse(graph.exports.get(job.id)!!.outputUri))!!
            .use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    @Test
    fun fiveAudioFormatsExportInSync() = runBlocking {
        val (ids, infos) = import((1..5).map { "audio-$it.mp4" })
        assertEquals("clip 3 has no audio track", false, infos.getValue(ids[2]).hasAudio)
        val timeline = (TimelineEditor({ infos[it] }, IdGenerator { UUID.randomUUID().toString() })
            .addClips(Timeline(), 0, ids) as EditResult.Applied).timeline
        // tools/ci/emulator_export.sh pulls this; CI runs verify.py --silent 15:24 on it.
        export(timeline, "audio-edges.mp4")
        Unit
    }

    @Test
    fun aVeryShortClipBetweenTwoOthersExportsAtTheExactLength() = runBlocking {
        val (ids, infos) = import(listOf("audio-1.mp4", "audio-2.mp4", "audio-5.mp4"))
        val editor = TimelineEditor({ infos[it] }, IdGenerator { UUID.randomUUID().toString() })
        var timeline = (editor.addClips(Timeline(), 0, ids) as EditResult.Applied).timeline
        // A tenth of a second: 3 frames from the middle clip.
        timeline = (editor.trim(timeline, timeline.clips[1].id, 1_000_000, 3) as EditResult.Applied).timeline
        val out = export(timeline, "audio-short.mp4")
        val extractor = MediaExtractor().apply { setDataSource(out.path) }
        try {
            val video = (0 until extractor.trackCount).first { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("video/") }
            assertEquals(timeline.rate.startUs(timeline.durationFrames), extractor.getTrackFormat(video).getLong(MediaFormat.KEY_DURATION))
        } finally {
            extractor.release()
        }
    }
}
