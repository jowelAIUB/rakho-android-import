package app.rakho.domain.render

import app.rakho.domain.DhakaDiaries
import app.rakho.domain.applied
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Fit
import app.rakho.domain.model.Look
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RenderPlanTest {
    private val editor = DhakaDiaries.editor()
    private val base = DhakaDiaries.timeline(editor)
    private val profile = OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16)
    private val planner = RenderPlanner("test-1")

    private fun plan(t: Timeline = base, sources: Map<SourceId, SourceInfo> = DhakaDiaries.sources, p: OutputProfile = profile) =
        (planner.plan(t, sources, p) as PlanResult.Ready).plan

    private fun committed(plan: RenderPlan, indices: Iterable<Int>, config: String = "cfg") = indices.map {
        val s = plan.sections[it]
        CommittedSection(it, s.range, s.digest, "sha-$it", 1000, config)
    }

    @Test
    fun `profiles derive even output sizes from quality and aspect`() {
        assertThat(profile.width to profile.height).isEqualTo(1080 to 1920)
        assertThat(profile.videoBitrate).isEqualTo(12_000_000)
        val square = OutputProfile.of(Quality.P720, Aspect.SQUARE_1_1)
        assertThat(square.width to square.height).isEqualTo(720 to 720)
        val portrait45 = OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_4_5)
        assertThat(portrait45.width to portrait45.height).isEqualTo(1080 to 1350)
        val wide = OutputProfile.of(Quality.P1080, Aspect.LANDSCAPE_16_9)
        assertThat(wide.width to wide.height).isEqualTo(1920 to 1080)
    }

    @Test
    fun `smaller file keeps the size and halves the bitrate with HEVC`() {
        val small = OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16, smaller = true)
        assertThat(small.width to small.height).isEqualTo(1080 to 1920)
        assertThat(small.videoMime).isEqualTo(OutputProfile.HEVC)
        assertThat(small.videoBitrate).isEqualTo(6_000_000)
        assertThat(small.id).isEqualTo("1080x1920-30fps-hevc")
        assertThat(profile.videoMime).isEqualTo(OutputProfile.AVC)
        // 720p's 2.67 Mbps would halve below a watchable rate: held at the floor.
        val small720 = OutputProfile.of(Quality.P720, Aspect.SQUARE_1_1, smaller = true)
        assertThat(small720.videoBitrate).isEqualTo(OutputProfile.HEVC_MIN_BITRATE)
        assertThat(OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16, smaller = true).videoBitrate)
            .isLessThan(OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16).videoBitrate)
    }

    @Test
    fun `the fixture plans sections of at most 120 frames that never cross a cut`() {
        val p = plan()
        assertThat(p.totalFrames).isEqualTo(1200)
        val bounds = listOf(0L, 120, 210, 240, 360, 450, 480, 600, 720, 840, 960, 1080, 1200)
        assertThat(p.sections.map { it.range }).isEqualTo(bounds.zipWithNext { a, b -> FrameRange(a, b) })
        assertThat(p.sections.all { it.inputs.size == 1 && it.range.length <= 120 }).isTrue()
        assertThat(p.sectionAt(1020)!!.index).isEqualTo(10)
        assertThat(p.sections[2].inputs.single().sourceStartUs).isEqualTo(0) // clip 2 starts at frame 210
        assertThat(p.sections[3].inputs.single().sourceStartUs).isEqualTo(1_000_000)
        assertThat(p.sections.map { it.digest }.toSet()).hasSize(12)
    }

    @Test
    fun `a final partial section covers the remaining frames`() {
        val t = editor.trim(base, base.clips[4].id, 0, 200).applied()
        val p = plan(t)
        assertThat(p.sections.last().range).isEqualTo(FrameRange(1080, 1160))
    }

    @Test
    fun `planning is blocked by a missing source or a frame rate mismatch`() {
        val missing = DhakaDiaries.sources.filterKeys { it.value != "src-3" }
        val r = planner.plan(base, missing, profile) as PlanResult.Blocked
        assertThat(r.problems).containsExactly(PlanProblem.MissingSource(SourceId("src-3")))
        val r2 = planner.plan(base, DhakaDiaries.sources, profile.copy(rate = FrameRate(60))) as PlanResult.Blocked
        assertThat(r2.problems.single()).isInstanceOf(PlanProblem.RateMismatch::class.java)
        assertThat(planner.plan(Timeline(), emptyMap(), profile)).isEqualTo(PlanResult.Blocked(listOf(PlanProblem.EmptyTimeline)))
    }

    @Test
    fun `failure at 34 seconds reuses every section before 32 seconds`() {
        val p = plan()
        val report = SectionReuse.decide(p, committed(p, 0..9)) { FileCheck.OK }
        assertThat(report.reusable).isEqualTo((0..9).toList())
        assertThat(report.toRender).containsExactly(10, 11).inOrder()
        assertThat(report.reusableFrames).isEqualTo(960)
        assertThat(report.reusableFraction).isEqualTo(0.8)
    }

    @Test
    fun `changing the first caption invalidates only overlapping sections`() {
        val withCaption = editor.addCaption(base, FrameRange(0, 150), "পুরান ঢাকার আকাশে").applied()
        val p = plan(withCaption)
        val edited = editor.updateCaption(withCaption, withCaption.captions.single().id, FrameRange(0, 150), "পুরান ঢাকা",
            withCaption.captions.single().style).applied()
        val report = SectionReuse.decide(plan(edited), committed(p, 0..11)) { FileCheck.OK }
        assertThat(report.invalid).isEqualTo(mapOf(0 to InvalidReason.DEPENDENCIES_CHANGED, 1 to InvalidReason.DEPENDENCIES_CHANGED))
        assertThat(report.reusable).isEqualTo((2..11).toList())
    }

    @Test
    fun `changing resolution or renderer invalidates every section`() {
        val p = plan()
        val p720 = plan(p = OutputProfile.of(Quality.P720, Aspect.PORTRAIT_9_16))
        assertThat(SectionReuse.decide(p720, committed(p, 0..11)) { FileCheck.OK }.reusable).isEmpty()
        val newRenderer = (RenderPlanner("test-2").plan(base, DhakaDiaries.sources, profile) as PlanResult.Ready).plan
        assertThat(SectionReuse.decide(newRenderer, committed(p, 0..11)) { FileCheck.OK }.reusable).isEmpty()
        val fit = plan(base.copy(canvas = Canvas(fit = Fit.FIT)))
        assertThat(SectionReuse.decide(fit, committed(p, 0..11)) { FileCheck.OK }.reusable).isEmpty()
    }

    @Test
    fun `a job-only compatibility copy of clip 5 keeps everything before 32 seconds`() {
        val p = plan()
        val copy = DhakaDiaries.sources.toMutableMap()
        copy[SourceId("src-5")] = copy.getValue(SourceId("src-5")).copy(contentDigest = "compat-copy")
        val report = SectionReuse.decide(plan(sources = copy), committed(p, 0..11)) { FileCheck.OK }
        assertThat(report.reusable).isEqualTo((0..9).toList())
        assertThat(report.invalid.keys).containsExactly(10, 11)
    }

    @Test
    fun `a new cut invalidates the sections from that cut onwards`() {
        val p = plan()
        val split = editor.split(base, 1020).applied()
        val report = SectionReuse.decide(plan(split), committed(p, 0..11)) { FileCheck.OK }
        // Sections are matched by index within one job. A job pins one revision, so its cuts never
        // move; an edit that adds a cut creates a new revision and a new job. Here, as a
        // cross-revision illustration, everything before the new cut stays reusable.
        assertThat(report.reusable).isEqualTo((0..9).toList())
        assertThat(report.invalid).isEqualTo(mapOf(10 to InvalidReason.RANGE_CHANGED, 11 to InvalidReason.RANGE_CHANGED))
        // Clip IDs alone never change a digest.
        val renamed = base.copy(clips = base.clips.map { it.copy(id = app.rakho.domain.model.ClipId("x" + it.id.value)) })
        assertThat(SectionReuse.decide(plan(renamed), committed(p, 0..11)) { FileCheck.OK }.reusable).hasSize(12)
    }

    @Test
    fun `a look on clip 3 invalidates the sections that show clip 3`() {
        val p = plan()
        val looked = editor.setLook(base, base.clips[2].id, Look("warm", 0.4f), allClips = false).applied() // 450..719
        val report = SectionReuse.decide(plan(looked), committed(p, 0..11)) { FileCheck.OK }
        assertThat(report.invalid.keys).containsExactly(5, 6, 7) // [450,480) [480,600) [600,720)
    }

    @Test
    fun `switching the shown caption language re-renders only sections with captions`() {
        val captioned = editor.addCaption(base, FrameRange(100, 200), "Good morning").applied() // sections 0 [0,120) and 1 [120,210)
        val es = editor.setTranslations(captioned, "es", emptyMap()).applied()
        val translated = editor.setCaptionText(editor.setShownLanguage(es, "es").applied(), es.captions.single().id, "Buenos días").applied()
        val p = plan(captioned)
        val report = SectionReuse.decide(plan(translated), committed(p, 0..11)) { FileCheck.OK }
        assertThat(report.invalid.keys).containsExactly(0, 1)
        // Adding a language without showing it changes nothing that is burned in.
        assertThat(SectionReuse.decide(plan(es), committed(p, 0..11)) { FileCheck.OK }.reusable).hasSize(12)
    }

    @Test
    fun `music and volume do not change video sections but change the audio digest`() {
        val music = SourceInfo(SourceId("music"), 60_000_000, hasVideo = false, contentDigest = "m")
        val sources = DhakaDiaries.sources + (music.id to music)
        val e = DhakaDiaries.editor(mapOf(music.id to music))
        val p = plan(sources = sources)
        val withMusic = e.setMusic(base, MusicTrack(music.id)).applied()
        val p2 = plan(withMusic, sources)
        assertThat(p2.sections.map { it.digest }).isEqualTo(p.sections.map { it.digest })
        assertThat(p2.audioDigest).isNotEqualTo(p.audioDigest)
    }

    @Test
    fun `unverified source identity disables reuse`() {
        val unverified = DhakaDiaries.sources.mapValues { (k, v) -> if (k.value == "src-2") v.copy(contentDigest = null) else v }
        val p = plan(sources = unverified)
        val report = SectionReuse.decide(p, committed(p, 0..11)) { FileCheck.OK }
        assertThat(report.invalid.filterValues { it == InvalidReason.IDENTITY_UNVERIFIED }.keys).containsExactly(2, 3, 4)
    }

    @Test
    fun `missing or corrupt files are rendered again`() {
        val p = plan()
        val report = SectionReuse.decide(p, committed(p, 0..9)) {
            when (it.index) { 3 -> FileCheck.CHECKSUM_MISMATCH; 5 -> FileCheck.MISSING; else -> FileCheck.OK }
        }
        assertThat(report.invalid).isEqualTo(mapOf(3 to InvalidReason.CHECKSUM_MISMATCH, 5 to InvalidReason.FILE_MISSING))
        assertThat(report.toRender).containsExactly(3, 5, 10, 11).inOrder()
    }

    @Test
    fun `assembly requires every section and one codec configuration`() {
        val p = plan()
        assertThat(Assembly.check(p, committed(p, 0..9))).isEqualTo(AssemblyCheck.Incomplete(listOf(10, 11)))
        assertThat(Assembly.check(p, committed(p, 0..11))).isEqualTo(AssemblyCheck.Ready)
        val mixed = committed(p, 0..11).mapIndexed { i, c -> if (i == 11) c.copy(codecConfigDigest = "other") else c }
        assertThat(Assembly.check(p, mixed)).isInstanceOf(AssemblyCheck.FullRenderRequired::class.java)
        val stale = committed(p, 0..11).mapIndexed { i, c -> if (i == 4) c.copy(digest = "old") else c }
        assertThat(Assembly.check(p, stale)).isInstanceOf(AssemblyCheck.FullRenderRequired::class.java)
    }

    @Test
    fun `cuts on a 4-second mark and one-frame clips make no empty sections`() {
        // Clip lengths 120 (cut lands on the grid), 1 (one-frame clip) and 241 (runs past two marks).
        val t = Timeline(clips = listOf(120L, 1L, 241L).mapIndexed { i, f ->
            app.rakho.domain.model.Clip(app.rakho.domain.model.ClipId("k$i"), SourceId("src-${i + 1}"), 0, f)
        })
        val p = plan(t)
        assertThat(p.sections.map { it.range }).containsExactly(
            FrameRange(0, 120), FrameRange(120, 121), FrameRange(121, 240), FrameRange(240, 360), FrameRange(360, 362),
        ).inOrder()
        assertThat(p.sections.none { it.range.isEmpty }).isTrue()
    }
}
