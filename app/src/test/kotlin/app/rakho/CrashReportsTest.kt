package app.rakho

import app.rakho.diagnostics.CrashReports
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Crash reports must never carry media names, paths or URIs. */
@RunWith(RobolectricTestRunner::class)
class CrashReportsTest {
    @Test
    fun `messages are scrubbed of uris, paths and quoted names`() {
        val raw = "Failed to open content://media/external/video/media/42 at /storage/emulated/0/DCIM/wedding.mp4 named \"Mum's birthday\""
        val clean = CrashReports.scrub(raw)
        assertThat(clean).doesNotContain("content://")
        assertThat(clean).doesNotContain("/storage")
        assertThat(clean).doesNotContain("wedding")
        assertThat(clean).doesNotContain("birthday")
        assertThat(clean).contains("Failed to open")
    }

    @Test
    fun `a report keeps types and stack frames but not raw messages`() {
        val cause = IllegalStateException("file:///data/user/0/app.rakho/files/fixture/clip1.mp4 broken")
        val error = RuntimeException("export failed", cause)
        val report = CrashReports.format(error, "export")
        assertThat(report).contains("java.lang.RuntimeException: export failed")
        assertThat(report).contains("Caused by: java.lang.IllegalStateException")
        assertThat(report).contains("at app.rakho.CrashReportsTest")
        assertThat(report).doesNotContain("clip1.mp4")
        assertThat(report).doesNotContain("file://")
        assertThat(report).contains("Where: export")
    }
}
