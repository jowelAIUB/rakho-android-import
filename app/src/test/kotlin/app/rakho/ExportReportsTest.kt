package app.rakho

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.rakho.diagnostics.ExportReports
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.render.OutputProfile
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
class ExportReportsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val profile = OutputProfile(width = 720, height = 1280, videoBitrate = 6_000_000)
    private val sources = listOf(
        SourceInfo(SourceId("a"), 7_000_000, width = 1920, height = 1080, rotationDegrees = 90, videoMime = "video/avc", audioMime = "audio/mp4a-latm"),
        SourceInfo(SourceId("b"), 3_000_000, width = 3840, height = 2160, videoMime = "video/hevc", isHdr = true, hasAudio = false),
    )

    private fun codecError() = RuntimeException("render failed: ENCODER (4001)",
        IllegalStateException("c2.mtk.avc.encoder configure failed for /storage/emulated/0/DCIM/Camera/VID_2026.mp4 content://media/external/video/42"))

    @Test
    fun `the report names the output, the encoder, every source format and the codec error`() {
        val text = ExportReports.format("0123456789abcdef", ExportReports.Context("section 2 of 5", profile, "c2.mtk.avc.encoder", sources, 240), codecError())
        assertThat(text).contains("Export 01234567: section 2 of 5")
        assertThat(text).contains("Output: ${profile.id}, video/avc, 6000 kbps")
        assertThat(text).contains("Encoder chosen: c2.mtk.avc.encoder")
        assertThat(text).contains("Frame: 240")
        assertThat(text).contains("Source 1: video/avc 1920x1080 rot 90, 7000 ms, audio audio/mp4a-latm")
        assertThat(text).contains("Source 2: video/hevc 3840x2160 rot 0 HDR, 3000 ms, audio none")
        assertThat(text).contains("java.lang.RuntimeException: render failed: ENCODER (4001)")
        assertThat(text).contains("Caused by: java.lang.IllegalStateException: c2.mtk.avc.encoder configure failed")
        assertThat(text).contains("at app.rakho.ExportReportsTest")
    }

    @Test
    fun `no media, paths or URIs reach the report`() {
        val text = ExportReports.format("job", ExportReports.Context("section 1 of 1", profile, null, sources), codecError())
        assertThat(text).doesNotContain("/storage")
        assertThat(text).doesNotContain("VID_2026")
        assertThat(text).doesNotContain("content://")
        assertThat(text).contains("<path>")
        assertThat(text).contains("Encoder chosen: none")
    }

    @Test
    fun `a report without an exception still describes the failure`() {
        val text = ExportReports.format("job", ExportReports.Context("ENCODER_UNAVAILABLE (720x1280) during checks", profile), null)
        assertThat(text).contains("ENCODER_UNAVAILABLE (720x1280) during checks")
        assertThat(text).doesNotContain("Caused by")
    }

    @Test
    fun `reports are kept per job and the newest ten survive`() {
        ExportReports.record(context, "job-1", ExportReports.Context("first"), IOException("disk"))
        assertThat(ExportReports.forJob(context, "job-1")).contains("first")
        assertThat(ExportReports.forJob(context, "job-2")).isNull()
        ExportReports.record(context, "job-1", ExportReports.Context("second"))
        assertThat(ExportReports.forJob(context, "job-1")).contains("second")

        val dir = java.io.File(context.filesDir, "export-reports")
        for (i in 0 until 15) {
            ExportReports.record(context, "bulk-$i", ExportReports.Context("n$i"))
            dir.listFiles()!!.forEach { if (it.name == "bulk-$i.txt") it.setLastModified(1_000_000L + i * 1000) }
        }
        assertThat(dir.listFiles()!!.size).isAtMost(10)
        assertThat(ExportReports.forJob(context, "bulk-14")).isNotNull()
    }

    @Test
    fun `a job id cannot escape the reports folder`() {
        ExportReports.record(context, "../../shared_prefs/x", ExportReports.Context("odd id"))
        assertThat(java.io.File(context.filesDir, "export-reports").listFiles()!!.map { it.name }).containsExactly("sharedprefsx.txt")
        assertThat(ExportReports.forJob(context, "../../shared_prefs/x")).contains("odd id")
    }
}
