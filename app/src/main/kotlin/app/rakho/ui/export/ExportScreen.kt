package app.rakho.ui.export

import androidx.core.net.toUri
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rakho.AppGraph
import app.rakho.R
import app.rakho.domain.export.ExportJob
import app.rakho.domain.export.FailureKind
import app.rakho.domain.export.InputNeed
import app.rakho.domain.export.JobState
import app.rakho.domain.time.FrameRate
import app.rakho.domain.time.formatTimecode
import app.rakho.ui.PrimaryButton
import app.rakho.ui.Progress
import app.rakho.ui.SecondaryButton
import app.rakho.ui.formatBytes
import app.rakho.ui.theme.Rakho
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Screens 15–19 for one job, resolved from its durable state, so opening it from a
 * notification or after a restart always shows the truth.
 */
@Composable
fun ExportScreen(graph: AppGraph, jobId: String, onClose: () -> Unit, onOpenProject: (String) -> Unit) {
    val job by remember(jobId) { graph.exports.observe(jobId) }.collectAsStateWithLifecycle(initialValue = null)
    val j = job ?: return
    val rate = FrameRate.FPS_30
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
            Text(stringResource(titleFor(j.state)), style = MaterialTheme.typography.titleLarge)
        }
        when (j.state) {
            JobState.COMPLETED -> Saved(graph, j, onClose)
            JobState.FAILED, JobState.NEEDS_INPUT, JobState.PAUSED -> Rescue(graph, j, rate, onOpenProject)
            JobState.CANCELLED -> SecondaryButton(stringResource(R.string.done), onClose)
            else -> Running(graph, j, rate)
        }
    }
}

private fun titleFor(state: JobState) = when (state) {
    JobState.COMPLETED -> R.string.saved_title
    JobState.FAILED, JobState.NEEDS_INPUT -> R.string.rescue_title
    JobState.PAUSED -> R.string.export_paused
    JobState.CANCELLED -> R.string.state_cancelled
    else -> R.string.export_progress
}

