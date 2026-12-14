package app.rakho.domain.edit

import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.CaptionStyle
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.Look
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange

/** Why an edit was refused. The UI explains each case before the user can commit. */
sealed interface EditRejection {
    data class UnknownClip(val id: ClipId) : EditRejection
    data class UnknownCaption(val id: CaptionId) : EditRejection
    data class UnknownSource(val id: SourceId) : EditRejection
    data object ZeroLength : EditRejection
    data class OutsideSource(val requestedEndUs: Long, val availableUs: Long) : EditRejection
    data object SplitAtBoundary : EditRejection
    data class IndexOutOfRange(val index: Int, val size: Int) : EditRejection
    data object EmptyCaption : EditRejection
    data class CaptionOutsideTimeline(val range: FrameRange, val durationFrames: Long) : EditRejection
    data class ReplacementTooShort(val neededUs: Long, val availableUs: Long) : EditRejection
    data class NoVideo(val id: SourceId) : EditRejection
    data class NoAudio(val id: SourceId) : EditRejection
    data object NothingSelected : EditRejection
    data class UnknownLanguage(val language: String) : EditRejection
}

/** Side effects of an accepted edit, shown before applying and used to invalidate renders. */
data class EditEffects(
    val shiftedCaptions: List<CaptionId> = emptyList(),
    val trimmedCaptions: List<CaptionId> = emptyList(),
    val removedCaptions: List<CaptionId> = emptyList(),
    val restyledCaptions: List<CaptionId> = emptyList(),
    /** True when the change replaces media and the user must confirm it explicitly. */
    val requiresConfirmation: Boolean = false,
)

sealed interface EditResult {
    data class Applied(val timeline: Timeline, val effects: EditEffects = EditEffects()) : EditResult
    data class Rejected(val reason: EditRejection) : EditResult
}

fun interface IdGenerator {
    fun next(): String
}

/**
 * Pure editing operations on a [Timeline]. Each returns a new timeline or a typed rejection;
 * the input is never modified. Source lookups come from [sources] so trims can be bounded by
 * the real media length.
 */
