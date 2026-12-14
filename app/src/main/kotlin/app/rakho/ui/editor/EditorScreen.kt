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
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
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
import app.rakho.domain.export.QualityOption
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

internal enum class Tool { TRIM, VOLUME, MUSIC, LOOKS, CANVAS, EXPORT, TRANSLATE, AUTO_CAPTIONS }

@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    graph: AppGraph,
    projectId: String,
    onBack: () -> Unit,
    onExportStarted: (String) -> Unit,
    /** False as soon as the editor starts leaving: its video layer goes at once, not after the fade. */
    showPreview: Boolean = true,
) {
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
    DoneNotice(s.done, s.donePercent, snackbar, onUndo = vm::undo, onDismiss = vm::dismissDone)
    val musicPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::pickMusic) }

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
                if (showPreview) {
                    PlayerSurface(vm.player, Modifier.fillMaxSize().testTag("editor_preview"))
                } else {
                    LaunchedEffect(Unit) { vm.player.pause() }
                }
                s.editing?.let { edit -> CaptionEditor(edit, onDone = vm::finishCaption, onCancel = vm::cancelCaption) }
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
        EditorTimeline(t, s.playhead, s.selected, s.missingSources, vm.thumbnails::get,
            onScrub = vm::seek, onSelect = vm::select, onCaptions = vm::startCaption, onMusic = { tool = Tool.MUSIC },
            noAudio = s.sources.filterValues { !it.hasAudio }.keys, onAddMusic = { musicPicker.launch(arrayOf("audio/*")) },
            onMove = vm::moveClip, selectedCaption = s.selectedCaption, onSelectCaption = vm::selectCaption,
            onRetimeCaption = vm::retimeCaption)

        s.effects?.let { e ->
            val n = e.trimmedCaptions.size + e.removedCaptions.size + e.shiftedCaptions.size
            Text(pluralStringResource(R.plurals.caption_affected, n, n),
                color = Rakho.Caption, modifier = Modifier.padding(horizontal = 16.dp).clickable { vm.dismissMessages() })
        }
        s.rejection?.let {
            Text(stringResource(R.string.edit_rejected, it), color = Rakho.Warning,
                modifier = Modifier.padding(horizontal = 16.dp).clickable { vm.dismissMessages() })
        }

        EditorTools(s, vm.canSplit(s), open = { tool = it }, vm)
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
                    Tool.VOLUME -> {
                        val index = s.selected
                        val clip = index?.let { s.timeline.clips.getOrNull(it) }
                        if (index != null && clip != null) {
                            VolumeSheet(index + 1, s.sources[clip.sourceId]?.hasAudio != false, clip.volume, clip.muted,
                                onVolume = { v -> vm.setVolume(v, clip.muted) }, onMute = { m -> vm.setVolume(clip.volume, m) })
                        }
                    }
                    Tool.AUTO_CAPTIONS -> {
                        val languages by produceState<List<Pair<java.util.Locale, app.rakho.speech.SpeechAvailability>>?>(null) { value = vm.speechLanguages() }
                        AutoCaptionSheet(languages, t.captions.isNotEmpty(), s.autoCaptioning, s.autoFailure, onStart = vm::autoCaption, onCancel = vm::cancelAutoCaption)
                        LaunchedEffect(s.done) { if (s.done == EditDone.AUTO_CAPTIONED) tool = null }
                    }
                    Tool.TRANSLATE -> {
                        val downloaded by produceState<Set<String>?>(null) { value = vm.downloadedLanguages() }
                        TranslateSheet(graph.translation.languages, downloaded, t.captionLanguage, t.captionLanguages,
                            hasHandEdits = t.captions.any { it.edited.isNotEmpty() }, running = s.translating, failed = s.translateFailed,
                            untranslated = s.untranslated, onTranslate = vm::translateCaptions, onCancel = vm::cancelTranslation)
                        // Close once a run finishes cleanly; stay open to show a failure.
                        LaunchedEffect(s.done) { if (s.done == EditDone.TRANSLATED) tool = null }
                    }
                    Tool.MUSIC -> MusicSheet(s.timeline.music?.gain, onAdd = { tool = null; musicPicker.launch(arrayOf("audio/*")) },
                        onGain = vm::setMusicGain, onRemove = { tool = null; vm.removeMusic() })
                    Tool.LOOKS -> LookSheet(s, vm) { tool = null }
                    Tool.CANVAS -> CanvasSheet(s, vm)
                    Tool.EXPORT -> {
                        // What this phone can encode is checked off the main thread when the sheet opens.
                        val choices by produceState<Pair<List<QualityOption>, Quality?>?>(null) { value = vm.qualityChoices() }
                        ExportSheet(choices?.first, choices?.second, t.canvas.aspect, t.durationFrames, graph.preferences.rescueByDefault) { q, small, r ->
                            tool = null
                            if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                            vm.export(q, small, r, onExportStarted)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick, Modifier.height(56.dp).background(Rakho.Raised, RoundedCornerShape(16.dp)), enabled = enabled) {
        Text(label, color = if (enabled) Rakho.Text else Rakho.Muted)
    }
}

