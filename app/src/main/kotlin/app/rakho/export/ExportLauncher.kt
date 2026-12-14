package app.rakho.export

import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.rakho.AppGraph
import app.rakho.diagnostics.CrashReports
import app.rakho.domain.export.PauseReason
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Starts export work from a visible user action. On Android 15 and later it runs in a
 * foreground service of type mediaProcessing with a progress notification. On older
 * releases it runs while the app is visible and pauses when the app goes to the background,
 * as the engineering guide requires until a background path for them has passed review.
 */
class ExportLauncher(private val context: Context, private val graph: AppGraph) {
    private val runs = RunRegistry(graph.scope)

    val usesForegroundService: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM

    init {
        if (!usesForegroundService) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStop(owner: LifecycleOwner) {
                    for (id in runs.keys()) pauseInternal(id, PauseReason.INTERRUPTED)
                }
            })
        }
    }

    fun start(jobId: String) {
        if (usesForegroundService) {
            try {
                ContextCompat.startForegroundService(context, ExportService.intent(context, jobId))
                return
            } catch (e: RuntimeException) {
                // e.g. ForegroundServiceStartNotAllowedException: export in the app instead.
                CrashReports.record(context, e, "start export service")
            }
        }
        runInApp(jobId)
    }

    /** Runs the job in the app process. Used directly below Android 15 and by the service. */
    fun runInApp(jobId: String): Job = runs.runOrGet(jobId) { graph.coordinator.run(jobId) }

    fun isRunning(jobId: String) = runs.isRunning(jobId)

    fun pause(jobId: String) = pauseInternal(jobId, PauseReason.USER)

    private fun pauseInternal(jobId: String, reason: PauseReason) {
        // Unregister now, so a resume that follows the recorded pause starts a fresh run
        // instead of getting back the run that is about to be cancelled.
        val run = runs.remove(jobId)
        graph.scope.launch {
            // Record the pause first so the cancelled run's late callbacks are fenced off.
            graph.coordinator.pause(jobId, reason)
            run?.cancel()
        }
    }

    fun cancel(jobId: String) {
        graph.scope.launch {
            if (graph.coordinator.cancel(jobId)) runs.remove(jobId)?.cancel()
        }
    }
}
