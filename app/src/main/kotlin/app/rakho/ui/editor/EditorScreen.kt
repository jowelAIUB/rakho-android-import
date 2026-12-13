package app.rakho.ui.editor

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.PlayerSurface
import app.rakho.AppGraph
import app.rakho.R
import app.rakho.domain.export.StorageEstimate
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.Fit
import app.rakho.domain.model.Look
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.domain.time.formatTimecode
import app.rakho.media.Looks
import app.rakho.ui.PrimaryButton
import app.rakho.ui.ValueSlider
import app.rakho.ui.formatBytes
import app.rakho.ui.theme.Rakho

private enum class Tool { TRIM, AUDIO, CAPTIONS, LOOKS, CANVAS, EXPORT }

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(graph: AppGraph, projectId: String, onBack: () -> Unit, onExportStarted: (String) -> Unit) {
    val vm: EditorViewModel = viewModel(key = projectId) { EditorViewModel(graph, projectId) }
    val s by vm.state.collectAsStateWithLifecycle()
    var tool by rememberSaveable { mutableStateOf<Tool?>(null) }
    DisposableEffect(Unit) { onDispose { vm.player.pause() } }
    val t = s.timeline
    val aspect = t.canvas.aspect
    // The export notification is optional: the export runs whether or not this is granted.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    val snackbar = remember { SnackbarHostState() }
    TrimmedNotice(s.trimmedTo, t.rate, snackbar, onUndo = vm::undo, onDismiss = vm::dismissTrimmed)

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().background(Rakho.Canvas)) {
        // Header: back, name, save state, undo/redo, export
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
            Column(Modifier.weight(1f)) {
                Text(s.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                when (s.save) {
                    SaveStatus.SAVED -> Text(stringResource(R.string.saved_locally), style = MaterialTheme.typography.labelSmall, color = Rakho.Muted)
                    SaveStatus.SAVING -> Text(stringResource(R.string.saving), style = MaterialTheme.typography.labelSmall, color = Rakho.Muted)
                    SaveStatus.FAILED -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.save_failed), style = MaterialTheme.typography.labelSmall, color = Rakho.Warning)
                        TextButton({ vm.persist() }) { Text(stringResource(R.string.retry)) }
                    }
                }
            }
            TextButton(vm::undo, enabled = s.canUndo) { Text(stringResource(R.string.undo)) }
            TextButton(vm::redo, enabled = s.canRedo) { Text(stringResource(R.string.redo)) }
            Button({ tool = Tool.EXPORT }, enabled = s.save == SaveStatus.SAVED && t.clips.isNotEmpty(),
                colors = ButtonDefaults.buttonColors(containerColor = Rakho.Action, contentColor = Rakho.OnAction)) {
                Text(stringResource(R.string.export))
            }
        }

        // Preview, framed in the project's aspect ratio
        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(aspect.widthRatio.toFloat() / aspect.heightRatio, matchHeightConstraintsFirst = true)
                .background(Rakho.Surface, RoundedCornerShape(16.dp))) {
                PlayerSurface(vm.player, Modifier.fillMaxSize())
                if (s.previewUnavailable) {
                    Text(stringResource(R.string.preview_unavailable), color = Rakho.Muted,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp))
                }
            }
        }

        // Transport: time, frame steps, play
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${formatTimecode(s.playhead, t.rate)} / ${formatTimecode(t.durationFrames, t.rate)}",
                style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
            IconButton({ vm.step(-1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.frame_back)) }
            IconButton(vm::togglePlay) { Icon(Icons.Filled.PlayArrow, stringResource(if (s.playing) R.string.pause else R.string.play)) }
            IconButton({ vm.step(1) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.frame_forward)) }
        }
        if (t.durationFrames > 0) {
            ValueSlider(s.playhead.toFloat(), { vm.seek(it.toLong()) }, 0f..(t.durationFrames - 1).coerceAtLeast(1).toFloat(),
                Modifier.padding(horizontal = 16.dp))
        }
        TimelineStrip(s, vm::select)

        s.effects?.let { e ->
            val n = e.trimmedCaptions.size + e.removedCaptions.size + e.shiftedCaptions.size
            Text(pluralStringResource(R.plurals.caption_affected, n, n),
                color = Rakho.Caption, modifier = Modifier.padding(horizontal = 16.dp).clickable { vm.dismissMessages() })
        }
        s.rejection?.let {
            Text(stringResource(R.string.edit_rejected, it), color = Rakho.Warning,
                modifier = Modifier.padding(horizontal = 16.dp).clickable { vm.dismissMessages() })
        }

        // Tool row; scrolls on narrow screens
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolButton(stringResource(R.string.tool_split)) { vm.split() }
            ToolButton(stringResource(R.string.tool_trim)) { tool = Tool.TRIM }
            ToolButton(stringResource(R.string.tool_audio)) { tool = Tool.AUDIO }
            ToolButton(stringResource(R.string.tool_captions)) { tool = Tool.CAPTIONS }
            ToolButton(stringResource(R.string.tool_looks)) { tool = Tool.LOOKS }
            ToolButton(stringResource(R.string.tool_canvas)) { tool = Tool.CANVAS }
            ToolButton(stringResource(R.string.tool_delete)) { vm.delete() }
        }
    }
    SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp))
    if (tool == Tool.TRIM) {
        DisposableEffect(Unit) {
            vm.player.pause()
            onDispose { }
        }
        TrimRoute(vm, s) { tool = null }
    }
    }

    tool?.takeIf { it != Tool.TRIM }?.let { current ->
        ModalBottomSheet(onDismissRequest = { tool = null }, containerColor = Rakho.Surface) {
            Column(Modifier.padding(20.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (current) {
                    Tool.TRIM -> Unit
                    Tool.AUDIO -> AudioSheet(s, vm)
                    Tool.CAPTIONS -> CaptionSheet(s, vm)
                    Tool.LOOKS -> LookSheet(s, vm) { tool = null }
                    Tool.CANVAS -> CanvasSheet(s, vm)
                    Tool.EXPORT -> ExportSheet(s, graph.preferences.rescueByDefault) { q, r ->
                        tool = null
                        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        vm.export(q, r, onExportStarted)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(label: String, onClick: () -> Unit) {
    TextButton(onClick, Modifier.height(56.dp).background(Rakho.Raised, RoundedCornerShape(16.dp))) {
        Text(label, color = Rakho.Text)
    }
}

/** Clip and caption tracks. Widths are proportional to duration; each clip is a labelled, selectable target. */
@Composable
private fun TimelineStrip(s: EditorState, onSelect: (Int) -> Unit) {
    val t = s.timeline
    val pxPerFrame = 0.6f
    Column(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            t.clips.forEachIndexed { i, c ->
                val selected = i == s.selected
                val label = "${i + 1} · ${formatTimecode(c.frames, t.rate)}"
                Box(Modifier.width((c.frames * pxPerFrame).coerceAtLeast(48f).dp).height(56.dp)
                    .background(if (s.missingSources.contains(c.sourceId)) Rakho.Warning else Rakho.Raised, RoundedCornerShape(8.dp))
                    .then(if (selected) Modifier.border(2.dp, Rakho.Action, RoundedCornerShape(8.dp)) else Modifier)
                    .clickable { onSelect(i) }
                    .semantics { contentDescription = label; this.selected = selected }
                    .padding(6.dp)) {
                    Text(label, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Box(Modifier.width((t.durationFrames * pxPerFrame).dp).height(28.dp)) {
            for (cap in t.captions) {
                Box(Modifier.padding(start = (cap.range.start * pxPerFrame).dp).width((cap.range.length * pxPerFrame).coerceAtLeast(24f).dp)
                    .height(28.dp).background(Rakho.Caption.copy(alpha = 0.3f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp)) {
                    Text(cap.text, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

/** Screen 07: music bed and clip volume. No microphone is requested: voiceover is not offered yet. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AudioSheet(s: EditorState, vm: EditorViewModel) {
    val clip = s.timeline.clips.getOrNull(s.selected)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pickMusic) }
    Text(stringResource(R.string.tool_audio), style = MaterialTheme.typography.titleLarge)
    val music = s.timeline.music
    if (music == null) {
        PrimaryButton(stringResource(R.string.music_pick), { picker.launch(arrayOf("audio/*")) })
    } else {
        var gain by remember(music) { mutableFloatStateOf(music.gain) }
        Text(stringResource(R.string.music_volume))
        ValueSlider(gain, { gain = it }, 0f..1f, onValueChangeFinished = { vm.setMusicGain(gain) })
        TextButton(vm::removeMusic) { Text(stringResource(R.string.music_remove), color = Rakho.Warning) }
    }
    if (clip != null) {
        if (s.sources[clip.sourceId]?.hasAudio == false) {
            Text(stringResource(R.string.no_audio), color = Rakho.Muted)
        } else {
            var volume by remember(clip) { mutableFloatStateOf(clip.volume) }
            Text(stringResource(R.string.clip_volume))
            ValueSlider(volume, { volume = it }, 0f..2f, onValueChangeFinished = { vm.setVolume(volume, clip.muted) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.clip_mute), Modifier.weight(1f))
                Switch(clip.muted, { vm.setVolume(clip.volume, it) })
            }
        }
    }
}

/** Screens 09–10: Bangla and mixed-script captions at the playhead. */
@Composable
private fun CaptionSheet(s: EditorState, vm: EditorViewModel) {
    var text by rememberSaveable { mutableStateOf("") }
    var seconds by rememberSaveable { mutableStateOf("3") }
    Text(stringResource(R.string.tool_captions), style = MaterialTheme.typography.titleLarge)
    s.timeline.captions.forEachIndexed { i, c ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${formatTimecode(c.range.start, s.timeline.rate)}  ${c.text}", Modifier.weight(1f).clickable { vm.seek(c.range.start) })
            TextButton({ vm.removeCaption(i) }) { Text(stringResource(R.string.remove), color = Rakho.Warning) }
        }
    }
    OutlinedTextField(text, { text = it }, label = { Text(stringResource(R.string.caption_text)) }, minLines = 2, modifier = Modifier.fillMaxWidth())
    OutlinedTextField(seconds, { seconds = it.filter { ch -> ch.isDigit() || ch == '.' } }, label = { Text(stringResource(R.string.caption_seconds)) },
        singleLine = true, modifier = Modifier.fillMaxWidth())
    PrimaryButton(stringResource(R.string.caption_add), {
        vm.addCaption(text, seconds.toFloatOrNull() ?: 3f)
        text = ""
    }, enabled = text.isNotBlank())
}

/** Screen 08: only looks that both the preview and export pipelines render are offered. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LookSheet(s: EditorState, vm: EditorViewModel, done: () -> Unit) {
    val clip = s.timeline.clips.getOrNull(s.selected) ?: return
    var preset by remember(clip.id) { mutableStateOf(clip.look?.preset) }
    var intensity by remember(clip.id) { mutableFloatStateOf(clip.look?.intensity ?: 0.6f) }
    var all by remember { mutableStateOf(false) }
    Text(stringResource(R.string.tool_looks), style = MaterialTheme.typography.titleLarge)
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(preset == null, { preset = null }, label = { Text(stringResource(R.string.look_none)) })
        for (p in Looks.presets) FilterChip(preset == p, { preset = p }, label = { Text(p.replaceFirstChar { it.uppercase() }) })
    }
    Text(stringResource(R.string.look_intensity))
    ValueSlider(intensity, { intensity = it }, 0f..1f)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(all, { all = it })
        Text(stringResource(R.string.look_all))
    }
    PrimaryButton(stringResource(R.string.apply), { vm.setLook(preset?.let { Look(it, intensity) }, all); done() })
}

/** Screen 11: one transform for crop, fit and fill in preview and output. */
@Composable
private fun CanvasSheet(s: EditorState, vm: EditorViewModel) {
    val canvas = s.timeline.canvas
    Text(stringResource(R.string.tool_canvas), style = MaterialTheme.typography.titleLarge)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in Aspect.entries) FilterChip(canvas.aspect == a, { vm.setCanvas(canvas.copy(aspect = a)) }, label = { Text("${a.widthRatio}:${a.heightRatio}") })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(canvas.fit == Fit.FILL, { vm.setCanvas(Canvas(canvas.aspect, Fit.FILL)) }, label = { Text(stringResource(R.string.fit_fill)) })
        FilterChip(canvas.fit == Fit.FIT, { vm.setCanvas(Canvas(canvas.aspect, Fit.FIT)) }, label = { Text(stringResource(R.string.fit_fit)) })
    }
}

/** Screen 13: quality, rescue opt-in, real size estimate and the actual cost (free, no watermark). */
@Composable
private fun ExportSheet(s: EditorState, rescueDefault: Boolean, start: (Quality, Boolean) -> Unit) {
    var quality by rememberSaveable { mutableStateOf(Quality.P1080) }
    var rescue by rememberSaveable { mutableStateOf(rescueDefault) }
    val estimate = StorageEstimate.of(OutputProfile.of(quality, s.timeline.canvas.aspect), s.timeline.durationFrames)
    Text(stringResource(R.string.export_settings), style = MaterialTheme.typography.titleLarge)
    Text(stringResource(R.string.export_quality))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (q in Quality.entries) FilterChip(quality == q, { quality = q }, label = { Text("${q.shortEdge}p") })
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.export_rescue))
            Text(stringResource(R.string.export_rescue_body), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
        }
        Switch(rescue, { rescue = it })
    }
    Text(stringResource(R.string.export_estimate, formatBytes(estimate.outputBytes), formatBytes(estimate.peakBytes)), color = Rakho.Muted)
    Text(stringResource(R.string.export_cost), color = Rakho.Action)
    PrimaryButton(stringResource(R.string.export_start), { start(quality, rescue) })
}

/**
 * "Clip trimmed to 0:05.00 · Undo" after the trim view's Done. Undo restores the clip exactly as
 * it was; the message goes away by itself otherwise.
 */
@Composable
internal fun TrimmedNotice(
    frames: Long?,
    rate: app.rakho.domain.time.FrameRate,
    host: SnackbarHostState,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message = frames?.let { stringResource(R.string.trimmed_notice, formatTimecode(it, rate)) }
    val undo = stringResource(R.string.undo)
    LaunchedEffect(frames) {
        if (message == null) return@LaunchedEffect
        val result = host.showSnackbar(message, actionLabel = undo, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) onUndo() else onDismiss()
    }
}