/**
 * The tools under the timeline (issue #36): a selected clip's own tools, or with nothing selected
 * the project's. Scrolls sideways on narrow phones and at large text sizes.
 */
@Composable
private fun EditorTools(s: EditorState, canSplit: Boolean, open: (Tool) -> Unit, vm: EditorViewModel) {
    val clip = s.selected?.let { s.timeline.clips.getOrNull(it) }
    val caption = s.selectedCaption?.let { id -> s.timeline.captions.firstOrNull { it.id == id } }
    if (clip == null && s.timeline.captionLanguages.isNotEmpty()) {
        CaptionLanguageSwitcher(s.timeline.captionLanguages, s.timeline.shownLanguage, vm::showLanguage)
    }
    if (caption != null) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolButton(stringResource(R.string.caption_edit)) { vm.editCaption() }
            ToolButton(stringResource(R.string.caption_delete)) { vm.deleteCaption() }
            ToolButton(stringResource(R.string.translate_tool)) { open(Tool.TRANSLATE) }
            ToolButton(stringResource(R.string.tool_done)) { vm.selectCaption(null) }
        }
        return
    }
    if (clip == null && s.timeline.clips.isNotEmpty()) {
        Text(stringResource(R.string.timeline_hint), style = MaterialTheme.typography.labelMedium, color = Rakho.Muted,
            modifier = Modifier.padding(horizontal = 16.dp))
    }
    if (clip != null && !canSplit) {
        Text(stringResource(R.string.split_hint), style = MaterialTheme.typography.labelMedium, color = Rakho.Muted,
            modifier = Modifier.padding(horizontal = 16.dp))
    }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (clip != null) {
            ToolButton(stringResource(R.string.tool_trim)) { open(Tool.TRIM) }
            ToolButton(stringResource(R.string.tool_split), enabled = canSplit) { vm.split() }
            ToolButton(stringResource(R.string.tool_volume)) { open(Tool.VOLUME) }
            ToolButton(stringResource(if (clip.muted) R.string.tool_unmute else R.string.tool_mute)) { vm.toggleMute() }
            ToolButton(stringResource(R.string.tool_looks)) { open(Tool.LOOKS) }
            val index = s.selected
            ToolButton(stringResource(R.string.move_earlier), enabled = index > 0) { vm.moveClip(index, index - 1) }
            ToolButton(stringResource(R.string.move_later), enabled = index < s.timeline.clips.lastIndex) { vm.moveClip(index, index + 1) }
            ToolButton(stringResource(R.string.tool_delete)) { vm.delete() }
            ToolButton(stringResource(R.string.tool_done)) { vm.select(null) }
        } else {
            ToolButton(stringResource(R.string.music_title)) { open(Tool.MUSIC) }
            ToolButton(stringResource(R.string.tool_text), enabled = s.timeline.clips.isNotEmpty()) { vm.startCaption() }
            ToolButton(stringResource(R.string.tool_looks), enabled = s.timeline.clips.isNotEmpty()) { open(Tool.LOOKS) }
            ToolButton(stringResource(R.string.tool_canvas)) { open(Tool.CANVAS) }
            ToolButton(stringResource(R.string.auto_tool), enabled = s.timeline.clips.isNotEmpty()) { open(Tool.AUTO_CAPTIONS) }
            if (s.timeline.captions.isNotEmpty()) ToolButton(stringResource(R.string.translate_tool)) { open(Tool.TRANSLATE) }
        }
    }
}

