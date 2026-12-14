package app.rakho.domain.model

import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import kotlinx.serialization.Serializable

@Serializable
@JvmInline
value class SourceId(val value: String)

@Serializable
@JvmInline
value class ClipId(val value: String)

@Serializable
@JvmInline
value class CaptionId(val value: String)

/**
 * What the app knows about a selected media file. Stored once per source; timelines refer
 * to it by [id]. [contentDigest] is the SHA-256 of the bytes when it has been computed.
 */
@Serializable
data class SourceInfo(
    val id: SourceId,
    val durationUs: Long,
    val width: Int = 0,
    val height: Int = 0,
    val rotationDegrees: Int = 0,
    val hasVideo: Boolean = true,
    val hasAudio: Boolean = true,
    val videoMime: String? = null,
    val audioMime: String? = null,
    val isHdr: Boolean = false,
    val sizeBytes: Long = 0,
    val contentDigest: String? = null,
    /**
     * Average pictures per second measured at the start of the video track, or null if unknown.
     * Measured on every probe (not stored), so an export always sees the file as it is now.
     */
    val frameRate: Float? = null,
) {
    init {
        require(durationUs >= 0) { "negative source duration" }
        require(rotationDegrees in setOf(0, 90, 180, 270)) { "unsupported rotation $rotationDegrees" }
    }

    /** Width and height after applying the container rotation. */
    val displayWidth: Int get() = if (rotationDegrees % 180 == 0) width else height
    val displayHeight: Int get() = if (rotationDegrees % 180 == 0) height else width
}

@Serializable
data class Look(val preset: String, val intensity: Float) {
    init {
        require(intensity in 0f..1f) { "look intensity must be within 0..1" }
    }
}

/**
 * One clip on the single video lane. It plays [frames] project frames of its source,
 * starting at [sourceStartUs]. Project frame `k` of the clip shows source time
 * `sourceStartUs + rate.startUs(k)`.
 */
@Serializable
data class Clip(
    val id: ClipId,
    val sourceId: SourceId,
    val sourceStartUs: Long,
    val frames: Long,
    val volume: Float = 1f,
    val muted: Boolean = false,
    val look: Look? = null,
) {
    init {
        require(sourceStartUs >= 0) { "clip starts before its source" }
        require(frames > 0) { "clip ${id.value} has no frames" }
        require(volume in 0f..MAX_VOLUME) { "volume $volume outside 0..$MAX_VOLUME" }
    }

    /** First source microsecond after the clip, i.e. the exclusive end of the source range used. */
    fun sourceEndUs(rate: FrameRate): Long = sourceStartUs + rate.startUs(frames)

    companion object {
        const val MAX_VOLUME = 2f
    }
}

enum class CaptionPreset { PLAIN, BOXED, HIGHLIGHT }

@Serializable
data class CaptionStyle(
    val sizeSp: Int = 28,
    /** Vertical centre of the caption block as a fraction of the canvas height. */
    val verticalPosition: Float = 0.78f,
    val preset: CaptionPreset = CaptionPreset.BOXED,
) {
    init {
        require(sizeSp in 12..72) { "caption size $sizeSp outside 12..72 sp" }
        require(verticalPosition in 0f..1f) { "caption position outside the canvas" }
    }
}

/**
 * One caption: a single timing with its text in the original language and, optionally, in
 * other languages (issue #105). Moving or resizing it changes every language at once.
 */
@Serializable
data class Caption(
    val id: CaptionId,
    val range: FrameRange,
    val text: String,
    val style: CaptionStyle = CaptionStyle(),
    /** Text per BCP-47 language tag ("es", "hi", "zh-TW"...), beside the original [text]. */
    val translations: Map<String, String> = emptyMap(),
    /** Languages whose text here was typed by hand: translating again keeps them (issue #106). */
    val edited: Set<String> = emptySet(),
) {
    /** The text in [language], or the original when [language] is null or has no text here. */
    fun textIn(language: String?): String = language?.let { translations[it] } ?: text
}

@Serializable
data class MusicTrack(
    val sourceId: SourceId,
    val sourceStartUs: Long = 0,
    val gain: Float = 0.5f,
) {
    init {
        require(gain in 0f..Clip.MAX_VOLUME) { "music gain outside range" }
    }
}

enum class Aspect(val widthRatio: Int, val heightRatio: Int) {
    PORTRAIT_9_16(9, 16), SQUARE_1_1(1, 1), PORTRAIT_4_5(4, 5), LANDSCAPE_16_9(16, 9)
}

enum class Fit { FILL, FIT }

@Serializable
data class Canvas(val aspect: Aspect = Aspect.PORTRAIT_9_16, val fit: Fit = Fit.FILL)

/**
 * An immutable edit of one project. Clips play back to back with hard cuts; the timeline
 * length is the sum of clip lengths. Captions are anchored to timeline frames.
 */
@Serializable
data class Timeline(
    val rate: FrameRate = FrameRate.FPS_30,
    val clips: List<Clip> = emptyList(),
    val captions: List<Caption> = emptyList(),
    val music: MusicTrack? = null,
    val canvas: Canvas = Canvas(),
    /** The captions' original language, when known (e.g. from speech recognition). */
    val captionLanguage: String? = null,
    /** The language the preview shows and the export burns in; null is the original. */
    val shownLanguage: String? = null,
) {
    val durationFrames: Long get() = clips.sumOf { it.frames }

    /** Every added caption language, in the order first added. */
    val captionLanguages: List<String> get() = captions.flatMap { it.translations.keys }.distinct()

    /** The captions as shown and burned in: each with its text in [shownLanguage]. */
    val shownCaptions: List<Caption> get() =
        if (shownLanguage == null) captions else captions.map { it.copy(text = it.textIn(shownLanguage)) }

    /** Timeline frame at which each clip starts. */
    val clipStarts: List<Long>
        get() {
            var t = 0L
            return clips.map { c -> t.also { t += c.frames } }
        }

    fun clipRange(index: Int): FrameRange {
        val start = clips.subList(0, index).sumOf { it.frames }
        return FrameRange.ofLength(start, clips[index].frames)
    }

    fun indexOf(id: ClipId): Int = clips.indexOfFirst { it.id == id }

    /** Index of the clip showing [frame], or -1 past the end. */
    fun clipIndexAt(frame: Long): Int {
        var t = 0L
        clips.forEachIndexed { i, c ->
            if (frame >= t && frame < t + c.frames) return i
            t += c.frames
        }
        return -1
    }

    /** Source time shown at timeline [frame], or null past the end. */
    fun sourceTimeAt(frame: Long): Pair<Clip, Long>? {
        val i = clipIndexAt(frame)
        if (i < 0) return null
        val clip = clips[i]
        val local = frame - clipRange(i).start
        return clip to clip.sourceStartUs + rate.startUs(local)
    }

    val sourceIds: Set<SourceId> get() = clips.map { it.sourceId }.toSet() + listOfNotNull(music?.sourceId)
}
