package app.rakho.ui.importer

import androidx.core.net.toUri
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.rakho.AppGraph
import app.rakho.data.GrantState
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.media.ProbeResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

data class PickedClip(val uri: String, val info: SourceInfo, val name: String?, val mime: String?, val grant: GrantState)

data class ImportState(
    val clips: List<PickedClip> = emptyList(),
    val unreadable: Int = 0,
    val probing: Boolean = false,
    val name: String = "",
    val aspect: Aspect = Aspect.PORTRAIT_9_16,
    val creating: Boolean = false,
    val failed: Boolean = false,
    /** A shared video wasn't copied: it would have left the phone nearly full (issue #103). */
    val noSpace: Boolean = false,
) {
    val durationUs: Long get() = clips.sumOf { it.info.durationUs }
}

/**
 * Screens 03–04. Picker cancellation keeps the existing tray; unreadable items are counted,
 * not added; Start editing creates exactly one draft even if tapped repeatedly.
 */
class ImportViewModel(private val graph: AppGraph, private val handle: SavedStateHandle) : ViewModel() {
    private val _state = MutableStateFlow(ImportState())
    val state: StateFlow<ImportState> = _state

    init {
        // Restore the tray after process death from the saved URIs.
        handle.get<ArrayList<String>>(KEY_URIS)?.let { saved -> add(saved.map { it.toUri() }, persist = false) }
    }

    fun add(uris: List<Uri>, persist: Boolean = true) {
        if (uris.isEmpty()) return
        _state.update { it.copy(probing = true) }
        viewModelScope.launch {
            var bad = 0
            val added = uris.mapNotNull { uri ->
                val grant = if (persist) takeGrant(uri) else GrantState.PERSISTED
                when (val r = graph.prober.probe(SourceId(UUID.randomUUID().toString()), uri)) {
                    is ProbeResult.Readable -> if (r.info.hasVideo && r.info.durationUs > 0) PickedClip(uri.toString(), r.info, r.displayName, r.mimeType, grant) else { bad++; null }
                    else -> { bad++; null }
                }
            }
            _state.update { it.copy(clips = it.clips + added, unreadable = it.unreadable + bad, probing = false) }
            save()
        }
    }

    /**
     * Videos shared to Rakho from another app (issue #103): each is copied into Rakho's storage,
     * then added like a picked clip. A copy that would fill the phone, or a file that can't be
     * read, is counted and skipped.
     */
    fun addShared(uris: List<Uri>, store: SharedClipStore = SharedClipStore(graph.appContext)) {
        if (uris.isEmpty()) return
        _state.update { it.copy(probing = true) }
        viewModelScope.launch {
            val results = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { uris.map(store::copy) }
            val copied = results.filterIsInstance<SharedClipStore.Result.Copied>().map { it.uri }
            _state.update {
                it.copy(probing = copied.isNotEmpty(), unreadable = it.unreadable + results.count { r -> r == SharedClipStore.Result.Unreadable },
                    noSpace = it.noSpace || results.any { r -> r == SharedClipStore.Result.NoSpace })
            }
            // Rakho owns the copies: no grant to take.
            add(copied, persist = false)
        }
    }

    /** Durable access where the provider supports it; otherwise access lasts until the app restarts. */
    private fun takeGrant(uri: Uri): GrantState = try {
        graph.appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        GrantState.PERSISTED
    } catch (_: SecurityException) {
        GrantState.TEMPORARY
    }

    fun move(from: Int, to: Int) {
        _state.update { s ->
            if (to !in s.clips.indices) s else s.copy(clips = s.clips.toMutableList().apply { add(to, removeAt(from)) })
        }
        save()
    }

    fun remove(index: Int) {
        _state.update { it.copy(clips = it.clips.filterIndexed { i, _ -> i != index }) }
        save()
    }

    fun rename(name: String) = _state.update { it.copy(name = name) }
    fun setAspect(aspect: Aspect) = _state.update { it.copy(aspect = aspect) }

    fun create(defaultName: String, onCreated: (String) -> Unit) {
        val s = _state.value
        if (s.creating || s.clips.isEmpty()) return
        _state.update { it.copy(creating = true, failed = false) }
        viewModelScope.launch {
            try {
                for (c in s.clips) graph.sources.save(c.info, c.uri, c.name, c.mime, c.grant)
                val infos = s.clips.associate { it.info.id to it.info }
                val editor = TimelineEditor({ infos[it] }, IdGenerator { UUID.randomUUID().toString() })
                val timeline = (editor.addClips(Timeline(canvas = Canvas(s.aspect)), 0, s.clips.map { it.info.id }) as EditResult.Applied).timeline
                val id = UUID.randomUUID().toString()
                graph.projects.create(id, s.name.ifBlank { defaultName }, timeline)
                onCreated(id)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // Keep the list and let the user retry.
                _state.update { it.copy(creating = false, failed = true) }
            }
        }
    }

    private fun save() {
        handle[KEY_URIS] = ArrayList(_state.value.clips.map { it.uri })
    }

    private companion object {
        const val KEY_URIS = "uris"
    }
}