/**
 * Which caption language the preview shows and the export burns in (issue #105): the original
 * or an added language, by its own name ("Español", "हिन्दी"). Wraps at large text sizes.
 */
@Composable
internal fun CaptionLanguageSwitcher(languages: List<String>, shown: String?, onShow: (String?) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(shown == null, { onShow(null) }, label = { Text(stringResource(R.string.caption_original)) })
        for (tag in languages) FilterChip(shown == tag, { onShow(tag) }, label = { Text(languageName(tag)) })
    }
}

/** A language's name in itself, capitalised as it would start a sentence: "es" → "Español". */
internal fun languageName(tag: String): String {
    val locale = java.util.Locale.forLanguageTag(tag)
    return locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }.ifBlank { tag }
}

/** "Clip split · Undo" and the like after each clip edit; goes away by itself otherwise. */
@Composable
internal fun DoneNotice(done: EditDone?, percent: Int, host: SnackbarHostState, onUndo: () -> Unit, onDismiss: () -> Unit) {
    val message = done?.let {
        when (it) {
            EditDone.MOVED -> stringResource(R.string.done_moved)
            EditDone.AUTO_CAPTIONED -> pluralStringResource(R.plurals.done_auto_captions, percent, percent)
            EditDone.TRANSLATED -> stringResource(R.string.done_translated)
            EditDone.CAPTION_ADDED -> stringResource(R.string.done_caption_added)
            EditDone.CAPTION_EDITED -> stringResource(R.string.done_caption_edited)
            EditDone.CAPTION_TIMED -> stringResource(R.string.done_caption_timed)
            EditDone.CAPTION_DELETED -> stringResource(R.string.done_caption_deleted)
            EditDone.SPLIT -> stringResource(R.string.done_split)
            EditDone.DELETED -> stringResource(R.string.done_deleted)
            EditDone.MUTED -> stringResource(R.string.done_muted)
            EditDone.UNMUTED -> stringResource(R.string.done_unmuted)
            EditDone.VOLUME -> stringResource(R.string.done_volume, percent)
            EditDone.MUSIC_ADDED -> stringResource(R.string.done_music_added)
            EditDone.MUSIC_REMOVED -> stringResource(R.string.done_music_removed)
            EditDone.MUSIC_VOLUME -> stringResource(R.string.done_music_volume, percent)
        }
    }
    val undo = stringResource(R.string.undo)
    LaunchedEffect(done, percent) {
        if (message == null) return@LaunchedEffect
        val result = host.showSnackbar(message, actionLabel = undo, duration = SnackbarDuration.Short)
        if (result == SnackbarResult.ActionPerformed) onUndo() else onDismiss()
    }
}

/** Screen 08: only looks that both the preview and export pipelines render are offered. */
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LookSheet(s: EditorState, vm: EditorViewModel, done: () -> Unit) {
    // A selected clip's look, or with none selected the first clip's, applied to every clip.
    val clip = (s.selected?.let { s.timeline.clips.getOrNull(it) } ?: s.timeline.clips.firstOrNull()) ?: return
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
    if (s.selected != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(all, { all = it })
            Text(stringResource(R.string.look_all))
        }
    }
    PrimaryButton(stringResource(R.string.apply), { vm.setLook(preset?.let { Look(it, intensity) }, all); done() })
}

/** Screen 11: one transform for crop, fit and fill in preview and output. */
@Composable
private fun CanvasSheet(s: EditorState, vm: EditorViewModel) {
    val canvas = s.timeline.canvas
    Text(stringResource(R.string.tool_canvas), style = MaterialTheme.typography.titleLarge)
    // Wraps rather than squeezing labels at large text (issue #101).
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (a in Aspect.entries) FilterChip(canvas.aspect == a, { vm.setCanvas(canvas.copy(aspect = a)) }, label = { Text("${a.widthRatio}:${a.heightRatio}") })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(canvas.fit == Fit.FILL, { vm.setCanvas(Canvas(canvas.aspect, Fit.FILL)) }, label = { Text(stringResource(R.string.fit_fill)) })
        FilterChip(canvas.fit == Fit.FIT, { vm.setCanvas(Canvas(canvas.aspect, Fit.FIT)) }, label = { Text(stringResource(R.string.fit_fit)) })
    }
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
