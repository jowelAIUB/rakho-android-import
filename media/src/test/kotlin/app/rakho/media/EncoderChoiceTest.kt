package app.rakho.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Issue #47: which encoder takes the output, and whether it must be encoded rotated. */
class EncoderChoiceTest {
    private val androidTenSoftware = EncoderFit("OMX.google.h264.encoder", asRequested = false, quarterTurned = true, hardware = false)
    private val hardware = EncoderFit("c2.mtk.avc.encoder", asRequested = true, quarterTurned = true, hardware = true)
    private val tiny = EncoderFit("tiny", asRequested = false, quarterTurned = false, hardware = false)

    @Test
    fun `an encoder that takes the size as asked keeps upright pixels`() {
        assertThat(chooseEncoder(listOf(hardware, androidTenSoftware), portrait = true)).isEqualTo(hardware to false)
    }

    @Test
    fun `upright wins even when a quarter-turned encoder comes first`() {
        assertThat(chooseEncoder(listOf(androidTenSoftware, hardware), portrait = true)).isEqualTo(hardware to false)
    }

    @Test
    fun `a portrait size taken only as landscape is encoded rotated`() {
        // Measured on the API 29 emulator: 720x1280 false, 1280x720 true (limits [16,1920]x[16,1088]).
        assertThat(chooseEncoder(listOf(tiny, androidTenSoftware), portrait = true)).isEqualTo(androidTenSoftware to true)
    }

    @Test
    fun `landscape output is never rotated to portrait`() {
        // Transformer can turn portrait frames to landscape for the encoder, not the reverse.
        assertThat(chooseEncoder(listOf(androidTenSoftware), portrait = false)).isNull()
    }

    @Test
    fun `no encoder for the size`() {
        assertThat(chooseEncoder(listOf(tiny), portrait = true)).isNull()
        assertThat(chooseEncoder(emptyList(), portrait = true)).isNull()
    }
}
