package app.rakho

import android.app.ActivityManager
import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.diagnostics.CrashReports
import app.rakho.domain.export.JobState
import app.rakho.export.ExportService
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Issue #33: an export started the way the app starts it, through [app.rakho.export.ExportLauncher].
 * On Android 15+ that is the mediaProcessing foreground service, which the system refused as
 * "type none" because ServiceCompat masked the type away. The other end-to-end tests call the
 * coordinator directly, so they never went through the service. Run by tools/ci/emulator_export.sh.
 */
@RunWith(AndroidJUnit4::class)
class ExportServiceEndToEndTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun exportThroughTheLauncherRunsInTheForegroundAndCompletes(): Unit = runBlocking {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val (revision, timeline) = FixtureProject.import(graph, dir)
        val projectId = graph.projects.loadRevision(revision.toLong())!!.first.projectId
        // The fixture canvas, as in the other export tests: this test is about the service, not sizes.
        val profile = FixtureProject.profile(dir)
        val job = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
            revision.toLong(), profile, timeline.durationFrames, rescueEnabled = false).job
        CrashReports.clear(context)

        // As when the user taps Start export: the app is visible, and the launcher runs on the
        // main thread. A hidden app may not start a foreground service at all (Android 12+).
        val activity = ActivityScenario.launch(MainActivity::class.java)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { graph.launcher.start(job.id) }

        if (graph.launcher.usesForegroundService) {
            val foreground = withTimeoutOrNull(TIMEOUT_MS) {
                while (exportService()?.foreground != true && CrashReports.last(context) == null) delay(50)
                true
            }
            assertNull("the export service was refused:\n${CrashReports.last(context)}", CrashReports.last(context))
            // Being in the foreground at all means the system accepted the mediaProcessing type.
            assertEquals("the export service never went to the foreground", true, foreground)
        }

        withTimeoutOrNull(EXPORT_TIMEOUT_MS) {
            while (graph.exports.get(job.id)!!.state !in ENDED) delay(250)
        }
        assertEquals("job ended as ${graph.exports.get(job.id)}", JobState.COMPLETED, graph.exports.get(job.id)!!.state)
        assertNull("an error was recorded:\n${CrashReports.last(context)}", CrashReports.last(context))
        activity.close()
    }

    @Suppress("DEPRECATION") // Still returns the caller's own services, which is all this needs.
    private fun exportService(): ActivityManager.RunningServiceInfo? =
        context.getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .firstOrNull { it.service.className == ExportService::class.java.name && it.service.packageName == context.packageName }

    private companion object {
        const val TIMEOUT_MS = 15_000L
        const val EXPORT_TIMEOUT_MS = 600_000L
        val ENDED = setOf(JobState.COMPLETED, JobState.FAILED, JobState.CANCELLED, JobState.PAUSED, JobState.NEEDS_INPUT)
    }
}
