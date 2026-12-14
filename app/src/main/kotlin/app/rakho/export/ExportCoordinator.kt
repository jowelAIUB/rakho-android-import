package app.rakho.export

import androidx.core.net.toUri
import android.content.Context
import android.net.Uri
import android.os.StatFs
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.TextureOverlay
import app.rakho.data.ExportRepository
import app.rakho.data.GrantState
import app.rakho.data.ProjectRepository
import app.rakho.data.SourceRepository
import app.rakho.domain.export.ExportJob
import app.rakho.domain.export.FailureKind
import app.rakho.domain.export.InputNeed
import app.rakho.domain.export.JobEvent
import app.rakho.domain.export.JobFailure
import app.rakho.domain.export.JobState
import app.rakho.domain.export.LeasePolicy
import app.rakho.domain.export.PauseReason
import app.rakho.domain.export.Preflight
import app.rakho.domain.export.PreflightInputs
import app.rakho.domain.export.PublishRecord
import app.rakho.domain.export.StorageEstimate
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.Assembly
import app.rakho.domain.render.AssemblyCheck
import app.rakho.domain.render.FileCheck
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.PlanResult
import app.rakho.domain.render.RenderPlan
import app.rakho.domain.render.RenderPlanner
import app.rakho.domain.render.SectionReuse
import app.rakho.diagnostics.CrashReports
import app.rakho.diagnostics.ExportReports
import app.rakho.hooks.BuildHooks
import app.rakho.media.Capabilities
import app.rakho.media.FrameWatch
import app.rakho.media.GalleryPublisher
import app.rakho.media.MediaRenderer
import app.rakho.media.Mp4Assembler
import app.rakho.media.ProbeResult
import app.rakho.media.RenderException
import app.rakho.media.RenderGraph
import app.rakho.media.SectionCheck
import app.rakho.media.SectionFile
import app.rakho.media.SectionStore
import app.rakho.media.SectionVerifier
import app.rakho.media.SubtitlePublisher
import app.rakho.domain.export.Subtitles
import app.rakho.media.SourceProber
import com.google.common.collect.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

/** How a run ended, for the caller (service or in-app runner). */
enum class RunOutcome { COMPLETED, PAUSED, NEEDS_INPUT, FAILED, CANCELLED, NOT_OWNER }

/**
 * Runs one export job to completion or to a durable stop. It owns the job only while it
 * holds the lease for the job's current attempt; every state change goes through the
 * reducer, so a resumed attempt fences off anything still running from an older one.
 *
 * Flow: preflight → plan → reconcile verified sections → render missing single-clip sections
 * (each verified and committed before it counts) → render the continuous audio mix → assemble →
 * verify → publish exactly once. With rescue disabled, sections from a failed attempt are
 * discarded, so a retry starts from the beginning. If sections cannot be joined safely, the
 * whole timeline is rendered in one pass instead.
 */
