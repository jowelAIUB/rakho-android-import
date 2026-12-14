package app.rakho.ui.importer

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.createSavedStateHandle
import app.rakho.AppGraph
import app.rakho.R
import app.rakho.domain.model.Aspect
import app.rakho.ui.PrimaryButton
import app.rakho.ui.formatClock
import app.rakho.ui.theme.Rakho

@Composable
fun ImportScreen(
    graph: AppGraph,
    onBack: () -> Unit,
    onCreated: (String) -> Unit,
    /** Videos shared to Rakho from another app, added once (issue #103). */
    shared: List<android.net.Uri> = emptyList(),
    onSharedTaken: () -> Unit = {},
) {
    val vm: ImportViewModel = viewModel { ImportViewModel(graph, createSavedStateHandle()) }
    val s by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(shared) {
        if (shared.isNotEmpty()) {
            vm.addShared(shared)
            onSharedTaken()
        }
    }
    // The system photo picker: no storage permission, user-selected items only.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_CLIPS)) { uris -> vm.add(uris) }
    val pick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)) }
    // Record with the phone's camera app straight into the gallery, then add the clip.
    val context = LocalContext.current
    val canRecord = remember { CameraCapture.available(context) }
    var recordTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var recordFailed by rememberSaveable { mutableStateOf(false) }
    val recorder = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { recorded ->
        val uri = recordTarget?.toUri() ?: return@rememberLauncherForActivityResult
        recordTarget = null
        if (recorded) vm.add(listOf(uri), persist = false) else CameraCapture.discard(context, uri)
    }
    val record = {
        val target = CameraCapture.newTarget(context)
        if (target == null) {
            recordFailed = true
        } else {
            recordFailed = false
            recordTarget = target.toString()
            recorder.launch(target)
        }
    }
    val defaultName = stringResource(R.string.import_default_name)

    Column(Modifier.fillMaxSize().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null) }
            Text(stringResource(R.string.import_title), style = MaterialTheme.typography.titleLarge)
        }
        OutlinedTextField(s.name, vm::rename, label = { Text(stringResource(R.string.import_name)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        Text(stringResource(R.string.aspect), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (a in Aspect.entries) {
                FilterChip(s.aspect == a, { vm.setAspect(a) }, label = { Text("${a.widthRatio}:${a.heightRatio}") })
            }
        }
        Text(pluralStringResource(R.plurals.import_count, s.clips.size, s.clips.size, formatClock(s.durationUs)), color = Rakho.Muted)
        if (s.unreadable > 0) Text(stringResource(R.string.import_unreadable), color = Rakho.Warning)
        if (s.noSpace) Text(stringResource(R.string.import_no_space), color = Rakho.Warning)
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(s.clips, key = { i, c -> "$i-${c.uri}" }) { i, c ->
                Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}", style = MaterialTheme.typography.titleMedium, color = Rakho.Action, modifier = Modifier.padding(end = 12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(c.name ?: "Clip ${i + 1}", style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                        Text(formatClock(c.info.durationUs), color = Rakho.Muted, style = MaterialTheme.typography.bodyMedium)
                    }
                    IconButton({ vm.move(i, i - 1) }, enabled = i > 0) { Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.move_earlier)) }
                    IconButton({ vm.move(i, i + 1) }, enabled = i < s.clips.lastIndex) { Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.move_later)) }
                    IconButton({ vm.remove(i) }) { Icon(Icons.Filled.Close, stringResource(R.string.remove)) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = pick, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.import_add)) }
            if (canRecord) {
                OutlinedButton(onClick = record, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.import_record)) }
            }
        }
        if (recordFailed) Text(stringResource(R.string.import_record_failed), color = Rakho.Warning)
        if (s.failed) Text(stringResource(R.string.save_failed), color = Rakho.Warning)
        PrimaryButton(stringResource(R.string.import_start), { vm.create(defaultName, onCreated) },
            enabled = s.clips.isNotEmpty() && !s.creating && !s.probing)
    }
}

private const val MAX_CLIPS = 30
