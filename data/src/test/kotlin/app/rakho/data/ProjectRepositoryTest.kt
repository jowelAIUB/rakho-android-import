package app.rakho.data

import app.rakho.domain.model.Aspect
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import com.google.common.truth.Truth.assertThat
import androidx.room.execSQL
import androidx.room.useWriterConnection
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ProjectRepositoryTest {
    private val db = inMemoryDb()
    private val repo = ProjectRepository(db, TestClock())

    @After
    fun close() = db.close()

    @Test
    fun `create and commit advance the current revision atomically`(): Unit = runTest {
        val draft = repo.create("p1", "Dhaka Diaries", timelineOf(210, 240))
        assertThat(draft.revision.number).isEqualTo(1)
        val saved = repo.commit("p1", draft.revision.id, timelineOf(210, 240, 270), "add clip") as SaveResult.Saved
        assertThat(saved.number).isEqualTo(2)
        val loaded = repo.load("p1")!!
        assertThat(loaded.revision.id).isEqualTo(saved.revisionId)
        assertThat(loaded.timeline.durationFrames).isEqualTo(720)
        assertThat(loaded.revision.parentRevisionId).isEqualTo(draft.revision.id)
    }

    @Test
    fun `a commit against a stale revision is a conflict and writes nothing`(): Unit = runTest {
        val draft = repo.create("p1", "x", timelineOf(30))
        repo.commit("p1", draft.revision.id, timelineOf(60), "a")
        val stale = repo.commit("p1", draft.revision.id, timelineOf(90), "b")
        assertThat(stale).isInstanceOf(SaveResult.Conflict::class.java)
        assertThat(repo.load("p1")!!.timeline.durationFrames).isEqualTo(60)
        assertThat(repo.observeHistory("p1").first()).hasSize(2)
    }

    @Test
    fun `a failed write reports Failed, never Saved, and leaves the draft intact`(): Unit = runTest {
        val draft = repo.create("p1", "x", timelineOf(30))
        // Make every revision insert fail inside SQLite, as a full disk or I/O error would.
        db.useWriterConnection<Unit> { it.execSQL("CREATE TRIGGER fail BEFORE INSERT ON revisions BEGIN SELECT RAISE(ABORT, 'disk full'); END") }
        val result = repo.commit("p1", draft.revision.id, timelineOf(60), "a")
        assertThat(result).isInstanceOf(SaveResult.Failed::class.java)
        // Nothing was committed: the project still points at the first revision.
        assertThat(repo.load("p1")!!.revision.id).isEqualTo(draft.revision.id)
        assertThat(repo.load("p1")!!.timeline.durationFrames).isEqualTo(30)
    }

    @Test
    fun `restore creates a separate draft and leaves the original unchanged`(): Unit = runTest {
        val draft = repo.create("p1", "Dhaka Diaries", timelineOf(30))
        repo.commit("p1", draft.revision.id, timelineOf(60), "trim")
        val copy = repo.restoreCopy(draft.revision.id, "p2", "Dhaka Diaries (restored)")!!
        assertThat(copy.project.id).isEqualTo("p2")
        assertThat(copy.timeline.durationFrames).isEqualTo(30)
        assertThat(repo.load("p1")!!.timeline.durationFrames).isEqualTo(60)
    }

    @Test
    fun `pruning keeps the current revision and any revision an export references`(): Unit = runTest {
        val first = repo.create("p1", "x", timelineOf(30))
        var current = first.revision.id
        for (i in 2..6) current = (repo.commit("p1", current, timelineOf(30L * i), "edit $i") as SaveResult.Saved).revisionId
        val exports = ExportRepository(db, TestClock())
        val profile = OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16)
        exports.startOrGet("job", "a1", "p1", first.revision.id, profile, 30, rescueEnabled = false)

        val deleted = repo.pruneHistory("p1", keep = 2)
        val remaining = repo.observeHistory("p1").first().map { it.number }
        assertThat(deleted).isEqualTo(3) // revisions 2, 3 and 4
        assertThat(remaining).containsExactly(6, 5, 1).inOrder()
        assertThat(repo.loadRevision(first.revision.id)).isNotNull()
    }

    @Test
    fun `a draft with a resumable export cannot be deleted`(): Unit = runTest {
        val draft = repo.create("p1", "x", timelineOf(30))
        val exports = ExportRepository(db, TestClock())
        exports.startOrGet("job", "a1", "p1", draft.revision.id, OutputProfile.of(Quality.P720, Aspect.SQUARE_1_1), 30, false)
        assertThat(repo.delete("p1")).isFalse()
        exports.apply("job", app.rakho.domain.export.JobEvent.Cancel("a1"))
        assertThat(repo.delete("p1")).isTrue()
        assertThat(repo.load("p1")).isNull()
    }

    @Test
    fun `search escapes wildcards and hides archived drafts by default`(): Unit = runTest {
        repo.create("p1", "Dhaka 100%", timelineOf(30))
        repo.create("p2", "Dhaka Diaries", timelineOf(30))
        repo.create("p3", "Old", timelineOf(30))
        repo.setArchived("p3", true)
        assertThat(repo.observeProjects("100%").first().map { it.id }).containsExactly("p1")
        assertThat(repo.observeProjects("").first().map { it.id }).containsExactly("p1", "p2")
        assertThat(repo.observeProjects("", includeArchived = true).first()).hasSize(3)
    }

    @Test
    fun `timeline json round trips and rejects unknown schemas`() {
        val t = timelineOf(210, 240)
        assertThat(TimelineCodec.decode(1, TimelineCodec.encode(t))).isEqualTo(t)
        val error = runCatching { TimelineCodec.decode(99, "{}") }.exceptionOrNull()
        assertThat(error).isInstanceOf(UnsupportedTimelineSchema::class.java)
    }
}
