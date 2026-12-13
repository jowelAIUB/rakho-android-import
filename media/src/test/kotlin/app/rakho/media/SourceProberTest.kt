package app.rakho.media

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import app.rakho.domain.model.SourceId
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Frame rate measured from real files' picture times (issue #54). */
@RunWith(RobolectricTestRunner::class)
class SourceProberTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val prober = SourceProber(ApplicationProvider.getApplicationContext())

    @Before
    fun fixture() = Fixture.require()

    private fun rate(file: File): Float? = runBlocking {
        (prober.probe(SourceId("s"), Uri.fromFile(file)) as ProbeResult.Readable).info.frameRate
    }

    /** Encodes a test pattern with ffmpeg; [filter] shapes the frame timing. */
    private fun clip(name: String, fps: Int, seconds: Int, vararg filter: String): File {
        val out = tmp.root.resolve(name)
        val p = ProcessBuilder(listOf("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x284:rate=$fps:duration=$seconds") +
            filter.toList() + listOf("-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", out.path)).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        check(p.waitFor() == 0) { log }
        return out
    }

    @Test
    fun `a 30 fps clip measures 30`() {
        assertThat(rate(File(Fixture.dir, "clip1-avc.mp4"))).isWithin(0.05f).of(30f)
    }

    @Test
    fun `a 60 fps clip measures 60`() {
        assertThat(rate(clip("60.mp4", 60, 4))).isWithin(0.1f).of(60f)
    }

    @Test
    fun `a variable-rate camera clip measures just under 30`() {
        // Every 29th frame missing, real times kept: ~28.97 fps.
        val r = rate(clip("vfr.mp4", 30, 4, "-vf", "select='not(eq(mod(n\\,29)\\,7))'", "-fps_mode", "vfr"))!!
        assertThat(r).isLessThan(30f)
        assertThat(r).isGreaterThan(28f)
    }

    @Test
    fun `an audio-only file has no frame rate`() {
        assertThat(rate(File(Fixture.dir, "music.m4a"))).isNull()
    }
}
