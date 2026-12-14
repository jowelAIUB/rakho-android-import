package app.rakho.media

import android.media.MediaCodecInfo.CodecProfileLevel
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EncoderUtil
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Issue #65: when an HDR clip can be exported as SDR, decided before rendering. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class HdrCapabilityTest {
    private val hevcHdr = (EncoderUtil.getCodecProfilesForHdrFormat("video/hevc", C.COLOR_TRANSFER_HLG) +
        EncoderUtil.getCodecProfilesForHdrFormat("video/hevc", C.COLOR_TRANSFER_ST2084)).toSet()

    @Test
    fun `Media3 lists HEVC Main10 as the HLG profile and HDR10 profiles for PQ`() {
        assertThat(EncoderUtil.getCodecProfilesForHdrFormat("video/hevc", C.COLOR_TRANSFER_HLG)).contains(CodecProfileLevel.HEVCProfileMain10)
        assertThat(hevcHdr).doesNotContain(CodecProfileLevel.HEVCProfileMain)
    }

    @Test
    fun `a Main10 decoder and GPU tone mapping convert HDR`() {
        assertThat(hdrConvertible(setOf(CodecProfileLevel.HEVCProfileMain, CodecProfileLevel.HEVCProfileMain10), hevcHdr, gpuToneMapping = true)).isTrue()
    }

    @Test
    fun `an 8-bit-only decoder cannot (the API 29 emulator, decoder init failed)`() {
        assertThat(hdrConvertible(setOf(CodecProfileLevel.HEVCProfileMain), hevcHdr, gpuToneMapping = true)).isFalse()
    }

    @Test
    fun `without GPU tone mapping it cannot (the API 36 emulator, shader program failed)`() {
        assertThat(hdrConvertible(setOf(CodecProfileLevel.HEVCProfileMain10), hevcHdr, gpuToneMapping = false)).isFalse()
    }

    @Test
    fun `SDR sources are never reported as HDR-unsupported`() {
        val caps = Capabilities(gpuToneMapping = { false })
        val sdr = app.rakho.domain.model.SourceInfo(app.rakho.domain.model.SourceId("s"), 1_000_000, 360, 640, videoMime = "video/avc")
        val report = caps.check(app.rakho.domain.render.OutputProfile(width = 360, height = 640, videoBitrate = 1_000_000), listOf(sdr))
        assertThat(report.hdrUnsupported).isEmpty()
    }

    @Test
    fun `an HDR source with no capable decoder is reported`() {
        val caps = Capabilities(gpuToneMapping = { true })
        val hdr = app.rakho.domain.model.SourceInfo(app.rakho.domain.model.SourceId("h"), 1_000_000, 360, 640, videoMime = "video/hevc", isHdr = true)
        val report = caps.check(app.rakho.domain.render.OutputProfile(width = 360, height = 640, videoBitrate = 1_000_000), listOf(hdr))
        // Robolectric's codec list has no HEVC Main10 decoder.
        assertThat(report.hdrUnsupported).containsExactly(hdr)
    }
}
