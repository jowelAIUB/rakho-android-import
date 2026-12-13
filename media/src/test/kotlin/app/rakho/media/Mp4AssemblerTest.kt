package app.rakho.media

import androidx.test.core.app.ApplicationProvider
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.time.FrameRate
import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Assembles real H.264 sections and a continuous AAC mix with the production assembler and
 * checks the result with the independent frame/flash/click verifier.
 */
@RunWith(RobolectricTestRunner::class)
class Mp4AssemblerTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rate = FrameRate.FPS_30

    @Before
    fun fixture() = Fixture.require()

    private fun sections(order: List<Int> = (0..9).toList()) =
        order.mapIndexed { slot, i -> SectionFile(Fixture.section(i), slot * 120L, 120) }

    @Test
    fun `assembled sections pass the full verifier`() {
        val out = tmp.newFile("assembled.mp4")
        val report = Mp4Assembler(context).assemble(sections(), java.io.File(Fixture.rescue, "mix.m4a"), rate, 1200, out)
        assertThat(report.videoSamples).isEqualTo(1200)
        assertThat(report.audioEncoderDelaySamples).isEqualTo(1024)
        val (code, output) = Fixture.verify(out)
        assertThat(output).contains("PASS")
        assertThat(code).isEqualTo(0)
    }

    @Test
    fun `the priming correction removes a 21 ms audio lead`() {
        // Control experiment: the same join without the encoder-delay shift. 1,024 samples at
        // 48 kHz is 21.3 ms, under the one-frame gate, so compare the measured offsets directly.
        val mix = java.io.File(Fixture.rescue, "mix.m4a")
        val corrected = tmp.newFile("corrected.mp4").also { Mp4Assembler(context).assemble(sections(), mix, rate, 1200, it) }
        val raw = tmp.newFile("raw.mp4").also { Mp4Assembler(context).assembleWithoutPrimingCorrection(sections(), mix, rate, 1200, it) }
        val good = meanOffsetMs(corrected)
        val bad = meanOffsetMs(raw)
        assertThat(kotlin.math.abs(good)).isLessThan(3.0)
        assertThat(bad - good).isWithin(3.0).of(21.3)
    }

    private fun meanOffsetMs(file: java.io.File): Double {
        val json = java.io.File(file.path + ".json")
        Fixture.verify(file, "--json", json.path)
        val text = json.readText()
        return Regex("\"mean\": (-?[0-9.]+)").find(text.substringAfter("av_offset_ms"))!!.groupValues[1].toDouble()
    }

    @Test
    fun `swapped sections assemble but fail verification`() {
        val out = tmp.newFile("swapped.mp4")
        Mp4Assembler(context).assemble(sections(listOf(0, 1, 3, 2, 4, 5, 6, 7, 8, 9)), java.io.File(Fixture.rescue, "mix.m4a"), rate, 1200, out)
        val (code, output) = Fixture.verify(out)
        assertThat(code).isEqualTo(1)
        assertThat(output).contains("index 360 after 239")
    }

    @Test
    fun `a gap in the sections is refused before writing`() {
        val gap = sections().filterNot { it.startFrame == 480L }
        val e = assertThrows(AssemblyException::class.java) {
            Mp4Assembler(context).assemble(gap, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1200, tmp.newFile())
        }
        assertThat(e.reason).isEqualTo(AssemblyException.Reason.GAP)
    }

    @Test
    fun `a section claiming the wrong length is refused`() {
        val wrong = sections().toMutableList().apply { this[9] = this[9].copy(frames = 119) }
        val e = assertThrows(AssemblyException::class.java) {
            Mp4Assembler(context).assemble(wrong, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1199, tmp.newFile())
        }
        assertThat(e.reason).isEqualTo(AssemblyException.Reason.FRAME_MISMATCH)
    }

    @Test
    fun `section verifier accepts real sections and rejects a wrong range length`() {
        val profile = OutputProfile(width = 270, height = 480, videoBitrate = 1_000_000)
        val verifier = SectionVerifier(context)
        val ok = verifier.check(Fixture.section(8), 120, profile)
        assertThat(ok).isInstanceOf(SectionCheck.Valid::class.java)
        // 120 pictures cannot fill fewer frames; one frame more is camera-style variable rate (below).
        assertThat(verifier.check(Fixture.section(8), 119, profile)).isEqualTo(SectionCheck.Invalid("120 pictures for 119 frames"))
        assertThat(verifier.check(Fixture.section(8), 121, profile)).isInstanceOf(SectionCheck.Valid::class.java)
        assertThat(verifier.check(Fixture.section(8), 140, profile)).isInstanceOf(SectionCheck.Invalid::class.java)
        assertThat(verifier.check(Fixture.section(8), 120, profile.copy(width = 272))).isInstanceOf(SectionCheck.Invalid::class.java)
        // Same encoder settings give the same codec configuration in every section.
        val configs = (0..9).map { (verifier.check(Fixture.section(it), 120, profile) as SectionCheck.Valid).codecConfigDigest }.toSet()
        assertThat(configs).hasSize(1)
    }

    @Test
    fun `a torn section file is rejected by the store and leaves no committed file`() {
        val root = tmp.newFolder("store")
        val store = SectionStore(root, SectionVerifier(context))
        val profile = OutputProfile(width = 270, height = 480, videoBitrate = 1_000_000)
        val plan = app.rakho.domain.render.SectionPlan(3, app.rakho.domain.time.FrameRange(360, 480), emptyList(), emptyList(), "digest")
        val bytes = Fixture.section(3).readBytes()
        store.partFile("job", 3).writeBytes(bytes.copyOf(bytes.size / 2))
        val torn = store.commit("job", plan, profile)
        assertThat(torn).isInstanceOf(SectionStore.CommitResult.Rejected::class.java)
        assertThat(store.jobDir("job").list()).isEmpty()

        store.partFile("job", 3).writeBytes(bytes)
        val ok = store.commit("job", plan, profile) as SectionStore.CommitResult.Committed
        assertThat(store.jobDir("job").list()).asList().containsExactly("section-003.mp4")
        // Reconcile after a restart: an orphan .part is removed; a corrupted committed file is detected.
        store.partFile("job", 4).writeBytes(bytes)
        val checks = store.reconcile("job", mapOf(ok.fileName to ok.section))
        assertThat(checks[3]).isEqualTo(app.rakho.domain.render.FileCheck.OK)
        assertThat(store.jobDir("job").list()).asList().containsExactly("section-003.mp4")
        store.file("job", ok.fileName).appendBytes(byteArrayOf(1))
        assertThat(store.reconcile("job", mapOf(ok.fileName to ok.section))[3]).isEqualTo(app.rakho.domain.render.FileCheck.CHECKSUM_MISMATCH)
    }

    /**
     * Rewrites a real section with its picture times stretched by [num]/[den], as a camera
     * recording slightly below 30 fps produces: the same H.264 pictures, fewer per second.
     */
    private fun stretched(source: java.io.File, num: Long, den: Long): java.io.File {
        val out = tmp.newFile("stretched-${source.name}")
        val muxer = androidx.media3.muxer.Mp4Muxer.Builder(androidx.media3.muxer.SeekableMuxerOutput.of(java.io.FileOutputStream(out))).build()
        TrackReader.open(context, source, "video/").use { r ->
            val track = muxer.addTrack(r.format)
            val buffer = java.nio.ByteBuffer.allocateDirect(4 shl 20)
            var last = 0L
            while (true) {
                val size = r.read(buffer)
                if (size < 0) break
                last = maxOf(last, r.sampleTimeUs * num / den)
                muxer.writeSampleData(track, buffer, androidx.media3.muxer.BufferInfo(r.sampleTimeUs * num / den, size,
                    if (r.isSync) androidx.media3.common.C.BUFFER_FLAG_KEY_FRAME else 0))
                r.advance()
            }
            muxer.writeSampleData(track, java.nio.ByteBuffer.allocateDirect(0),
                androidx.media3.muxer.BufferInfo(last + 33_333 * num / den, 0, androidx.media3.common.C.BUFFER_FLAG_END_OF_STREAM))
        }
        muxer.close()
        return out
    }

    /** Presentation times of the video track, sorted. */
    private fun videoTimes(file: java.io.File): List<Long> = TrackReader.open(context, file, "video/").use { r ->
        buildList {
            while (!r.ended && r.sampleTimeUs != -1L) { add(r.sampleTimeUs); r.advance() }
        }.sorted()
    }

    @Test
    fun `variable frame rate camera footage verifies and assembles with one held frame (issue 52)`() {
        // The tester's failure: a 4-second section held 119 pictures, not 120. Here: 120 real
        // pictures (with B-frames) spread over 121 frames.
        val profile = OutputProfile(width = 270, height = 480, videoBitrate = 1_000_000)
        val vfr = stretched(Fixture.section(4), 121, 120)
        assertThat(SectionVerifier(context).check(vfr, 121, profile)).isInstanceOf(SectionCheck.Valid::class.java)

        val parts = (0..9).map { i ->
            when {
                i < 4 -> SectionFile(Fixture.section(i), i * 120L, 120)
                i == 4 -> SectionFile(vfr, 480, 121)
                else -> SectionFile(Fixture.section(i), i * 120L + 1, 120)
            }
        }
        val out = tmp.newFile("vfr.mp4")
        val report = Mp4Assembler(context).assemble(parts, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1201, out)
        assertThat(report.videoSamples).isEqualTo(1200)
        assertThat(report.videoDurationUs).isEqualTo(rate.startUs(1201))

        // Every picture sits on a distinct frame of the project clock; exactly one frame is held.
        val times = videoTimes(out)
        assertThat(times).hasSize(1200)
        val frames = times.map { rate.nearestFrame(it) }
        assertThat(frames.toSet()).hasSize(1200)
        assertThat(times.zip(frames).all { (t, f) -> kotlin.math.abs(t - rate.startUs(f)) <= 1 }).isTrue()
        assertThat(frames.zipWithNext { a, b -> b - a }.count { it == 2L }).isEqualTo(1)
        assertThat(frames.first()).isEqualTo(0)
        assertThat(frames.last()).isEqualTo(1200)

        // The joined H.264 stream still decodes from start to end.
        val ffmpeg = ProcessBuilder("ffmpeg", "-v", "error", "-i", out.path, "-f", "null", "-").redirectErrorStream(true).start()
        val errors = ffmpeg.inputStream.bufferedReader().readText()
        assertThat(ffmpeg.waitFor()).isEqualTo(0)
        assertThat(errors.trim()).isEmpty()
    }

    @Test
    fun `the assembler refuses a section it cannot place, with the reason`() {
        val e = assertThrows(AssemblyException::class.java) {
            val parts = sections().toMutableList().apply { this[9] = SectionFile(Fixture.section(9), 1080, 140) }
            Mp4Assembler(context).assemble(parts, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1220, tmp.newFile())
        }
        assertThat(e.reason).isEqualTo(AssemblyException.Reason.FRAME_MISMATCH)
        assertThat(e.message).contains("no picture for 20 frames")
    }

    /**
     * A fixture section re-encoded as landscape pixels with a 90-degree display tag, as Transformer
     * writes it for encoders that state their limits for landscape only (issue #47).
     */
    private fun rotatedSection(i: Int): java.io.File {
        val land = tmp.root.resolve("land-$i.mp4")
        val out = tmp.root.resolve("rotated-$i.mp4")
        for (args in listOf(
            listOf("-i", Fixture.section(i).path, "-vf", "transpose=1", "-c:v", "libx264", "-preset", "veryfast", "-crf", "16",
                "-bf", "0", "-g", "120", "-pix_fmt", "yuv420p", "-an", land.path),
            listOf("-display_rotation", "90", "-i", land.path, "-c", "copy", out.path),
        )) {
            val p = ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y") + args).redirectErrorStream(true).start()
            val log = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { log }
        }
        return out
    }

    @Test
    fun `a rotated section verifies at the portrait size it displays, with its own configuration`() {
        val portrait = OutputProfile(width = 270, height = 480, videoBitrate = 1_000_000)
        val verifier = SectionVerifier(context)
        val rotated = verifier.check(rotatedSection(0), 120, portrait)
        assertThat(rotated).isInstanceOf(SectionCheck.Valid::class.java)
        // As landscape it is the wrong size.
        // As landscape it is the wrong size. (ffmpeg's display rotation 90 is counter-clockwise;
        // Android reports the same tag as 270 clockwise.)
        assertThat(verifier.check(rotatedSection(0), 120, portrait.copy(width = 480, height = 270)))
            .isEqualTo(SectionCheck.Invalid("size 480x270 rotated 270"))
        // Never joined with upright sections: the orientation is part of the configuration digest.
        val upright = verifier.check(Fixture.section(0), 120, portrait) as SectionCheck.Valid
        assertThat((rotated as SectionCheck.Valid).codecConfigDigest).isNotEqualTo(upright.codecConfigDigest)
    }

    @Test
    fun `rotated sections assemble into an export that displays upright and passes the verifier`() {
        val parts = (0..9).map { SectionFile(rotatedSection(it), it * 120L, 120) }
        val out = tmp.newFile("rotated-export.mp4")
        val report = Mp4Assembler(context).assemble(parts, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1200, out)
        assertThat(report.videoSamples).isEqualTo(1200)
        // The joined file keeps exactly the sections' own orientation tag.
        val sectionRotation = TrackReader.open(context, parts[0].file, "video/").use { it.format.rotationDegrees }
        assertThat(sectionRotation).isAnyOf(90, 270)
        assertThat(TrackReader.open(context, out, "video/").use { it.format.rotationDegrees }).isEqualTo(sectionRotation)
        val (code, output) = Fixture.verify(out)
        assertThat(output).contains("PASS")
        assertThat(output).contains("\"size\": \"270x480\"")
        assertThat(code).isEqualTo(0)
    }

    @Test
    fun `upright and rotated sections are never joined`() {
        val parts = (0..9).map { SectionFile(if (it == 5) rotatedSection(it) else Fixture.section(it), it * 120L, 120) }
        val e = assertThrows(AssemblyException::class.java) {
            Mp4Assembler(context).assemble(parts, java.io.File(Fixture.rescue, "mix.m4a"), rate, 1200, tmp.newFile())
        }
        assertThat(e.reason).isEqualTo(AssemblyException.Reason.CODEC_CONFIG_MISMATCH)
    }
}
