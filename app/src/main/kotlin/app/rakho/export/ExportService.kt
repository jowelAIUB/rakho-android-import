package app.rakho.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import app.rakho.MainActivity
import app.rakho.R
import app.rakho.diagnostics.CrashReports
import app.rakho.domain.export.JobState
import app.rakho.domain.export.PauseReason
import app.rakho.graph
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

/**
 * Foreground service (type mediaProcessing, Android 15+) that keeps an export running when
 * the app is in the background. Progress is committed per verified section, so when the
 * system's six-hour budget runs out ([onTimeout]) the job pauses with nothing lost and the
 * user can continue it from the app.
 */
class ExportService : LifecycleService() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        val jobId = intent?.getStringExtra(EXTRA_JOB) ?: return stop()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return stop()
        try {
            startInForeground(jobId)
        } catch (e: RuntimeException) {
            // The system refused the foreground service: keep exporting while the app is open.
            CrashReports.record(this, e, "export service")
            graph.launcher.runInApp(jobId)
            return stop()
        }
        val run = graph.launcher.runInApp(jobId)
        lifecycleScope.launch {
            graph.exports.observe(jobId).filterNotNull().collectLatest { job ->
                notify(jobId, job.verifiedFrames, job.totalFrames)
                if (job.state !in setOf(JobState.QUEUED, JobState.CHECKING, JobState.RENDERING, JobState.ASSEMBLING, JobState.PUBLISHING)) stop()
            }
        }
        run.invokeOnCompletion { lifecycleScope.launch { stop() } }
        return START_NOT_STICKY
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun startInForeground(jobId: String) {
        ensureChannel()
        // The platform call, not ServiceCompat: androidx.core 1.19.1 masks the type with the
        // Android 14 types (0x40000FFF) on Android 14+, which turns mediaProcessing (0x2000,
        // Android 15) into 0 and the system refuses "type none" (issue #33).
        startForeground(NOTIFICATION_ID, notification(jobId, 0, 0), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
    }

    /** Android 15+: the shared budget for media processing ran out. Stop promptly; verified work is kept. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        lifecycleScope.launch {
            for (job in graph.exports.unfinished()) {
                if (job.state.isActive) graph.coordinator.pause(job.id, PauseReason.BUDGET_EXHAUSTED)
            }
            stop()
        }
    }

    private fun stop(): Int {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW))
    }

    private fun notify(jobId: String, done: Long, total: Long) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(jobId, done, total))
    }

    private fun notification(jobId: String, done: Long, total: Long): Notification {
        val open = PendingIntent.getActivity(this, 0, MainActivity.openJob(this, jobId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.export_progress))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(total.toInt().coerceAtLeast(1), done.toInt(), total == 0L)
            .build()
    }

    companion object {
        private const val EXTRA_JOB = "job"
        private const val CHANNEL = "exports"
        private const val NOTIFICATION_ID = 7

        fun intent(context: Context, jobId: String) = Intent(context, ExportService::class.java).putExtra(EXTRA_JOB, jobId)
    }
}