/** Screen 15: verified work only; the bar never shows unverified progress as saved. */
@Composable
private fun Running(graph: AppGraph, j: ExportJob, rate: FrameRate) {
    val phase = when (j.state) {
        JobState.QUEUED, JobState.CHECKING -> stringResource(R.string.export_checking)
        JobState.ASSEMBLING -> stringResource(R.string.export_assembling)
        JobState.PUBLISHING -> stringResource(R.string.export_publishing)
        else -> stringResource(R.string.export_verified, formatTimecode(j.verifiedFrames, rate), formatTimecode(j.totalFrames, rate))
    }
    Text(phase, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Progress(if (j.totalFrames == 0L) 0f else j.verifiedFrames.toFloat() / j.totalFrames, phase)
    Text(stringResource(if (graph.launcher.usesForegroundService) R.string.export_background else R.string.export_foreground_only),
        color = Rakho.Muted)
    if (j.state == JobState.PUBLISHING) {
        Text(stringResource(R.string.export_cancel_publishing), color = Rakho.Muted)
    } else {
        SecondaryButton(stringResource(R.string.export_pause), { graph.launcher.pause(j.id) })
        SecondaryButton(stringResource(R.string.export_cancel), { graph.launcher.cancel(j.id) })
    }
}

/** Screens 16–18: where it stopped, exactly how much is reusable, and the actions the worker can honour. */
@Composable
private fun Rescue(graph: AppGraph, j: ExportJob, rate: FrameRate, onOpenProject: (String) -> Unit) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    val failure = j.failure
    val frame = failure?.frame
    if (frame != null) {
        Text(stringResource(R.string.rescue_paused_at, formatTimecode(frame, rate)), style = MaterialTheme.typography.headlineLarge,
            color = Rakho.Warning)
    }
    val clip by produceState<Int?>(null, j.revisionId, frame) {
        value = frame?.let { f -> graph.projects.loadRevision(j.revisionId)?.second?.clipIndexAt(f)?.takeIf { it >= 0 } }
    }
    Text(
        if (clip != null && failure?.kind == FailureKind.HDR_UNSUPPORTED) stringResource(R.string.rescue_reason_hdr, clip!! + 1)
        else if (clip != null) stringResource(R.string.rescue_reason_clip, clip!! + 1, formatTimecode(j.verifiedFrames, rate))
        else stringResource(R.string.rescue_reason_unknown),
        color = Rakho.Muted,
    )
    if (j.rescueEnabled) {
        Text(stringResource(R.string.rescue_saved, (j.verifiedFrames * 100 / j.totalFrames.coerceAtLeast(1)).toInt()),
            style = MaterialTheme.typography.titleMedium, color = Rakho.Action)
        Progress(j.verifiedFrames.toFloat() / j.totalFrames.coerceAtLeast(1), "${j.verifiedFrames}/${j.totalFrames}")
    } else {
        Text(stringResource(R.string.rescue_not_enabled), color = Rakho.Muted)
    }
    val resume = { approve: Boolean ->
        busy = true
        scope.launch {
            graph.coordinator.resume(j.id, approve)?.let { graph.launcher.start(it.id) }
            busy = false
        }
        Unit
    }
    when {
        j.inputNeed == InputNeed.APPROVE_COMPATIBILITY_COPY || failure?.kind == FailureKind.DECODER_UNAVAILABLE -> {
            Box(Modifier.fillMaxWidth().background(Rakho.Raised, RoundedCornerShape(20.dp)).padding(16.dp)) {
                Column {
                    Text(stringResource(R.string.rescue_copy_title), style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(R.string.rescue_copy_body), color = Rakho.Muted)
                }
            }
            PrimaryButton(stringResource(R.string.rescue_use_copy), { resume(true) }, enabled = !busy)
        }
        j.inputNeed == InputNeed.FREE_SPACE -> {
            Text(stringResource(R.string.rescue_free_space), color = Rakho.Warning)
            PrimaryButton(stringResource(R.string.rescue_retry), { resume(false) }, enabled = !busy)
        }
        j.inputNeed == InputNeed.RELINK_SOURCE || j.inputNeed == InputNeed.GRANT_ACCESS ->
            PrimaryButton(stringResource(R.string.rescue_relink), { onOpenProject(j.projectId) })
        else -> PrimaryButton(stringResource(if (j.state == JobState.PAUSED) R.string.resume else R.string.rescue_retry), { resume(false) }, enabled = !busy)
    }
    Text(stringResource(R.string.rescue_edit_safe), color = Rakho.Muted)
    TechnicalDetails(j.id, j.updatedAtMs)
    SecondaryButton(stringResource(R.string.export_cancel), { graph.launcher.cancel(j.id) })
}

/** Screen 19: actual file details; the share sheet opens only on the user's tap. */
@Composable
private fun Saved(graph: AppGraph, j: ExportJob, onDone: () -> Unit) {
    val context = LocalContext.current
    val uri = j.outputUri?.toUri() ?: return
    var exists by remember { mutableStateOf(true) }
    LaunchedEffect(uri) {
        exists = withContext(Dispatchers.IO) { graph.publisher.observe(uri).exists }
    }
    if (!exists) {
        Text(stringResource(R.string.video_deleted), color = Rakho.Warning)
    } else {
        Box(Modifier.fillMaxWidth().height(8.dp))
        Text(stringResource(R.string.saved_details, formatTimecode(j.totalFrames, FrameRate.FPS_30), formatBytes(j.outputBytes ?: 0), j.profileId),
            style = MaterialTheme.typography.bodyLarge)
        PrimaryButton(stringResource(R.string.share_video), {
            val send = Intent(Intent.ACTION_SEND).setType("video/mp4").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            context.startActivity(Intent.createChooser(send, null))
        })
        SecondaryButton(stringResource(R.string.open_video), {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        })
    }
    SecondaryButton(stringResource(R.string.done), onDone)
}

/**
 * Opens the share sheet with this export's technical report (codec names and errors, no media
 * or file names), so a tester can send it. Hidden when the failure left no report.
 */
@Composable
private fun TechnicalDetails(jobId: String, updatedAtMs: Long) {
    val context = LocalContext.current
    val report by produceState<String?>(null, jobId, updatedAtMs) {
        value = withContext(Dispatchers.IO) { app.rakho.diagnostics.ExportReports.forJob(context, jobId) }
    }
    val text = report ?: return
    val title = stringResource(R.string.export_share_details)
    SecondaryButton(title, {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, title))
    })
}
