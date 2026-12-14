package app.rakho.domain.export

import kotlinx.serialization.Serializable

/** States from the engineering guide. COMPLETED and CANCELLED are terminal. */
enum class JobState {
    QUEUED, CHECKING, RENDERING, PAUSED, NEEDS_INPUT, ASSEMBLING, PUBLISHING, COMPLETED, FAILED, CANCELLED;

    val isTerminal: Boolean get() = this == COMPLETED || this == CANCELLED

    /** States in which a worker owns the job and holds a lease. */
    val isActive: Boolean get() = this in setOf(CHECKING, RENDERING, ASSEMBLING, PUBLISHING)

    companion object {
        private val allowed: Map<JobState, Set<JobState>> = mapOf(
            QUEUED to setOf(CHECKING, CANCELLED),
            CHECKING to setOf(RENDERING, NEEDS_INPUT, FAILED, CANCELLED),
            RENDERING to setOf(PAUSED, NEEDS_INPUT, ASSEMBLING, FAILED, CANCELLED),
            PAUSED to setOf(CHECKING, CANCELLED),
            NEEDS_INPUT to setOf(CHECKING, CANCELLED),
            ASSEMBLING to setOf(PUBLISHING, PAUSED, FAILED, CANCELLED),
            PUBLISHING to setOf(COMPLETED, FAILED),
            FAILED to setOf(CHECKING, CANCELLED),
            COMPLETED to emptySet(),
            CANCELLED to emptySet(),
        )

        fun canMove(from: JobState, to: JobState): Boolean = to in allowed.getValue(from)
    }
}

/** Failure classes the UI maps to screen 16 remedies. Never carries file names or URIs. */
enum class FailureKind {
    SOURCE_ACCESS_LOST, SOURCE_MISSING, DECODER_UNAVAILABLE, DECODE_ERROR, ENCODER_UNAVAILABLE, ENCODE_ERROR,
    STORAGE_FULL, SERVICE_TIMEOUT, SERVICE_START_DENIED, VERIFICATION_FAILED, ASSEMBLY_UNSAFE, PUBLISH_FAILED,
    PROCESS_DIED, UNKNOWN,
    /** An HDR clip this phone can't decode or tone-map to SDR (issue #65). */
    HDR_UNSUPPORTED,
}

@Serializable
data class JobFailure(
    val kind: FailureKind,
    /** Timeline frame where the failure was observed, when known. */
    val frame: Long? = null,
    /** Sanitized diagnostic code such as a MediaCodec error number. No paths or media names. */
    val code: String? = null,
)

enum class PauseReason { USER, INTERRUPTED, BUDGET_EXHAUSTED, LOW_STORAGE }

enum class InputNeed { RELINK_SOURCE, GRANT_ACCESS, APPROVE_COMPATIBILITY_COPY, FREE_SPACE }

/**
 * Durable state of one export job. [attemptId] fences workers: every event carries the
 * attempt that produced it, and events from superseded attempts are ignored, so a late
 * callback from a killed encoder can never overwrite a newer attempt's progress.
 */
@Serializable
data class ExportJob(
    val id: String,
    val projectId: String,
    val revisionId: Long,
    val profileId: String,
    val rescueEnabled: Boolean,
    val state: JobState = JobState.QUEUED,
    val attemptId: String,
    val attemptNumber: Int = 1,
    val totalFrames: Long,
    val verifiedFrames: Long = 0,
    val failure: JobFailure? = null,
    val pauseReason: PauseReason? = null,
    val inputNeed: InputNeed? = null,
    val approvedCompatibilityCopy: Boolean = false,
    val outputUri: String? = null,
    val outputBytes: Long? = null,
    val updatedAtMs: Long = 0,
)

sealed interface JobEvent {
    val attemptId: String

    data class BeginChecks(override val attemptId: String) : JobEvent
    data class ChecksPassed(override val attemptId: String) : JobEvent
    data class NeedInput(override val attemptId: String, val need: InputNeed, val failure: JobFailure? = null) : JobEvent
    data class SectionVerified(override val attemptId: String, val verifiedFrames: Long) : JobEvent
    data class VideoComplete(override val attemptId: String) : JobEvent
    data class Paused(override val attemptId: String, val reason: PauseReason) : JobEvent
    data class Assembled(override val attemptId: String) : JobEvent
    data class Published(override val attemptId: String, val uri: String, val bytes: Long) : JobEvent
    data class Failed(override val attemptId: String, val failure: JobFailure) : JobEvent

