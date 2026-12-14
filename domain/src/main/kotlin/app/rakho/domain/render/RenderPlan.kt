package app.rakho.domain.render

import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionStyle
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.Look
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.security.MessageDigest

/** Output quality, named by the short edge of the encoded frame. */
enum class Quality(val shortEdge: Int, val videoBitrate: Int) {
    P1080(1080, 12_000_000),
    P720(720, 6_000_000),
}

/** Everything that determines the encoded output format. Part of every section digest. */
@Serializable
data class OutputProfile(
    val width: Int,
    val height: Int,
    val rate: FrameRate = FrameRate.FPS_30,
    val videoMime: String = AVC,
    val videoBitrate: Int,
    val keyFrameIntervalFrames: Int = SECTION_FRAMES,
    val audioMime: String = AAC,
    val sampleRate: Int = 48_000,
    val channels: Int = 2,
    val audioBitrate: Int = 192_000,
) {
    init {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0) { "output size must be positive and even" }
        requireNotNull(rate.samplesPerFrame(sampleRate)) { "$sampleRate Hz does not divide evenly into $rate fps" }
    }

    val id: String get() = "${width}x$height-${rate}fps-${videoMime.substringAfter('/')}"

    companion object {
        const val AVC = "video/avc"
        const val HEVC = "video/hevc"

        /**
         * "Smaller file" (issue #87): HEVC codes the same picture in roughly half the bits of H.264,
         * so the size halves at the same width and height without softening the picture. Halved,
         * not cut further, because phone hardware HEVC encoders are less efficient than x265.
         */
        const val HEVC_BITRATE_PERCENT = 50
        const val HEVC_MIN_BITRATE = 1_500_000
        const val AAC = "audio/mp4a-latm"
        const val SECTION_FRAMES = 120

        /** @param smaller HEVC at half the H.264 bitrate, same size (issue #87). */
        fun of(quality: Quality, aspect: Aspect, rate: FrameRate = FrameRate.FPS_30, smaller: Boolean = false): OutputProfile {
            val short = quality.shortEdge
            val (w, h) = if (aspect.widthRatio <= aspect.heightRatio) {
                short to evenRound(short.toLong() * aspect.heightRatio / aspect.widthRatio)
            } else {
                evenRound(short.toLong() * aspect.widthRatio / aspect.heightRatio) to short
            }
            val pixels = w.toLong() * h
            val bitrate = (quality.videoBitrate * pixels / (1080L * 1920L)).toInt().coerceAtLeast(2_000_000)
            if (smaller) {
                val hevc = (bitrate.toLong() * HEVC_BITRATE_PERCENT / 100).toInt().coerceAtLeast(HEVC_MIN_BITRATE)
                return OutputProfile(width = w, height = h, rate = rate, videoMime = HEVC, videoBitrate = hevc)
            }
            return OutputProfile(width = w, height = h, rate = rate, videoBitrate = bitrate)
        }

        private fun evenRound(v: Long): Int = ((v + 1) / 2 * 2).toInt()
    }
}

/** One contiguous piece of a clip that contributes frames to a section. */
@Serializable
data class SectionInput(
    val clipId: ClipId,
    val sourceId: SourceId,
    /** SHA-256 of the source bytes, or null when identity has not been verified. */
    val sourceDigest: String?,
    val rotationDegrees: Int,
    /** Source time of the first frame of this piece. */
    val sourceStartUs: Long,
    /** Timeline frames covered by this piece. */
    val timelineRange: FrameRange,
    val look: Look?,
)

@Serializable
data class CaptionDependency(val range: FrameRange, val text: String, val style: CaptionStyle)

/** A planned video section. [digest] changes whenever anything that affects its pixels changes. */
data class SectionPlan(
    val index: Int,
    val range: FrameRange,
    val inputs: List<SectionInput>,
    val captions: List<CaptionDependency>,
    val digest: String,
) {
    /** Reuse is only safe when every contributing source has a verified content digest. */
    val identityVerified: Boolean get() = inputs.all { it.sourceDigest != null }
}

class RenderPlan(
    val profile: OutputProfile,
    val canvas: Canvas,
    val totalFrames: Long,
    val sections: List<SectionPlan>,
    /** Digest of the continuous audio mix for the whole timeline. */
    val audioDigest: String,
    val rendererVersion: String,
) {
    fun sectionAt(frame: Long): SectionPlan? = sections.firstOrNull { frame in it.range }
}

sealed interface PlanProblem {
    data class MissingSource(val id: SourceId) : PlanProblem
    data object EmptyTimeline : PlanProblem
    data class RateMismatch(val timeline: FrameRate, val profile: FrameRate) : PlanProblem
}

sealed interface PlanResult {
    data class Ready(val plan: RenderPlan) : PlanResult
    data class Blocked(val problems: List<PlanProblem>) : PlanResult
}

/**
 * Splits a timeline into video sections of at most [sectionFrames] that never cross a cut, and computes the
 * dependency digest of each. The digest covers the renderer version, output profile,
 * canvas, section range, the digest, rotation, in-point and look of every contributing
 * source piece, and every caption that overlaps the section (with its full range, since
 * caption animation can depend on it). Hard cuts mean no section depends on frames outside
 * its range; transitions, when added, must extend the inputs by their handles.
 */
