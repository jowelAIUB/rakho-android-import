package app.rakho.media

import android.graphics.Typeface
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Fit
import app.rakho.domain.model.Clip
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.SectionPlan
import com.google.common.collect.ImmutableList

/**
 * Translates the domain's timeline and render plan into Media3 compositions. Preview and
 * export use the same clip ranges, look effects, canvas transform and caption overlay, so
 * what the creator sees is what is encoded.
 *
 * [uris] resolves each source to the URI to read. For a job with an approved compatibility
 * copy the caller passes the copy's URI for that source only; the original is never changed.
 */
@OptIn(UnstableApi::class)
class RenderGraph(
    private val uris: (SourceId) -> Uri,
    /**
     * Full length of each source before clipping. CompositionPlayer (the editor preview) rejects
     * items without it; Transformer tolerates its absence, which is why only the preview crashed.
     */
    private val durationsUs: (SourceId) -> Long,
    private val typeface: Typeface = Typeface.DEFAULT,
    /** Each source's measured frame rate ([SourceInfo.frameRate]), or null if unknown. */
    private val frameRates: (SourceId) -> Float? = { null },
    /** Whether each source is HDR ([SourceInfo.isHdr]): exports tone-map those to SDR (issue #65). */
    private val isHdr: (SourceId) -> Boolean = { false },
    /** Whether each source has an audio track ([SourceInfo.hasAudio]). */
    private val hasAudio: (SourceId) -> Boolean = { true },
) {
    /** A video-only composition for one section, with captions at absolute timeline frames. */
    fun section(timeline: Timeline, section: SectionPlan, profile: OutputProfile, extraEffects: List<Effect> = emptyList()): Composition {
        val clipsById = timeline.clips.associateBy { it.id }
        val items = section.inputs.map { piece ->
            val clip = clipsById.getValue(piece.clipId)
            val endUs = piece.sourceStartUs + timeline.rate.startUs(piece.timelineRange.length)
            item(piece.sourceId, piece.sourceStartUs, endUs)
                .setRemoveAudio(true)
                .setEffects(Effects(emptyList(), listOfNotNull(dropToRate(timeline, piece.sourceId)) + Looks.effects(clip.look) + canvasTransform(timeline.canvas, profile)))
                .build()
        }
        val captions = timeline.shownCaptions.filter { it.range.overlaps(section.range) }
        val overlay = if (captions.isEmpty()) emptyList() else listOf<Effect>(
            OverlayEffect(ImmutableList.of<TextureOverlay>(CaptionOverlay(captions, profile.width, profile.height, timeline.rate, section.range.start, typeface))),
        )
        return Composition.Builder(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItems(items).build())
            .setEffects(Effects(emptyList(), overlay + extraEffects))
            .sdrFrom(section.inputs.map { it.sourceId })
            .build()
    }

    /**
     * The whole timeline with audio: the editor preview, and the export's full-render fallback.
     * [forExport] drops frames above the project rate, as sections do; the preview may play them.
     */
    fun full(timeline: Timeline, profile: OutputProfile, extraEffects: List<Effect> = emptyList(), forExport: Boolean = false): Composition {
        // Declaring both track types makes Transformer generate silence for clips without audio.
        val video = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)).addItems(timeline.clips.map { clip ->
            item(clip.sourceId, clip.sourceStartUs, clip.sourceEndUs(timeline.rate))
                .setEffects(Effects(audioChain(clipGain(clip)),
                    listOfNotNull(dropToRate(timeline, clip.sourceId).takeIf { forExport }) + Looks.effects(clip.look) + canvasTransform(timeline.canvas, profile)))
                .build()
        }).build()
        val overlay = if (timeline.captions.isEmpty()) emptyList() else listOf<Effect>(
            OverlayEffect(ImmutableList.of<TextureOverlay>(CaptionOverlay(timeline.shownCaptions, profile.width, profile.height, timeline.rate, 0, typeface))),
        )
        val sequences = listOfNotNull(video, musicSequence(timeline))
        return Composition.Builder(sequences).setEffects(Effects(emptyList(), overlay + extraEffects))
            .apply { if (forExport) sdrFrom(timeline.clips.map { it.sourceId }) }
            .build()
    }

    /**
     * The continuous audio mix for the whole timeline: every clip's audio trimmed to its
     * exact range (silence for clips without audio) plus the music bed. Rendered once per job
     * so no AAC priming or padding is introduced at section joins.
     */
    fun audio(timeline: Timeline): Composition {
        // A clip without an audio track (screen recordings, GIF conversions) is silence of exactly
        // its length: as an item with its video removed it had nothing to load ("The asset loader
        // has no audio or video track to output", issue #66). The sequence declares an audio track,
        // so a project whose clips are all silent still gets one.
        val clips = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).apply {
            for (clip in timeline.clips) {
                if (!hasAudio(clip.sourceId)) {
                    addGap(timeline.rate.startUs(clip.frames))
                    continue
                }
                addItem(
                    item(clip.sourceId, clip.sourceStartUs, clip.sourceEndUs(timeline.rate))
                        .setRemoveVideo(true)
                        .setEffects(Effects(audioChain(clipGain(clip)), emptyList()))
                        .build(),
                )
            }
        }.build()
        return Composition.Builder(listOfNotNull(clips, musicSequence(timeline))).build()
    }

    /**
     * A job-only compatibility copy of one source at the output size in H.264, used when the
     * device cannot decode the original (e.g. 4K HEVC). The original file is never modified.
     */
    fun compatibilityCopy(source: SourceId, profile: OutputProfile): Composition {
        val item = EditedMediaItem.Builder(MediaItem.fromUri(uris(source))).setDurationUs(durationsUs(source))
            .setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(minOf(profile.width, profile.height)))))
            .build()
        return Composition.Builder(EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)).addItem(item).build())
            .sdrFrom(listOf(source))
            .build()
    }

    private fun musicSequence(timeline: Timeline): EditedMediaItemSequence? {
        val music = timeline.music ?: return null
        val durationUs = timeline.rate.startUs(timeline.durationFrames)
        // A song shorter than the video simply ends; never request a range past its end.
        val end = minOf(music.sourceStartUs + durationUs, durationsUs(music.sourceId))
        val item = item(music.sourceId, music.sourceStartUs, end)
            .setRemoveVideo(true)
            .setEffects(Effects(audioChain(music.gain), emptyList()))
            .build()
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO)).addItem(item).build()
    }

    /**
     * Keeps at most one picture per project frame for clips recorded faster than the project: a
     * 60 fps clip in a 30 fps project would otherwise give a section more pictures than frames,
     * which can't be placed (issue #54). Media3's default strategy keeps the picture closest to
     * each target interval. First in the chain, so later effects do less work.
     *
     * Only for clips measured faster than the project: on 30 fps input the same effect dropped
     * one frame per section in CI (1,188 of 1,200 frames), so it is never applied "just in case".
     */
    private fun dropToRate(timeline: Timeline, source: SourceId): Effect? {
        val project = timeline.rate.numerator.toFloat() / timeline.rate.denominator
        val clip = frameRates(source) ?: return null
        return if (clip > project * HIGH_RATE_MARGIN) FrameDropEffect.createDefaultFrameDropEffect(project) else null
    }

    /**
     * Exports are SDR H.264 (the output profile), so HDR clips are tone-mapped with OpenGL: API 29+
     * and the widest device support. Media3's default keeps HDR wherever the encoder can, which
     * would make some phones' exports HDR and others' SDR; MediaCodec tone-mapping is only
     * guaranteed on API 33+ phones that capture HDR. A phone that can't tone-map fails the export
     * with an error, never with washed-out SDR. SDR-only compositions are left as they were.
     */
    private fun Composition.Builder.sdrFrom(sources: List<SourceId>): Composition.Builder =
        if (sources.any(isHdr)) setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL) else this

    /** An item showing [startUs, endUs) of [source], with the source's full duration declared. */
    private fun item(source: SourceId, startUs: Long, endUs: Long): EditedMediaItem.Builder =
        EditedMediaItem.Builder(clippedItem(source, startUs, endUs)).setDurationUs(durationsUs(source))

    private fun clippedItem(source: SourceId, startUs: Long, endUs: Long): MediaItem =
        MediaItem.Builder()
            .setUri(uris(source))
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionUs(startUs).setEndPositionUs(endUs).build(),
            )
            .build()

    companion object {
        /** Faster than the project by more than timestamp jitter: 31.5 fps and up in a 30 fps project. */
        private const val HIGH_RATE_MARGIN = 1.05f

        /** One transform for rotation, fit and fill. Transformer applies container rotation before effects. */
        fun canvasTransform(canvas: Canvas, profile: OutputProfile): Presentation =
            Presentation.createForWidthAndHeight(
                profile.width, profile.height,
                if (canvas.fit == Fit.FILL) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT,
            )

        /** The one audio format every clip and the music reach the mixer in. */
        const val MIX_SAMPLE_RATE = 48_000

        /**
         * Volume, then one format for everything entering the mixer: stereo at 48 kHz. Clips arrive
         * as mono, stereo or 5.1 at 44.1 or 48 kHz; when the format changed between clips Media3
         * had to reconfigure its audio input mid-sequence, and with a 0.1 s clip that failed
         * ("AudioGraphInput reconfiguration", issue #66). Sonic is inactive when already 48 kHz.
         */
        /**
         * The one rule for a clip's loudness, used by the preview (full) and the export (audio):
         * muted is silence, otherwise its volume (issue #35).
         */
        fun clipGain(clip: Clip): Float = if (clip.muted) 0f else clip.volume

        fun audioChain(volume: Float): List<AudioProcessor> =
            listOf(gain(volume), SonicAudioProcessor().apply { setOutputSampleRateHz(MIX_SAMPLE_RATE) })

        /**
         * Volume and a mix to stereo. Mono and stereo keep constant gain (mono plays at full level
         * on both sides); 3 to 6 channels (5.1) use Media3's constant-power downmix, the only
         * matrices it defines beyond those (createForConstantGain throws for 6 -> 2).
         */
        fun gain(volume: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
            for (channels in 1..2) {
                putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(channels, 2).scaleBy(volume))
            }
            for (channels in 3..6) {
                putChannelMixingMatrix(ChannelMixingMatrix.createForConstantPower(channels, 2).scaleBy(volume))
            }
        }
    }
}