    /** User actions. They start a new attempt where work resumes, so old workers are fenced off. */
    data class Resume(override val attemptId: String, val newAttemptId: String, val approveCopy: Boolean = false) : JobEvent
    data class Cancel(override val attemptId: String) : JobEvent
}

sealed interface JobUpdate {
    data class Accepted(val job: ExportJob) : JobUpdate
    data class Ignored(val reason: String) : JobUpdate
}

/** Applies events to a job, enforcing the transition table and attempt fencing. */
object JobReducer {
    fun apply(job: ExportJob, event: JobEvent, nowMs: Long): JobUpdate {
        if (event.attemptId != job.attemptId) return ignored("stale attempt ${event.attemptId}")
        if (job.state.isTerminal) return ignored("job is ${job.state}")
        return when (event) {
            is JobEvent.BeginChecks -> move(job, JobState.CHECKING, nowMs) { it.copy(failure = null, pauseReason = null, inputNeed = null) }
            is JobEvent.ChecksPassed -> move(job, JobState.RENDERING, nowMs)
            is JobEvent.NeedInput -> move(job, JobState.NEEDS_INPUT, nowMs) { it.copy(inputNeed = event.need, failure = event.failure) }
            is JobEvent.SectionVerified -> when {
                job.state != JobState.RENDERING -> ignored("progress outside rendering")
                event.verifiedFrames < job.verifiedFrames -> ignored("progress cannot go backwards")
                event.verifiedFrames > job.totalFrames -> ignored("progress beyond the timeline")
                else -> JobUpdate.Accepted(job.copy(verifiedFrames = event.verifiedFrames, updatedAtMs = nowMs))
            }
            is JobEvent.VideoComplete -> move(job, JobState.ASSEMBLING, nowMs)
            is JobEvent.Paused -> move(job, JobState.PAUSED, nowMs) { it.copy(pauseReason = event.reason) }
            is JobEvent.Assembled -> move(job, JobState.PUBLISHING, nowMs)
            is JobEvent.Published -> move(job, JobState.COMPLETED, nowMs) {
                it.copy(outputUri = event.uri, outputBytes = event.bytes, verifiedFrames = it.totalFrames)
            }
            is JobEvent.Failed -> move(job, JobState.FAILED, nowMs) { it.copy(failure = event.failure) }
            is JobEvent.Resume -> {
                if (job.state !in setOf(JobState.PAUSED, JobState.NEEDS_INPUT, JobState.FAILED)) {
                    ignored("nothing to resume in ${job.state}")
                } else {
                    move(job, JobState.CHECKING, nowMs) {
                        it.copy(
                            attemptId = event.newAttemptId,
                            attemptNumber = it.attemptNumber + 1,
                            failure = null, pauseReason = null, inputNeed = null,
                            approvedCompatibilityCopy = it.approvedCompatibilityCopy || event.approveCopy,
                        )
                    }
                }
            }
            // Cancel and publish are serialized: once publishing starts the file may already be visible.
            is JobEvent.Cancel -> if (job.state == JobState.PUBLISHING) ignored("publishing cannot be cancelled")
            else move(job, JobState.CANCELLED, nowMs)
        }
    }

    private inline fun move(job: ExportJob, to: JobState, nowMs: Long, change: (ExportJob) -> ExportJob = { it }): JobUpdate =
        if (!JobState.canMove(job.state, to)) ignored("${job.state} → $to is not allowed")
        else JobUpdate.Accepted(change(job).copy(state = to, updatedAtMs = nowMs))

    private fun ignored(reason: String) = JobUpdate.Ignored(reason)
}

/** Exclusive ownership of a job by one worker. Pure policy; persistence lives in the app. */
@Serializable
data class JobLease(val jobId: String, val attemptId: String, val owner: String, val expiresAtMs: Long)

object LeasePolicy {
    const val DURATION_MS = 30_000L

    fun canClaim(current: JobLease?, owner: String, nowMs: Long): Boolean =
        current == null || current.owner == owner || current.expiresAtMs <= nowMs

    /** After process death a non-terminal active job with an expired lease must be reconciled before resume. */
    fun needsReconciliation(job: ExportJob, lease: JobLease?, nowMs: Long): Boolean =
        job.state.isActive && (lease == null || lease.expiresAtMs <= nowMs)
}
