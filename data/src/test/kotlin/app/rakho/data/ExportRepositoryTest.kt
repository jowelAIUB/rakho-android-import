package app.rakho.data

import app.rakho.domain.export.JobEvent
import app.rakho.domain.export.JobState
import app.rakho.domain.export.JobUpdate
import app.rakho.domain.export.PublishRecord
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.CommittedSection
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.domain.time.FrameRange
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExportRepositoryTest {
    private val db = inMemoryDb()
    private val clock = TestClock()
    private val exports = ExportRepository(db, clock)
    private val profile = OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16)
    private var revision = 0L

    @Before
    fun setUp() = runTest {
        revision = ProjectRepository(db, clock).create("p1", "Dhaka Diaries", timelineOf(210, 240, 270, 240, 240)).revision.id
    }

    @After
    fun close() = db.close()

    @Test
    fun `duplicate export taps return the same open job`(): Unit = runTest {
        val first = exports.startOrGet("job-1", "a1", "p1", revision, profile, 1200, true)
        val second = exports.startOrGet("job-2", "a9", "p1", revision, profile, 1200, true)
        assertThat(first.created).isTrue()
        assertThat(second.created).isFalse()
        assertThat(second.job.id).isEqualTo("job-1")
        // A different profile is a different job.
        assertThat(exports.startOrGet("job-3", "a1", "p1", revision, OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16), 1200, true).created).isTrue()
    }

    @Test
    fun `events are applied through the reducer and stale attempts are ignored`(): Unit = runTest {
        exports.startOrGet("job", "a1", "p1", revision, profile, 1200, true)
        exports.apply("job", JobEvent.BeginChecks("a1"))
        exports.apply("job", JobEvent.ChecksPassed("a1"))
        exports.apply("job", JobEvent.SectionVerified("a1", 960))
        exports.apply("job", JobEvent.Failed("a1", app.rakho.domain.export.JobFailure(app.rakho.domain.export.FailureKind.DECODE_ERROR, 1020)))
        exports.apply("job", JobEvent.Resume("a1", "a2"))
        val stale = exports.apply("job", JobEvent.SectionVerified("a1", 1080))
        assertThat(stale).isInstanceOf(JobUpdate.Ignored::class.java)
        val job = exports.get("job")!!
        assertThat(job.state).isEqualTo(JobState.CHECKING)
        assertThat(job.attemptId).isEqualTo("a2")
        assertThat(job.verifiedFrames).isEqualTo(960)
    }

    @Test
    fun `section commits from a superseded attempt are refused`(): Unit = runTest {
        exports.startOrGet("job", "a1", "p1", revision, profile, 1200, true)
        val s = CommittedSection(0, FrameRange(0, 120), "d", "sha", 10, "cfg")
        assertThat(exports.commitSection("job", "a1", s, "section-000.mp4")).isTrue()
        exports.apply("job", JobEvent.Cancel("a1"))
        assertThat(exports.commitSection("job", "a0", s.copy(index = 1), "section-001.mp4")).isFalse()
        assertThat(exports.sections("job").keys).containsExactly("section-000.mp4")
    }

    @Test
    fun `only one worker holds a lease until it expires`(): Unit = runTest {
        exports.startOrGet("job", "a1", "p1", revision, profile, 1200, true)
        assertThat(exports.claimLease("job", "a1", "w1", 30_000)).isTrue()
        assertThat(exports.claimLease("job", "a1", "w2", 30_000)).isFalse()
        assertThat(exports.claimLease("job", "a0", "w1", 30_000)).isFalse() // wrong attempt
        clock.now += 60_000
        assertThat(exports.claimLease("job", "a1", "w2", 30_000)).isTrue()
    }

    @Test
    fun `publish record survives a restart`(): Unit = runTest {
        exports.startOrGet("job", "a1", "p1", revision, profile, 1200, true)
        val record = PublishRecord(PublishRecord.Step.PENDING_CREATED, "content://media/7", "abc", 100)
        exports.savePublishRecord("job", record)
        assertThat(ExportRepository(db).publishRecord("job")).isEqualTo(record)
        assertThat(exports.profile("job")).isEqualTo(profile)
    }

    @Test
    fun `unfinished jobs protect their files from cleanup`(): Unit = runTest {
        exports.startOrGet("job-a", "a1", "p1", revision, profile, 1200, true)
        exports.startOrGet("job-b", "a1", "p1", revision, OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16), 1200, true)
        exports.apply("job-b", JobEvent.Cancel("a1"))
        assertThat(exports.protectedJobIds()).containsExactly("job-a")
    }
}