class TimelineEditor(
    private val sources: (SourceId) -> SourceInfo?,
    private val ids: IdGenerator,
) {

    fun addClips(timeline: Timeline, at: Int, added: List<SourceId>): EditResult {
        if (added.isEmpty()) return reject(EditRejection.NothingSelected)
        if (at !in 0..timeline.clips.size) return reject(EditRejection.IndexOutOfRange(at, timeline.clips.size))
        val newClips = added.map { id ->
            val info = sources(id) ?: return reject(EditRejection.UnknownSource(id))
            if (!info.hasVideo) return reject(EditRejection.NoVideo(id))
            val frames = timeline.rate.wholeFramesIn(info.durationUs)
            if (frames <= 0) return reject(EditRejection.ZeroLength)
            Clip(ClipId(ids.next()), id, 0, frames)
        }
        val insertAt = if (at == timeline.clips.size) timeline.durationFrames else timeline.clipRange(at).start
        val inserted = newClips.sumOf { it.frames }
        val map = FrameMap(timeline.durationFrames).apply {
            keep(FrameRange(0, insertAt), 0)
            keep(FrameRange(insertAt, timeline.durationFrames), insertAt + inserted)
        }
        val clips = timeline.clips.toMutableList().apply { addAll(at, newClips) }
        return remap(timeline, timeline.copy(clips = clips), map)
    }

    fun removeClip(timeline: Timeline, id: ClipId): EditResult {
        val i = timeline.indexOf(id)
        if (i < 0) return reject(EditRejection.UnknownClip(id))
        val r = timeline.clipRange(i)
        val map = FrameMap(timeline.durationFrames).apply {
            keep(FrameRange(0, r.start), 0)
            keep(FrameRange(r.end, timeline.durationFrames), r.start)
        }
        return remap(timeline, timeline.copy(clips = timeline.clips - timeline.clips[i]), map)
    }

    /** Moves a clip to position [to] in the final order. Captions follow the clip they start in. */
    fun moveClip(timeline: Timeline, id: ClipId, to: Int): EditResult {
        val from = timeline.indexOf(id)
        if (from < 0) return reject(EditRejection.UnknownClip(id))
        if (to !in timeline.clips.indices) return reject(EditRejection.IndexOutOfRange(to, timeline.clips.size))
        if (from == to) return EditResult.Applied(timeline)
        val order = timeline.clips.indices.toMutableList().apply { add(to, removeAt(from)) }
        val reordered = order.map { timeline.clips[it] }
        val next = timeline.copy(clips = reordered)
        val map = FrameMap(timeline.durationFrames)
        order.forEachIndexed { newIndex, oldIndex ->
            map.keep(timeline.clipRange(oldIndex), next.clipRange(newIndex).start)
        }
        return remap(timeline, next, map)
    }

    /**
     * Sets the source range used by a clip. [sourceStartUs] and [frames] describe the new
     * in-point and length. Frames trimmed from either end are removed from the timeline and
     * later content ripples to close the gap.
     */
    fun trim(timeline: Timeline, id: ClipId, sourceStartUs: Long, frames: Long): EditResult {
        val i = timeline.indexOf(id)
        if (i < 0) return reject(EditRejection.UnknownClip(id))
        if (frames <= 0) return reject(EditRejection.ZeroLength)
        if (sourceStartUs < 0) return reject(EditRejection.OutsideSource(sourceStartUs, 0))
        val clip = timeline.clips[i]
        val info = sources(clip.sourceId) ?: return reject(EditRejection.UnknownSource(clip.sourceId))
        val end = sourceStartUs + timeline.rate.startUs(frames)
        if (end > info.durationUs) return reject(EditRejection.OutsideSource(end, info.durationUs))
        val updated = clip.copy(sourceStartUs = sourceStartUs, frames = frames)
        val next = timeline.copy(clips = timeline.clips.toMutableList().apply { set(i, updated) })

        // Frames of the old clip that are still shown keep their source time; map them to their new position.
        val old = timeline.clipRange(i)
        val rate = timeline.rate
        val map = FrameMap(timeline.durationFrames)
        map.keep(FrameRange(0, old.start), 0)
        var firstKept = -1L
        var lastKept = -1L
        for (k in 0 until clip.frames) {
            val t = clip.sourceStartUs + rate.startUs(k)
            if (t >= sourceStartUs && t < end) {
                if (firstKept < 0) firstKept = k
                lastKept = k
            }
        }
        if (firstKept >= 0) {
            val newLocal = rate.frameAt(clip.sourceStartUs + rate.startUs(firstKept) - sourceStartUs)
            map.keep(FrameRange(old.start + firstKept, old.start + lastKept + 1), old.start + newLocal)
        }
        map.keep(FrameRange(old.end, timeline.durationFrames), old.start + frames)
        return remap(timeline, next, map)
    }

    /** Splits the clip under [frame] into two clips that together show the same frames. */
    fun split(timeline: Timeline, frame: Long): EditResult {
        val i = timeline.clipIndexAt(frame)
        if (i < 0) return reject(EditRejection.SplitAtBoundary)
        val r = timeline.clipRange(i)
        if (frame == r.start) return reject(EditRejection.SplitAtBoundary)
        val clip = timeline.clips[i]
        val headFrames = frame - r.start
        val head = clip.copy(frames = headFrames)
        val tail = clip.copy(
            id = ClipId(ids.next()),
            sourceStartUs = clip.sourceStartUs + timeline.rate.startUs(headFrames),
            frames = clip.frames - headFrames,
        )
        val clips = timeline.clips.toMutableList().apply { set(i, head); add(i + 1, tail) }
        return EditResult.Applied(timeline.copy(clips = clips))
    }

    fun setVolume(timeline: Timeline, id: ClipId, volume: Float, muted: Boolean): EditResult =
        updateClip(timeline, id) { it.copy(volume = volume.coerceIn(0f, Clip.MAX_VOLUME), muted = muted) }

    /** Applies [look] to one clip, or to every clip when [allClips] is explicitly chosen. */
    fun setLook(timeline: Timeline, id: ClipId, look: Look?, allClips: Boolean): EditResult {
        if (timeline.indexOf(id) < 0) return reject(EditRejection.UnknownClip(id))
        val clips = timeline.clips.map { if (allClips || it.id == id) it.copy(look = look) else it }
        return EditResult.Applied(timeline.copy(clips = clips))
    }

    /**
     * Points every clip that uses [old] at [replacement]. The replacement must cover every
     * frame the timeline uses. Cuts are unchanged. The UI must confirm because duration and
     * resolution cannot prove the files are the same footage.
     */
    fun relink(timeline: Timeline, old: SourceId, replacement: SourceId): EditResult {
        val info = sources(replacement) ?: return reject(EditRejection.UnknownSource(replacement))
        val users = timeline.clips.filter { it.sourceId == old }
        if (users.isEmpty() && timeline.music?.sourceId != old) return reject(EditRejection.UnknownSource(old))
        if (users.isNotEmpty() && !info.hasVideo) return reject(EditRejection.NoVideo(replacement))
        val needed = users.maxOfOrNull { it.sourceEndUs(timeline.rate) } ?: 0L
        if (needed > info.durationUs) return reject(EditRejection.ReplacementTooShort(needed, info.durationUs))
        val clips = timeline.clips.map { if (it.sourceId == old) it.copy(sourceId = replacement) else it }
        val music = timeline.music?.let { if (it.sourceId == old) it.copy(sourceId = replacement) else it }
        val sameBytes = sources(old)?.contentDigest?.let { it == info.contentDigest } ?: false
        return EditResult.Applied(
            timeline.copy(clips = clips, music = music),
            EditEffects(requiresConfirmation = !sameBytes),
        )
    }

    fun addCaption(timeline: Timeline, range: FrameRange, text: String, style: CaptionStyle = CaptionStyle()): EditResult {
        validateCaption(timeline, range, text)?.let { return reject(it) }
        val caption = Caption(CaptionId(ids.next()), range, text.trim(), style)
        val captions = (timeline.captions + caption).sortedWith(compareBy({ it.range.start }, { it.range.end }))
        return EditResult.Applied(timeline.copy(captions = captions))
    }

    fun updateCaption(timeline: Timeline, id: CaptionId, range: FrameRange, text: String, style: CaptionStyle): EditResult {
        if (timeline.captions.none { it.id == id }) return reject(EditRejection.UnknownCaption(id))
        validateCaption(timeline, range, text)?.let { return reject(it) }
        val captions = timeline.captions
            .map { if (it.id == id) it.copy(range = range, text = text.trim(), style = style) else it }
            .sortedWith(compareBy({ it.range.start }, { it.range.end }))
        return EditResult.Applied(timeline.copy(captions = captions))
    }

    /** Applies [style] to every caption. The UI shows the count from the effects before confirming. */
    fun styleAllCaptions(timeline: Timeline, style: CaptionStyle): EditResult =
        EditResult.Applied(timeline.copy(captions = timeline.captions.map { it.copy(style = style) }),
            EditEffects(restyledCaptions = timeline.captions.map { it.id }))

    /** Sets a caption's text in the shown language: the original, or the shown translation (issue #105). */
    fun setCaptionText(timeline: Timeline, id: CaptionId, text: String): EditResult {
        val c = timeline.captions.firstOrNull { it.id == id } ?: return reject(EditRejection.UnknownCaption(id))
        if (text.isBlank()) return reject(EditRejection.EmptyCaption)
        val shown = timeline.shownLanguage
        val next = if (shown == null) c.copy(text = text.trim())
        else c.copy(translations = c.translations + (shown to text.trim()), edited = c.edited + shown)
        return EditResult.Applied(timeline.copy(captions = timeline.captions.map { if (it.id == id) next else it }))
    }

    /**
     * Adds or replaces [language] texts for captions by id; captions without a text there keep
     * their original as that language's text, so every caption has one. A text typed by hand in
     * [language] is kept unless [replaceEdited] (issue #106).
     */
    fun setTranslations(timeline: Timeline, language: String, texts: Map<CaptionId, String>, replaceEdited: Boolean = false): EditResult {
        if (language.isBlank()) return reject(EditRejection.UnknownLanguage(language))
        val captions = timeline.captions.map { c ->
            val handTyped = language in c.edited && !replaceEdited
            val new = texts[c.id]?.trim()?.takeIf { it.isNotEmpty() && !handTyped }
            val t = new ?: c.translations[language] ?: c.text
            c.copy(translations = c.translations + (language to t), edited = if (new != null) c.edited - language else c.edited)
        }
        return EditResult.Applied(timeline.copy(captions = captions))
    }

    /** Records the language the original captions are in; translations start from it (issue #106). */
    fun setCaptionLanguage(timeline: Timeline, language: String?): EditResult {
        if (language != null && language.isBlank()) return reject(EditRejection.UnknownLanguage(language))
        return EditResult.Applied(timeline.copy(captionLanguage = language))
    }

    /** Shows (and burns in) [language], or the original when null. */
    fun setShownLanguage(timeline: Timeline, language: String?): EditResult {
        if (language != null && language !in timeline.captionLanguages) return reject(EditRejection.UnknownLanguage(language))
        return EditResult.Applied(timeline.copy(shownLanguage = language))
    }

    /** Removes [language] from every caption; the original is shown if it was. */
    fun removeLanguage(timeline: Timeline, language: String): EditResult {
        if (language !in timeline.captionLanguages) return reject(EditRejection.UnknownLanguage(language))
        return EditResult.Applied(timeline.copy(
            captions = timeline.captions.map { it.copy(translations = it.translations - language, edited = it.edited - language) },
            shownLanguage = timeline.shownLanguage.takeIf { it != language },
        ))
    }

    fun removeCaption(timeline: Timeline, id: CaptionId): EditResult {
        if (timeline.captions.none { it.id == id }) return reject(EditRejection.UnknownCaption(id))
        return EditResult.Applied(timeline.copy(captions = timeline.captions.filterNot { it.id == id }),
            EditEffects(removedCaptions = listOf(id)))
    }

    fun setMusic(timeline: Timeline, music: MusicTrack?): EditResult {
        if (music != null) {
            val info = sources(music.sourceId) ?: return reject(EditRejection.UnknownSource(music.sourceId))
            if (!info.hasAudio) return reject(EditRejection.NoAudio(music.sourceId))
            if (music.sourceStartUs >= info.durationUs) return reject(EditRejection.OutsideSource(music.sourceStartUs, info.durationUs))
        }
        return EditResult.Applied(timeline.copy(music = music))
    }

    fun setCanvas(timeline: Timeline, canvas: Canvas): EditResult = EditResult.Applied(timeline.copy(canvas = canvas))

    private fun validateCaption(timeline: Timeline, range: FrameRange, text: String): EditRejection? = when {
        text.isBlank() -> EditRejection.EmptyCaption
        range.isEmpty -> EditRejection.ZeroLength
        range.end > timeline.durationFrames -> EditRejection.CaptionOutsideTimeline(range, timeline.durationFrames)
        else -> null
    }

    private fun updateClip(timeline: Timeline, id: ClipId, change: (Clip) -> Clip): EditResult {
        val i = timeline.indexOf(id)
        if (i < 0) return reject(EditRejection.UnknownClip(id))
        return EditResult.Applied(timeline.copy(clips = timeline.clips.toMutableList().apply { set(i, change(this[i])) }))
    }

    /** Moves captions through [map] and reports what changed. */
    private fun remap(before: Timeline, after: Timeline, map: FrameMap): EditResult {
        val shifted = mutableListOf<CaptionId>()
        val trimmed = mutableListOf<CaptionId>()
        val removed = mutableListOf<CaptionId>()
        val captions = before.captions.mapNotNull { c ->
            val moved = map.mapRange(c.range)
            when {
                moved == null -> { removed += c.id; null }
                moved.length != c.range.length -> { trimmed += c.id; c.copy(range = moved) }
                moved != c.range -> { shifted += c.id; c.copy(range = moved) }
                else -> c
            }
        }.sortedWith(compareBy({ it.range.start }, { it.range.end }))
        return EditResult.Applied(after.copy(captions = captions), EditEffects(shifted, trimmed, removed))
    }

    private fun reject(reason: EditRejection) = EditResult.Rejected(reason)
}

/**
 * Where surviving frames of the old timeline land in the new one. Segments are disjoint
 * old ranges, each moved to a new start. Frames outside every segment were deleted.
 */
internal class FrameMap(private val oldDuration: Long) {
    private val segments = mutableListOf<Pair<FrameRange, Long>>()

    fun keep(old: FrameRange, newStart: Long) {
        if (!old.isEmpty) segments += old to newStart
    }

    private fun map(frame: Long): Long? =
        segments.firstOrNull { frame in it.first }?.let { (r, s) -> s + (frame - r.start) }

    /**
     * Maps a caption range. The caption keeps the run of frames that stays contiguous with its
     * first surviving frame, so text never stretches across content it was not written for.
     */
    fun mapRange(range: FrameRange): FrameRange? {
        var start: Long? = null
        var end = 0L
        var f = range.start
        while (f < range.end && f < oldDuration) {
            val m = map(f)
            if (m != null) {
                if (start == null) {
                    start = m; end = m + 1
                } else if (m == end) {
                    end = m + 1
                } else {
                    break
                }
            } else if (start != null) {
                break
            }
            f++
        }
        return start?.let { FrameRange(it, end) }
    }
}
