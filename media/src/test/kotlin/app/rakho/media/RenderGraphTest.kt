package app.rakho.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.effect.FrameDropEffect
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Fit
import app.rakho.domain.model.Look
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.PlanResult
import app.rakho.domain.render.Quality
import app.rakho.domain.render.RenderPlanner
import app.rakho.domain.time.FrameRange
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The composition that preview and export share must follow the render plan exactly. */
@RunWith(RobolectricTestRunner::class)
class RenderGraphTest {
    private val sources = listOf(7, 8, 9, 8, 8).mapIndexed { i, s ->
        val id = SourceId("s$i")
        id to SourceInfo(id, s * 1_000_000L, 1080, 1920, contentDigest = "d$i")
    }.toMap() + (SourceId("m") to SourceInfo(SourceId("m"), 60_000_000, hasVideo = false, contentDigest = "m"))
    private var n = 0
    private val editor = TimelineEditor({ sources[it] }, IdGenerator { "c${n++}" })
    private val base = (editor.addClips(Timeline(), 0, sources.keys.filter { it.value != "m" }) as EditResult.Applied).timeline
    private val graph = RenderGraph({ Uri.parse("file:///${it.value}.mp4") }, { sources.getValue(it).durationUs })
    private val profile = OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16)

    private fun plan(t: Timeline) = (RenderPlanner("r").plan(t, sources, profile) as PlanResult.Ready).plan

    @Test
    fun `a section composition clips its single source to the planned range`() {
        val p = plan(base)
        val s1 = p.sections[1] // frames 120-209: the end of clip 1; a section never crosses a cut
        val c = graph.section(base, s1, profile)
        val items = c.sequences.single().editedMediaItems
        assertThat(p.sections.all { graph.section(base, it, profile).sequences.single().editedMediaItems.size == 1 }).isTrue()
        assertThat(items.map { it.mediaItem.clippingConfiguration.startPositionUs }).containsExactly(4_000_000L)
        assertThat(items.map { it.mediaItem.clippingConfiguration.endPositionUs }).containsExactly(7_000_000L)
        assertThat(items.all { it.removeAudio }).isTrue()
        assertThat(c.sequences.single().trackTypes).containsExactly(C.TRACK_TYPE_VIDEO)
        // Every clip is scaled to the canvas before joining.
        assertThat(items.all { it.effects.videoEffects.last() is Presentation }).isTrue()
        // No captions overlap: no overlay effect is added.
        assertThat(c.effects.videoEffects).isEmpty()
    }

    @Test
    fun `captions attach only to sections they overlap`() {
        val t = (editor.addCaption(base, FrameRange(100, 130), "পুরান ঢাকার আকাশে") as EditResult.Applied).timeline
        val p = plan(t)
        assertThat(graph.section(t, p.sections[0], profile).effects.videoEffects.single()).isInstanceOf(OverlayEffect::class.java)
        assertThat(graph.section(t, p.sections[1], profile).effects.videoEffects.single()).isInstanceOf(OverlayEffect::class.java)
        assertThat(graph.section(t, p.sections[3], profile).effects.videoEffects).isEmpty()
    }

    @Test
    fun `the full and audio compositions carry music and clip gain`() {
        val t = (editor.setMusic(base, MusicTrack(SourceId("m"), gain = 0.4f)) as EditResult.Applied).timeline
        val full = graph.full(t, profile)
        assertThat(full.sequences).hasSize(2)
        assertThat(full.sequences[0].trackTypes).containsExactly(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
        assertThat(full.sequences[1].editedMediaItems.single().mediaItem.clippingConfiguration.endPositionUs).isEqualTo(40_000_000L)
        val audio = graph.audio(t)
        assertThat(audio.sequences[0].editedMediaItems.all { it.removeVideo }).isTrue()
        // Volume, then one mixer format (issue #66).
        assertThat(audio.sequences[0].editedMediaItems.all { it.effects.audioProcessors.size == 2 }).isTrue()
        assertThat(graph.audio(base).sequences).hasSize(1)
    }

    @Test
    fun `fit and fill use different layouts and looks map to effects`() {
        assertThat(RenderGraph.canvasTransform(Canvas(fit = Fit.FILL), profile)).isNotNull()
        assertThat(RenderGraph.canvasTransform(Canvas(fit = Fit.FIT), profile)).isNotNull()
        assertThat(Looks.effects(null)).isEmpty()
        assertThat(Looks.effects(Look(Looks.WARM, 0f))).isEmpty()
        for (p in Looks.presets) assertThat(Looks.effects(Look(p, 0.5f))).isNotEmpty()
        assertThrows(IllegalArgumentException::class.java) { Looks.effects(Look("sepia", 0.5f)) }
        val copy = graph.compatibilityCopy(SourceId("s4"), profile)
        assertThat(copy.sequences.single().trackTypes).containsExactly(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO)
    }

    @Test
    fun `every item declares its source duration, as the editor preview requires`() {
        // CompositionPlayer rejects items whose durationUs is unset; this crashed the editor in preview 0.1.14.
        val t = (editor.setMusic(base, MusicTrack(SourceId("m"))) as EditResult.Applied).timeline
        val p = plan(t)
        val compositions = listOf(graph.full(t, profile), graph.audio(t), graph.compatibilityCopy(SourceId("s0"), profile)) +
            p.sections.map { graph.section(t, it, profile) }
        for (c in compositions) for (seq in c.sequences) for (item in seq.editedMediaItems) {
            assertThat(item.durationUs).isNotEqualTo(C.TIME_UNSET)
        }
        assertThat(graph.full(t, profile).sequences[0].editedMediaItems.map { it.durationUs })
            .containsExactly(7_000_000L, 8_000_000L, 9_000_000L, 8_000_000L, 8_000_000L).inOrder()
        // Music ends where the song ends, not past it.
        val shortSong = (editor.setMusic(base, MusicTrack(SourceId("m"), sourceStartUs = 50_000_000)) as EditResult.Applied).timeline
        assertThat(graph.full(shortSong, profile).sequences[1].editedMediaItems.single().mediaItem.clippingConfiguration.endPositionUs)
            .isEqualTo(60_000_000L)
    }

    private fun targetRate(effect: androidx.media3.common.Effect): Float =
        FrameDropEffect::class.java.getDeclaredField("targetFrameRate").apply { isAccessible = true }.getFloat(effect)

    /** Clip 0 is 60 fps, 1 is 30 fps, 2 is a variable-rate camera clip, 3 and 4 have no measurement. */
    private val rates = mapOf(SourceId("s0") to 60f, SourceId("s1") to 30f, SourceId("s2") to 29.9f)
    private val measured = RenderGraph({ Uri.parse("file:///${it.value}.mp4") }, { sources.getValue(it).durationUs }, frameRates = { rates[it] })

    private fun drops(effects: List<androidx.media3.common.Effect>) = effects.filterIsInstance<FrameDropEffect>()

    @Test
    fun `export drops frames only for clips recorded faster than the project (issue 54)`() {
        val p = plan(base)
        for (section in p.sections) {
            val item = measured.section(base, section, profile).sequences.single().editedMediaItems.single()
            val effects = item.effects.videoEffects
            if (section.inputs.single().sourceId == SourceId("s0")) {
                assertThat(effects.first()).isInstanceOf(FrameDropEffect::class.java)
                assertThat(targetRate(effects.first())).isEqualTo(30f)
                assertThat(drops(effects)).hasSize(1)
            } else {
                // 30 fps input lost one frame per section with the effect applied (CI, 1,188 of 1,200).
                assertThat(drops(effects)).isEmpty()
            }
        }
        val fallback = measured.full(base, profile, forExport = true).sequences[0].editedMediaItems
        assertThat(fallback.map { drops(it.effects.videoEffects).size }).containsExactly(1, 0, 0, 0, 0).inOrder()
    }

    @Test
    fun `the preview keeps every frame`() {
        val preview = measured.full(base, profile).sequences[0].editedMediaItems
        assertThat(preview.all { drops(it.effects.videoEffects).isEmpty() }).isTrue()
    }

    @Test
    fun `without a measured rate nothing is dropped`() {
        val p = plan(base)
        assertThat(p.sections.all { drops(graph.section(base, it, profile).sequences.single().editedMediaItems.single().effects.videoEffects).isEmpty() }).isTrue()
    }

    @Test
    fun `frame dropping follows the project rate`() {
        val ntsc = base.copy(rate = app.rakho.domain.time.FrameRate(30000, 1001))
        val effect = measured.full(ntsc, profile, forExport = true).sequences[0].editedMediaItems[0].effects.videoEffects.first()
        assertThat(targetRate(effect)).isWithin(0.001f).of(29.97f)
        // Just above a 29.97 project is still within the margin.
        val near = RenderGraph({ Uri.parse("file:///${it.value}.mp4") }, { sources.getValue(it).durationUs }, frameRates = { 31f })
        assertThat(drops(near.full(ntsc, profile, forExport = true).sequences[0].editedMediaItems[0].effects.videoEffects)).isEmpty()
    }

    /** Clip 1 (source s1) is HDR; the rest are SDR. */
    private val hdr = RenderGraph({ Uri.parse("file:///${it.value}.mp4") }, { sources.getValue(it).durationUs }, isHdr = { it == SourceId("s1") })

    @Test
    fun `HDR clips are tone-mapped to SDR with OpenGL in every export composition (issue 65)`() {
        val toneMap = androidx.media3.transformer.Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL
        val keep = androidx.media3.transformer.Composition.HDR_MODE_KEEP_HDR
        for (section in plan(base).sections) {
            val hdrClip = section.inputs.single().sourceId == SourceId("s1")
            assertThat(hdr.section(base, section, profile).hdrMode).isEqualTo(if (hdrClip) toneMap else keep)
        }
        assertThat(hdr.full(base, profile, forExport = true).hdrMode).isEqualTo(toneMap)
        assertThat(hdr.compatibilityCopy(SourceId("s1"), profile).hdrMode).isEqualTo(toneMap)
        assertThat(hdr.compatibilityCopy(SourceId("s0"), profile).hdrMode).isEqualTo(keep)
    }

    @Test
    fun `SDR projects and the preview keep Media3's default`() {
        val keep = androidx.media3.transformer.Composition.HDR_MODE_KEEP_HDR
        assertThat(plan(base).sections.map { graph.section(base, it, profile).hdrMode }.toSet()).containsExactly(keep)
        assertThat(graph.full(base, profile, forExport = true).hdrMode).isEqualTo(keep)
        assertThat(hdr.full(base, profile).hdrMode).isEqualTo(keep)
    }

    /** Runs Media3's own configure() through a chain, as the audio graph does; inactive steps pass through. */
    private fun outputOf(chain: List<androidx.media3.common.audio.AudioProcessor>, sampleRate: Int, channels: Int): Pair<Int, Int> {
        var format = androidx.media3.common.audio.AudioProcessor.AudioFormat(sampleRate, channels, C.ENCODING_PCM_16BIT)
        for (p in chain) {
            val out = p.configure(format)
            if (p.isActive) format = out
        }
        return format.sampleRate to format.channelCount
    }

    @Test
    fun `every clip's audio reaches the mixer as 48 kHz stereo, whatever it was (issue 66)`() {
        // The formats phones and messengers deliver. A change between clips made Media3 reconfigure
        // its audio input mid-sequence, which failed with a 0.1 s clip on both emulators.
        for ((rate, channels) in listOf(44_100 to 1, 48_000 to 6, 44_100 to 2, 48_000 to 2, 32_000 to 1, 48_000 to 4)) {
            assertThat(outputOf(RenderGraph.audioChain(0.8f), rate, channels)).isEqualTo(48_000 to 2)
        }
    }

    @Test
    fun `mono and stereo keep their level, 5_1 is downmixed with constant power`() {
        val mix = RenderGraph.gain(1f) as androidx.media3.common.audio.ChannelMixingAudioProcessor
        val matrices = androidx.media3.common.audio.ChannelMixingAudioProcessor::class.java.getDeclaredField("matrixByInputChannelCount")
            .apply { isAccessible = true }.get(mix) as android.util.SparseArray<*>
        val mono = matrices.get(1) as androidx.media3.common.audio.ChannelMixingMatrix
        assertThat(mono.getMixingCoefficient(0, 0)).isEqualTo(1f)
        assertThat(mono.getMixingCoefficient(0, 1)).isEqualTo(1f)
        val five = matrices.get(6) as androidx.media3.common.audio.ChannelMixingMatrix
        assertThat(five.outputChannelCount).isEqualTo(2)
        assertThat(five.getMixingCoefficient(0, 0)).isEqualTo(1f) // front left to left
        assertThat(five.getMixingCoefficient(2, 0)).isWithin(1e-4f).of(0.7071f) // centre at -3 dB
    }

    /** The stereo gain an item's first audio processor applies to a stereo input. */
    private fun gainOf(item: androidx.media3.transformer.EditedMediaItem): Float {
        val mix = item.effects.audioProcessors.first() as androidx.media3.common.audio.ChannelMixingAudioProcessor
        val matrices = androidx.media3.common.audio.ChannelMixingAudioProcessor::class.java.getDeclaredField("matrixByInputChannelCount")
            .apply { isAccessible = true }.get(mix) as android.util.SparseArray<*>
        return (matrices.get(2) as androidx.media3.common.audio.ChannelMixingMatrix).getMixingCoefficient(0, 0)
    }

    @Test
    fun `preview and export apply the same mute and volume to each clip (issue 35)`() {
        val ids = base.clips.map { it.id }
        var t = (editor.setVolume(base, ids[0], 1.5f, muted = false) as EditResult.Applied).timeline
        t = (editor.setVolume(t, ids[1], 0.8f, muted = true) as EditResult.Applied).timeline
        val preview = graph.full(t, profile).sequences[0].editedMediaItems
        val export = graph.audio(t).sequences[0].editedMediaItems
        for (items in listOf(preview, export)) {
            assertThat(gainOf(items[0])).isEqualTo(1.5f)
            assertThat(gainOf(items[1])).isEqualTo(0f)
            assertThat(gainOf(items[2])).isEqualTo(1f)
        }
        assertThat(RenderGraph.clipGain(t.clips[1])).isEqualTo(0f)
    }

    @Test
    fun `a muted clip still reaches the mixer in the mixer's format, silent`() {
        assertThat(outputOf(RenderGraph.audioChain(0f), 44_100, 6)).isEqualTo(48_000 to 2)
        val mix = RenderGraph.gain(0f) as androidx.media3.common.audio.ChannelMixingAudioProcessor
        val matrices = androidx.media3.common.audio.ChannelMixingAudioProcessor::class.java.getDeclaredField("matrixByInputChannelCount")
            .apply { isAccessible = true }.get(mix) as android.util.SparseArray<*>
        assertThat((1..6).all { (matrices.get(it) as androidx.media3.common.audio.ChannelMixingMatrix).isZero }).isTrue()
    }

    @Test
    fun `a clip without an audio track is silence of its exact length in the mix (issue 66)`() {
        // Clip 3 (source s2, 9 s) has no audio track, like a screen recording.
        val silent = RenderGraph({ Uri.parse("file:///${it.value}.mp4") }, { sources.getValue(it).durationUs }, hasAudio = { it != SourceId("s2") })
        val items = silent.audio(base).sequences[0].editedMediaItems
        assertThat(items).hasSize(5)
        assertThat(items.map { it.mediaItem.localConfiguration?.uri?.toString() }).doesNotContain("file:///s2.mp4")
        assertThat(items[2].durationUs).isEqualTo(9_000_000L)
        // The clips around it still read their own audio.
        assertThat(items[1].mediaItem.localConfiguration!!.uri.toString()).isEqualTo("file:///s1.mp4")
        assertThat(items[3].mediaItem.localConfiguration!!.uri.toString()).isEqualTo("file:///s3.mp4")
    }
}