@OptIn(UnstableApi::class)
class ExportCoordinator(
    private val context: Context,
    private val projects: ProjectRepository,
    private val sources: SourceRepository,
    private val exports: ExportRepository,
    private val store: SectionStore,
    private val renderer: MediaRenderer,
    private val prober: SourceProber,
    private val publisher: GalleryPublisher,
    private val capabilities: Capabilities = Capabilities(),
    private val planner: RenderPlanner = RenderPlanner(RENDERER_VERSION),
    private val subtitles: SubtitlePublisher = SubtitlePublisher(context.contentResolver),
) {
    private val owner = "worker-" + UUID.randomUUID()

    suspend fun run(jobId: String): RunOutcome {
        val initial = exports.get(jobId) ?: return RunOutcome.NOT_OWNER
        if (initial.state.isTerminal) return if (initial.state == JobState.COMPLETED) RunOutcome.COMPLETED else RunOutcome.CANCELLED
        // Stopped jobs continue only through resume(), which starts a new attempt.
        when (initial.state) {
            JobState.PAUSED -> return RunOutcome.PAUSED
            JobState.NEEDS_INPUT -> return RunOutcome.NEEDS_INPUT
            JobState.FAILED -> return RunOutcome.FAILED
            else -> Unit
        }
        val attempt = initial.attemptId
        if (!exports.claimLease(jobId, attempt, owner, LeasePolicy.DURATION_MS)) return RunOutcome.NOT_OWNER
        return try {
            coroutineScope {
                val heartbeat = launch {
                    while (isActive) {
                        delay(LeasePolicy.DURATION_MS / 3)
                        exports.claimLease(jobId, attempt, owner, LeasePolicy.DURATION_MS)
                    }
                }
                try {
                    execute(jobId, attempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // An unexpected error stops this export; it must never take the app down.
                    CrashReports.record(context, e, "export")
                    val top = e.stackTrace.firstOrNull { it.className.startsWith("app.rakho") }
                    fail(jobId, attempt, JobFailure(FailureKind.UNKNOWN,
                        code = "${e.javaClass.simpleName} at ${top?.className?.substringAfterLast('.')}.${top?.methodName}".take(120)),
                        ExportReports.Context("export"), e)
                } finally {
                    heartbeat.cancel()
                }
            }
        } finally {
            exports.releaseLease(jobId, owner)
        }
    }

    private suspend fun execute(jobId: String, attempt: String): RunOutcome {
        var job = exports.get(jobId)!!
        if (job.state == JobState.QUEUED) job = event(jobId, JobEvent.BeginChecks(attempt)) ?: return RunOutcome.NOT_OWNER
        val profile = exports.profile(jobId)!!
        val (_, timeline) = projects.loadRevision(job.revisionId) ?: return fail(jobId, attempt, JobFailure(FailureKind.SOURCE_MISSING))

        // Already assembled and partly published before a restart: finish publishing only.
        if (job.state == JobState.PUBLISHING) return publish(jobId, attempt, File(store.jobDir(jobId), OUTPUT))

        // ---- Checks -------------------------------------------------------------------
        val ids = timeline.sourceIds
        val infos = sources.infos(ids).toMutableMap()
        // Measured by this run's probe: frame rate is not stored, so it always describes the file as it is now.
        val frameRates = mutableMapOf<SourceId, Float?>()
        val uris = sources.entities(ids).associate { SourceId(it.id) to it.uri.toUri() }.toMutableMap()
        for (id in ids) {
            val uri = uris[id] ?: return needInput(jobId, attempt, InputNeed.RELINK_SOURCE)
            when (val probe = prober.probe(id, uri)) {
                ProbeResult.Missing -> { sources.setGrant(id, GrantState.MISSING); return needInput(jobId, attempt, InputNeed.RELINK_SOURCE) }
                ProbeResult.Unavailable -> { sources.setGrant(id, GrantState.UNAVAILABLE_OFFLINE); return needInput(jobId, attempt, InputNeed.GRANT_ACCESS) }
                is ProbeResult.Unsupported -> return fail(jobId, attempt, JobFailure(FailureKind.DECODER_UNAVAILABLE, code = probe.reason))
                is ProbeResult.Readable -> {
                    frameRates[id] = probe.info.frameRate
                    if (infos[id]?.contentDigest == null) {
                        // Identity must be verified before any section that reads this source can be reused.
                        val digest = prober.digest(uri) ?: return needInput(jobId, attempt, InputNeed.GRANT_ACCESS)
                        sources.setDigest(id, digest)
                        infos[id] = (infos[id] ?: probe.info).copy(contentDigest = digest)
                    }
                }
            }
        }
        val codecs = capabilities.check(profile, infos.values)
        val report = ExportReports.Context("checks", profile, codecs.encoderName, infos.values)
        if (!codecs.encoderSupportsProfile) return fail(jobId, attempt, JobFailure(FailureKind.ENCODER_UNAVAILABLE, code = profile.id), report)
        // Before the decoder check: a compatibility copy needs the same HDR decode and tone mapping.
        codecs.hdrUnsupported.firstOrNull()?.let { s ->
            return fail(jobId, attempt, JobFailure(FailureKind.HDR_UNSUPPORTED, frame = firstFrameOf(timeline, s.id), code = s.videoMime), report)
        }
        if (codecs.undecodable.isNotEmpty()) {
            if (!job.approvedCompatibilityCopy) return needInput(jobId, attempt, InputNeed.APPROVE_COMPATIBILITY_COPY,
                JobFailure(FailureKind.DECODER_UNAVAILABLE, frame = firstFrameOf(timeline, codecs.undecodable.first().id)))
            for (s in codecs.undecodable) {
                val copy = File(store.jobDir(jobId), "compat-${s.id.value}.mp4")
                if (!copy.isFile) {
                    val tmp = File(copy.path + ".part")
                    try {
                        renderer.renderFull(RenderGraph({ uris.getValue(it) }, { infos.getValue(it).durationUs }, isHdr = { infos[it]?.isHdr == true }).compatibilityCopy(s.id, profile), profile, tmp)
                    } catch (e: RenderException) {
                        tmp.delete()
                        return fail(jobId, attempt, JobFailure(FailureKind.DECODER_UNAVAILABLE, code = e.code.toString()),
                            report.copy(where = "compatibility copy"), e)
                    }
                    tmp.renameTo(copy)
                }
                uris[s.id] = Uri.fromFile(copy)
                // The copy is SDR H.264: it must not be tone-mapped again (issue #65).
                infos[s.id] = s.copy(videoMime = profile.videoMime, isHdr = false, contentDigest = SectionVerifier.sha256(copy))
            }
        }
        val plan = when (val p = planner.plan(timeline, infos, profile)) {
            is PlanResult.Ready -> p.plan
            is PlanResult.Blocked -> return needInput(jobId, attempt, InputNeed.RELINK_SOURCE)
        }
        val reuse = reconcileSections(jobId, plan, job.rescueEnabled)
        val estimate = StorageEstimate.of(profile, plan.totalFrames, reuse)
        val preflight = Preflight.evaluate(PreflightInputs(0, 0, freeBytes(), estimate, codecs.undecodable.isEmpty() || job.approvedCompatibilityCopy, true, null))
        if (!preflight.canStart) return needInput(jobId, attempt, InputNeed.FREE_SPACE, JobFailure(FailureKind.STORAGE_FULL))
        if (job.state == JobState.CHECKING) event(jobId, JobEvent.ChecksPassed(attempt)) ?: return RunOutcome.NOT_OWNER
        event(jobId, JobEvent.SectionVerified(attempt, reuse))

        // ---- Video ----------------------------------------------------------------------
        val graph = RenderGraph({ uris.getValue(it) }, { infos.getValue(it).durationUs }, frameRates = { frameRates[it] },
            isHdr = { infos[it]?.isHdr == true },
            hasAudio = { infos[it]?.hasAudio != false })
        val output = File(store.jobDir(jobId), OUTPUT)
        // Every export renders single-clip sections and joins them by remuxing. Emulator runs showed
        // Media3 occasionally showing a stale picture where two clips meet inside one composition,
        // with frame counts and timestamps intact, so it cannot be detected on a phone. Rescue only
        // decides whether verified sections survive a failure (see reconcileSections).
        var verified = reuse
        val committed = exports.sections(jobId).values.map { it.index }.toSet()
        for (section in plan.sections) {
            coroutineContext.ensureActive()
            if (section.index in committed) continue
            val watch = BuildHooks.frameWatch(timeline.rate, section.range.start)
            val part = store.partFile(jobId, section.index)
            try {
                renderer.renderSection(graph.section(timeline, section, profile, listOf(watchEffect(watch))), profile,
                    section.range.length.toFloat() * timeline.rate.denominator / timeline.rate.numerator, part,
                    encodeRotated = codecs.encodeRotated)
            } catch (e: RenderException) {
                part.delete()
                return fail(jobId, attempt, JobFailure(kindOf(e), frame = watch.lastFrame?.plus(1) ?: section.range.start, code = e.code.toString()),
                    report.copy(where = "section ${section.index + 1} of ${plan.sections.size}, frames ${section.range.start} to ${section.range.end - 1}"), e)
            }
            when (val r = store.commit(jobId, section, profile)) {
                // The reason holds only counts and formats (no paths or names), so it is safe to keep.
                is SectionStore.CommitResult.Rejected -> return fail(jobId, attempt,
                    JobFailure(FailureKind.VERIFICATION_FAILED, frame = section.range.start, code = "section ${section.index}: ${r.reason}".take(120)), report)
                is SectionStore.CommitResult.Committed -> {
                    if (!exports.commitSection(jobId, attempt, r.section, r.fileName)) return RunOutcome.NOT_OWNER
                    verified += section.range.length
                    event(jobId, JobEvent.SectionVerified(attempt, verified)) ?: return RunOutcome.NOT_OWNER
                }
            }
        }
        event(jobId, JobEvent.VideoComplete(attempt)) ?: return RunOutcome.NOT_OWNER
        val sections = exports.sections(jobId)
        when (val check = Assembly.check(plan, sections.values.toList())) {
            AssemblyCheck.Ready -> {
                val mix = File(store.jobDir(jobId), "mix.m4a")
                try {
                    renderer.renderAudio(graph.audio(timeline), profile, mix)
                } catch (e: RenderException) {
                    return fail(jobId, attempt, JobFailure(kindOf(e), code = "audio-${e.code}"), report.copy(where = "audio mix"), e)
                }
                val files = sections.entries.sortedBy { it.value.index }.map { (name, s) -> SectionFile(store.file(jobId, name), s.range.start, s.range.length) }
                try {
                    Mp4Assembler(context).assemble(files, mix, timeline.rate, plan.totalFrames, output)
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    return fail(jobId, attempt, JobFailure(FailureKind.ASSEMBLY_UNSAFE, code = e.javaClass.simpleName), report.copy(where = "assembly"), e)
                }
            }
            is AssemblyCheck.Incomplete -> return fail(jobId, attempt, JobFailure(FailureKind.ASSEMBLY_UNSAFE, code = "incomplete"))
            // Sections cannot be joined safely (e.g. the encoder changed its parameter sets):
            // fall back to one pass over the whole timeline.
            is AssemblyCheck.FullRenderRequired -> {
                val watch = BuildHooks.frameWatch(timeline.rate, 0)
                try {
                    renderer.renderFull(graph.full(timeline, profile, listOf(watchEffect(watch)), forExport = true), profile, output,
                        encodeRotated = codecs.encodeRotated)
                } catch (e: RenderException) {
                    return fail(jobId, attempt, JobFailure(kindOf(e), frame = watch.lastFrame, code = e.code.toString()))
                }
            }
        }

        // ---- Verify and publish -------------------------------------------------------------
        val outputCheck = SectionVerifier(context).check(output, plan.totalFrames, profile)
        if (outputCheck is SectionCheck.Invalid) {
            output.delete()
            return fail(jobId, attempt, JobFailure(FailureKind.VERIFICATION_FAILED, code = "output: ${outputCheck.reason}".take(120)))
        }
        event(jobId, JobEvent.Assembled(attempt)) ?: return RunOutcome.NOT_OWNER
        return publish(jobId, attempt, output)
    }

    private suspend fun publish(jobId: String, attempt: String, output: File): RunOutcome {
        if (!output.isFile) return fail(jobId, attempt, JobFailure(FailureKind.PUBLISH_FAILED, code = "missing-output"))
        val record = exports.publishRecord(jobId)
            ?.takeIf { it.expectedBytes == output.length() }
            ?: PublishRecord(expectedSha256 = SectionVerifier.sha256(output), expectedBytes = output.length())
        val uri = try {
            publisher.publish(output, "Rakho-${jobId.take(8)}.mp4", record) { exports.savePublishRecord(jobId, it) }
        } catch (e: GalleryPublisher.PublishFailed) {
            return fail(jobId, attempt, JobFailure(FailureKind.PUBLISH_FAILED))
        }
        event(jobId, JobEvent.Published(attempt, uri.toString(), output.length())) ?: return RunOutcome.NOT_OWNER
        saveSubtitles(jobId)
        // The gallery copy is verified; private working files are no longer needed.
        store.cleanup(exports.protectedJobIds())
        return RunOutcome.COMPLETED
    }

    /**
     * Saves the captions as subtitle files beside the export (issue #105): the original and
     * every added language, named after the video. A video is never failed for its subtitles.
     */
    private suspend fun saveSubtitles(jobId: String) {
        try {
            val job = exports.get(jobId) ?: return
            val (_, timeline) = projects.loadRevision(job.revisionId) ?: return
            if (timeline.captions.isEmpty()) return
            val base = "Rakho-${jobId.take(8)}"
            for (language in listOf<String?>(null) + timeline.captionLanguages) {
                subtitles.publish(Subtitles.fileName(base, language), Subtitles.srt(timeline.captions, timeline.rate, language))
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("RakhoExport", "subtitles not saved: ${e.javaClass.simpleName}")
        }
    }

    /** Pauses a running job at the user's request or when the system stops background work. */
    suspend fun pause(jobId: String, reason: PauseReason): Boolean {
        val job = exports.get(jobId) ?: return false
        return exports.apply(jobId, JobEvent.Paused(job.attemptId, reason)) is app.rakho.domain.export.JobUpdate.Accepted
    }

    /** Starts a new attempt for a paused, blocked or failed job. Returns the job to run, or null if nothing to resume. */
    suspend fun resume(jobId: String, approveCopy: Boolean = false): ExportJob? {
        val job = exports.get(jobId) ?: return null
        val update = exports.apply(jobId, JobEvent.Resume(job.attemptId, UUID.randomUUID().toString(), approveCopy))
        return (update as? app.rakho.domain.export.JobUpdate.Accepted)?.job
    }

    /** Cancels unless the job is publishing. Removes private working files; never touches gallery items or sources. */
    suspend fun cancel(jobId: String): Boolean {
        val job = exports.get(jobId) ?: return false
        val ok = exports.apply(jobId, JobEvent.Cancel(job.attemptId)) is app.rakho.domain.export.JobUpdate.Accepted
        if (ok) store.cleanup(exports.protectedJobIds())
        return ok
    }

    /**
     * After process death: an active job whose lease has expired had no owner when it died.
     * Mark it interrupted so the user can resume it; publishing jobs keep their state and are
     * finished by reconciliation on the next run.
     */
    suspend fun recoverAfterRestart() {
        for (job in exports.unfinished()) {
            if (!job.state.isActive || job.state == JobState.PUBLISHING) continue
            if (exports.claimLease(job.id, job.attemptId, owner, 1)) {
                val e = when (job.state) {
                    JobState.RENDERING, JobState.ASSEMBLING -> JobEvent.Paused(job.attemptId, PauseReason.INTERRUPTED)
                    else -> JobEvent.Failed(job.attemptId, JobFailure(FailureKind.PROCESS_DIED))
                }
                exports.apply(job.id, e)
                exports.releaseLease(job.id, owner)
            }
        }
    }

    private suspend fun reconcileSections(jobId: String, plan: RenderPlan, rescue: Boolean): Long {
        val committed = exports.sections(jobId)
        if (!rescue) {
            committed.values.forEach { exports.dropSection(jobId, it.index) }
            store.reconcile(jobId, emptyMap())
            return 0
        }
        val checks = store.reconcile(jobId, committed)
        val report = SectionReuse.decide(plan, committed.values.toList()) { checks[it.index] ?: FileCheck.MISSING }
        for ((index, _) in report.invalid) {
            exports.dropSection(jobId, index)
            committed.entries.firstOrNull { it.value.index == index }?.let { store.deleteSection(jobId, it.key) }
        }
        return report.reusableFrames
    }

    private suspend fun event(jobId: String, e: JobEvent): ExportJob? =
        (exports.apply(jobId, e) as? app.rakho.domain.export.JobUpdate.Accepted)?.job

    /**
     * Fails the attempt and keeps a technical report for the failure screen's "Share technical
     * details". [at] and [error] add what was being rendered and the codec's own exception.
     */
    private suspend fun fail(
        jobId: String, attempt: String, failure: JobFailure,
        at: ExportReports.Context? = null, error: Throwable? = null,
    ): RunOutcome {
        val where = "${failure.kind}${failure.code?.let { " ($it)" }.orEmpty()}" + (at?.where?.let { " during $it" }.orEmpty())
        ExportReports.record(context, jobId, (at ?: ExportReports.Context(where)).copy(where = where, frame = failure.frame ?: at?.frame), error)
        exports.apply(jobId, JobEvent.Failed(attempt, failure))
        return RunOutcome.FAILED
    }

    private suspend fun needInput(jobId: String, attempt: String, need: InputNeed, failure: JobFailure? = null): RunOutcome {
        exports.apply(jobId, JobEvent.NeedInput(attempt, need, failure))
        return RunOutcome.NEEDS_INPUT
    }

    private fun watchEffect(watch: FrameWatch): Effect = OverlayEffect(ImmutableList.of<TextureOverlay>(watch))

    private fun freeBytes(): Long = StatFs(context.filesDir.path).availableBytes

    private fun firstFrameOf(timeline: Timeline, id: SourceId): Long? =
        timeline.clips.indexOfFirst { it.sourceId == id }.takeIf { it >= 0 }?.let { timeline.clipRange(it).start }

    private fun kindOf(e: RenderException) = when (e.kind) {
        RenderException.Kind.SOURCE_IO -> FailureKind.SOURCE_ACCESS_LOST
        RenderException.Kind.DECODER -> FailureKind.DECODE_ERROR
        RenderException.Kind.ENCODER -> FailureKind.ENCODE_ERROR
        RenderException.Kind.MUXER -> FailureKind.ENCODE_ERROR
        RenderException.Kind.EFFECT -> FailureKind.DECODE_ERROR
        RenderException.Kind.UNSUPPORTED -> FailureKind.DECODER_UNAVAILABLE
        RenderException.Kind.UNKNOWN -> FailureKind.UNKNOWN
    }

    companion object {
        /** Part of every section digest: bump when rendering output could change. */
        const val RENDERER_VERSION = "media3-1.11.1-r3"
        const val OUTPUT = "output.mp4"
    }
}