class RenderPlanner(
    private val rendererVersion: String,
    private val sectionFrames: Int = OutputProfile.SECTION_FRAMES,
) {
    init {
        require(sectionFrames > 0)
    }

    fun plan(timeline: Timeline, sources: Map<SourceId, SourceInfo>, profile: OutputProfile): PlanResult {
        val problems = buildList {
            if (timeline.clips.isEmpty()) add(PlanProblem.EmptyTimeline)
            if (timeline.rate != profile.rate) add(PlanProblem.RateMismatch(timeline.rate, profile.rate))
            timeline.sourceIds.filter { it !in sources }.forEach { add(PlanProblem.MissingSource(it)) }
        }
        if (problems.isNotEmpty()) return PlanResult.Blocked(problems)

        val total = timeline.durationFrames
        val starts = timeline.clipStarts
        val sections = sectionRanges(total, starts).mapIndexed { index, range ->
            val inputs = timeline.clips.mapIndexedNotNull { i, clip ->
                val clipRange = FrameRange.ofLength(starts[i], clip.frames)
                val piece = clipRange.intersect(range) ?: return@mapIndexedNotNull null
                val info = sources.getValue(clip.sourceId)
                SectionInput(
                    clipId = clip.id,
                    sourceId = clip.sourceId,
                    sourceDigest = info.contentDigest,
                    rotationDegrees = info.rotationDegrees,
                    sourceStartUs = clip.sourceStartUs + timeline.rate.startUs(piece.start - clipRange.start),
                    timelineRange = piece,
                    look = clip.look,
                )
            }
            // The burned-in text: switching the shown language re-renders only sections with captions.
            val captions = timeline.shownCaptions.filter { it.range.overlaps(range) }.map(::dependency)
            val digest = digestOf(
                SectionDigestInput(SCHEMA, rendererVersion, profile, timeline.canvas, timeline.rate, range,
                    canonicalPieces(inputs), captions),
            )
            SectionPlan(index, range, inputs, captions, digest)
        }
        val audio = digestOf(
            AudioDigestInput(SCHEMA, rendererVersion, profile.audioMime, profile.sampleRate, profile.channels,
                profile.audioBitrate, timeline.rate,
                timeline.clips.map { c ->
                    AudioPiece(sources.getValue(c.sourceId).contentDigest, c.sourceStartUs, c.frames, c.volume, c.muted)
                },
                timeline.music?.let { m -> AudioPiece(sources.getValue(m.sourceId).contentDigest, m.sourceStartUs, total, m.gain, false) }),
        )
        return PlanResult.Ready(RenderPlan(profile, timeline.canvas, total, sections, audio, rendererVersion))
    }

    private fun dependency(c: Caption) = CaptionDependency(c.range, c.text, c.style)

    /**
     * Section boundaries: every [sectionFrames] on the project clock and every cut. A section
     * therefore never spans two clips, so each renders from a single clipped source. Emulator
     * runs showed Media3 occasionally showing the wrong picture two frames before the end of the
     * first clip in a multi-clip section; frame counts and timestamps stayed correct, so device
     * checks could not catch it. Single-clip sections avoid that path entirely.
     */
    private fun sectionRanges(total: Long, cuts: List<Long>): List<FrameRange> {
        val bounds = (generateSequence(0L) { it + sectionFrames }.takeWhile { it < total } + cuts.asSequence())
            .filter { it in 0 until total }.toSortedSet()
        bounds += total
        return bounds.zipWithNext { a, b -> FrameRange(a, b) }
    }

    /** Inputs as they affect pixels: local clip and source IDs are not part of the digest. */
    private fun canonicalPieces(inputs: List<SectionInput>): List<SectionInput> =
        inputs.map { it.copy(clipId = ClipId(""), sourceId = SourceId("")) }

    @Serializable
    private data class SectionDigestInput(
        val schema: String,
        val renderer: String,
        val profile: OutputProfile,
        val canvas: Canvas,
        val rate: FrameRate,
        val range: FrameRange,
        val inputs: List<SectionInput>,
        val captions: List<CaptionDependency>,
        val transitions: List<String> = emptyList(),
    )

    @Serializable
    private data class AudioPiece(val digest: String?, val sourceStartUs: Long, val frames: Long, val gain: Float, val muted: Boolean)

    @Serializable
    private data class AudioDigestInput(
        val schema: String,
        val renderer: String,
        val mime: String,
        val sampleRate: Int,
        val channels: Int,
        val bitrate: Int,
        val rate: FrameRate,
        val clips: List<AudioPiece>,
        val music: AudioPiece?,
    )

    private inline fun <reified T> digestOf(value: T): String = sha256Hex(CANONICAL.encodeToString(value).toByteArray())

    companion object {
        const val SCHEMA = "rakho.render.v1"
        private val CANONICAL = Json { encodeDefaults = true; explicitNulls = true; prettyPrint = false }
    }
}

fun sha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
