package app.rakho.ui.editor

import androidx.core.net.toUri
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.CompositionPlayer
import app.rakho.AppGraph
import app.rakho.data.GrantState
import app.rakho.data.SaveResult
import app.rakho.domain.edit.EditEffects
import app.rakho.domain.edit.EditHistory
import app.rakho.domain.edit.EditResult
import app.rakho.domain.edit.IdGenerator
import app.rakho.domain.edit.TimelineEditor
import app.rakho.domain.model.Canvas
import app.rakho.domain.model.CaptionId
import app.rakho.domain.layout.CaptionTiming
import app.rakho.domain.model.CaptionStyle
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.Look
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.domain.export.QualityChoice
import app.rakho.domain.export.QualityOption
import app.rakho.domain.time.FrameRange
import app.rakho.media.ProbeResult
import app.rakho.media.RenderGraph
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

enum class SaveStatus { SAVED, SAVING, FAILED }

data class EditorState(
    val loading: Boolean = true,
    val name: String = "",
    val timeline: Timeline = Timeline(),
    val sources: Map<SourceId, SourceInfo> = emptyMap(),
    val missingSources: Set<SourceId> = emptySet(),
    val playhead: Long = 0,
    val playing: Boolean = false,
    /** The clip tapped on the timeline, whose tools are showing; null shows the main tools (issue #36). */
    val selected: Int? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val save: SaveStatus = SaveStatus.SAVED,
    /** Shown after an edit that moved, shortened or removed captions. */
    val effects: EditEffects? = null,
    val rejection: String? = null,
    /** True when the preview cannot play. Editing and saving still work. */
    val previewUnavailable: Boolean = false,
    /** Length in frames of the clip just trimmed, for the "Clip trimmed to …" message with Undo. */
    val trimmedTo: Long? = null,
    /** The clip edit just made, for its confirmation with Undo (issue #36). */
    val done: EditDone? = null,
    /** The volume in the [done] message, as a percentage, for VOLUME and MUSIC_VOLUME. */
    val donePercent: Int = 0,
    /** The caption tapped on the timeline, whose tools are showing (issue #71). */
    val selectedCaption: CaptionId? = null,
    /** The caption being typed on the preview: a new one, or an existing one's text and place. */
    val editing: CaptionEdit? = null,
    /** A caption translation in progress (issue #106). */
    val translating: app.rakho.translate.CaptionTranslation.Progress? = null,
    /** The language whose model couldn't be downloaded in the last translation. */
    val translateFailed: String? = null,
    /** Captions the last translation left in their original text. */
    val untranslated: Int = 0,
    /** Automatic captioning in progress (issue #107). */
    val autoCaptioning: app.rakho.speech.AutoCaptions.Progress? = null,
    /** Why the last automatic captioning stopped. */
    val autoFailure: AutoCaptionFailure? = null,
)

/** A caption open for typing on the preview. [id] is null for a new caption. */
data class CaptionEdit(val id: CaptionId?, val text: String, val verticalPosition: Float)

/** Clip edits confirmed with a short message and Undo. */
enum class EditDone { AUTO_CAPTIONED, TRANSLATED, CAPTION_ADDED, CAPTION_EDITED, CAPTION_TIMED, CAPTION_DELETED, MOVED, SPLIT, DELETED, MUTED, UNMUTED, VOLUME, MUSIC_ADDED, MUSIC_REMOVED, MUSIC_VOLUME }

/**
 * Screens 05–12. Every committed edit is saved as a new revision before "Saved locally"
 * appears; a failed write keeps the edit on screen and offers retry. The preview plays the
 * same Media3 composition the exporter encodes, so cuts, looks, framing and captions match.
 */
// CompositionPlayer is @ExperimentalApi in Media3 1.11: it previews exactly the composition the
// exporter encodes, which is worth the risk; re-check it on every Media3 upgrade.
@OptIn(UnstableApi::class, ExperimentalApi::class)
class EditorViewModel(private val graph: AppGraph, val projectId: String) : ViewModel() {
    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state

    private var history = EditHistory(Timeline())
    private var revisionId = 0L
    private var uris: MutableMap<SourceId, Uri> = mutableMapOf()
    private val saveLock = Mutex()
    private var ticker: Job? = null
    private val editor = TimelineEditor({ _state.value.sources[it] }, IdGenerator { UUID.randomUUID().toString() })

    val player: CompositionPlayer = CompositionPlayer.Builder(graph.appContext).build().apply {
        addListener(object : Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                android.util.Log.w(TAG, "preview error ${error.errorCodeName}")
                _state.update { it.copy(previewUnavailable = true, playing = false) }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(playing = isPlaying) }
                if (isPlaying) startTicker() else ticker?.cancel()
            }
        })
    }

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        val draft = graph.projects.load(projectId) ?: return
        revisionId = draft.revision.id
        history = EditHistory(draft.timeline)
        val entities = graph.sources.entities(draft.timeline.sourceIds)
        uris = entities.associate { SourceId(it.id) to it.uri.toUri() }.toMutableMap()
        val missing = entities.filter { it.grant == GrantState.MISSING || it.grant == GrantState.REVOKED }.map { SourceId(it.id) }.toSet()
        _state.update {
            it.copy(loading = false, name = draft.project.name, timeline = draft.timeline,
                sources = graph.sources.infos(draft.timeline.sourceIds), missingSources = missing)
        }
        refreshPreview()
    }

    /**
     * Rebuilds the preview from the current timeline. A preview problem must never take the
     * editor down with it: the edit is already saved, so failures only disable the preview.
     */
    private fun refreshPreview() {
        val s = _state.value
        val t = s.timeline
        if (t.clips.isEmpty() || t.sourceIds.any { it !in uris || it !in s.sources }) return
        val profile = OutputProfile.of(Quality.P720, t.canvas.aspect)
        val position = t.rate.startUs(s.playhead.coerceAtMost((t.durationFrames - 1).coerceAtLeast(0))) / 1000
        try {
            val graph = RenderGraph({ uris.getValue(it) }, { s.sources.getValue(it).durationUs })
            player.setComposition(graph.full(t, profile), position)
            player.prepare()
            _state.update { it.copy(previewUnavailable = false) }
        } catch (e: RuntimeException) {
            android.util.Log.w(TAG, "preview unavailable: ${e.javaClass.simpleName}")
            _state.update { it.copy(previewUnavailable = true) }
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = viewModelScope.launch {
            while (isActive) {
                val t = _state.value.timeline
                val frame = t.rate.frameAt(player.currentPosition.coerceAtLeast(0) * 1000).coerceAtMost((t.durationFrames - 1).coerceAtLeast(0))
                _state.update { it.copy(playhead = frame) }
                delay(50)
            }
        }
    }

    // ---- Playback ------------------------------------------------------------------------

    fun togglePlay() = if (player.isPlaying) player.pause() else player.play()

    fun seek(frame: Long) {
        val t = _state.value.timeline
        val f = frame.coerceIn(0, (t.durationFrames - 1).coerceAtLeast(0))
        player.seekTo(t.rate.startUs(f) / 1000)
        _state.update { it.copy(playhead = f) }
    }

    fun step(frames: Long) = seek(_state.value.playhead + frames)

    /** Selects the clip at [index] for its tools, or clears the selection. The playhead stays put. */
    fun select(index: Int?) = _state.update {
        it.copy(selected = index?.takeIf { i -> i in it.timeline.clips.indices }, selectedCaption = null)
    }

    /** Selects a caption for its tools; clears any clip selection. */
    fun selectCaption(id: CaptionId?) = _state.update {
        it.copy(selectedCaption = id?.takeIf { c -> it.timeline.captions.any { cap -> cap.id == c } }, selected = null)
    }

    /** The timeline's thumbnails: decoded one at a time off the main thread, bounded cache. */
    val thumbnails = ThumbnailCache(RetrieverFrameDecoder(graph.appContext) { uris[it] })

    /** Whether Split can cut the selected clip: the playhead is inside it, not on its first frame. */
    fun canSplit(s: EditorState = _state.value): Boolean {
        val i = s.selected ?: return false
        val r = s.timeline.clipRange(i)
        return s.playhead > r.start && s.playhead < r.end
    }

    // ---- Edits ---------------------------------------------------------------------------

    private val selectedClip: ClipId? get() = _state.value.selected?.let { _state.value.timeline.clips.getOrNull(it) }?.id

    /** Cuts the selected clip at the playhead; the first part stays selected. */
    fun split() {
        if (!canSplit()) return
        if (apply("split") { editor.split(it, _state.value.playhead) }) _state.update { it.copy(done = EditDone.SPLIT) }
    }

    fun delete() {
        val id = selectedClip ?: return
        if (apply("delete clip") { editor.removeClip(it, id) }) _state.update { it.copy(selected = null, done = EditDone.DELETED) }
    }

    fun toggleMute() {
        val clip = _state.value.selected?.let { _state.value.timeline.clips.getOrNull(it) } ?: return
        if (apply("mute") { editor.setVolume(it, clip.id, clip.volume, !clip.muted) }) {
            _state.update { it.copy(done = if (clip.muted) EditDone.UNMUTED else EditDone.MUTED) }
        }
    }

    /** Moves the clip at [from] to [to]; it stays selected in its new place (issue #70). */
    fun moveClip(from: Int, to: Int) {
        val clip = _state.value.timeline.clips.getOrNull(from) ?: return
        if (to == from || to !in _state.value.timeline.clips.indices) return
        if (apply("move clip") { editor.moveClip(it, clip.id, to) }) _state.update { it.copy(selected = to, done = EditDone.MOVED) }
    }

    fun dismissDone() = _state.update { it.copy(done = null) }
    /** The source behind a clip, for the trim view's own preview and filmstrip. */
    fun sourceUri(id: SourceId): Uri? = uris[id]

    /**
     * Applies the trim view's selection to the selected clip, then keeps that clip selected with
     * the playhead on its first frame and reports the new length so the editor can offer Undo.
     */
    fun applyTrim(selection: TrimSelection) {
        val index = _state.value.selected ?: return
        val clip = _state.value.timeline.clips.getOrNull(index) ?: return
        val durationUs = _state.value.sources[clip.sourceId]?.durationUs ?: return
        val (startUs, frames) = selection.toEdit(_state.value.timeline.rate, durationUs)
        if (startUs == clip.sourceStartUs && frames == clip.frames) return
        if (!apply("trim") { editor.trim(it, clip.id, startUs, frames) }) return
        seek(_state.value.timeline.clipRange(index).start)
        _state.update { it.copy(trimmedTo = frames) }
    }

    fun dismissTrimmed() = _state.update { it.copy(trimmedTo = null) }
    /** Sets the selected clip's volume and mute, confirming the change with Undo (issue #35). */
    fun setVolume(volume: Float, muted: Boolean) {
        val clip = _state.value.selected?.let { _state.value.timeline.clips.getOrNull(it) } ?: return
        if (clip.volume == volume && clip.muted == muted) return
        if (!apply("volume") { editor.setVolume(it, clip.id, volume, muted) }) return
        val done = when {
            muted != clip.muted -> if (muted) EditDone.MUTED else EditDone.UNMUTED
            else -> EditDone.VOLUME
        }
        _state.update { it.copy(done = done, donePercent = percent(volume)) }
    }
    /** Sets the selected clip's look, or every clip's when [all] or when no clip is selected. */
    fun setLook(look: Look?, all: Boolean) =
        (selectedClip ?: _state.value.timeline.clips.firstOrNull()?.id)?.let { id -> apply("look") { editor.setLook(it, id, look, all || selectedClip == null) } }
    fun setCanvas(canvas: Canvas) = apply("canvas") { editor.setCanvas(it, canvas) }
    // ---- Captions on the preview (issue #71) ------------------------------------------------

    /** Opens an empty caption on the preview, to be added at the playhead. */
    fun startCaption() {
        player.pause()
        _state.update { it.copy(editing = CaptionEdit(null, "", CaptionStyle().verticalPosition), selected = null) }
    }

    /** Opens the selected caption's text and place on the preview. */
    fun editCaption() {
        val c = selectedCaptionOrNull() ?: return
        player.pause()
        // The text in the language being shown: that is the one typing changes (issue #105).
        _state.update { it.copy(editing = CaptionEdit(c.id, c.textIn(history.current.shownLanguage), c.style.verticalPosition)) }
    }

    fun cancelCaption() = _state.update { it.copy(editing = null) }

    /**
     * Saves the caption typed on the preview. A new one starts at the playhead for
     * [NEW_CAPTION_SECONDS] (earlier near the end) and stays selected. Blank text saves nothing.
     */
    fun finishCaption(text: String, verticalPosition: Float) {
        val edit = _state.value.editing ?: return
        _state.update { it.copy(editing = null) }
        if (text.isBlank()) return
        val t = history.current
        if (edit.id == null) {
            val frames = NEW_CAPTION_SECONDS * t.rate.numerator / t.rate.denominator
            val range = CaptionTiming.at(_state.value.playhead, frames, t.durationFrames) ?: return
            val style = CaptionStyle(verticalPosition = verticalPosition)
            if (apply("caption") { editor.addCaption(it, range, text, style) }) {
                val added = history.current.captions.firstOrNull { it.id !in t.captions.map { c -> c.id } }?.id
                _state.update { it.copy(selectedCaption = added, done = EditDone.CAPTION_ADDED) }
            }
        } else {
            val c = t.captions.firstOrNull { it.id == edit.id } ?: return
            if (c.textIn(t.shownLanguage) == text.trim() && c.style.verticalPosition == verticalPosition) return
            // One edit, one Undo: the place for every language, the text for the shown one.
            val changed = apply("edit caption") { tl ->
                when (val placed = editor.updateCaption(tl, c.id, c.range, c.text, c.style.copy(verticalPosition = verticalPosition))) {
                    is EditResult.Applied -> editor.setCaptionText(placed.timeline, c.id, text)
                    else -> placed
                }
            }
            if (changed) {
                _state.update { it.copy(done = EditDone.CAPTION_EDITED) }
            }
        }
    }

    private var autoJob: Job? = null

    /** Spoken languages this phone can recognise, each checked on the phone (issue #107). */
    suspend fun speechLanguages(): List<Pair<java.util.Locale, app.rakho.speech.SpeechAvailability>> =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            app.rakho.speech.AutoCaptions.candidates(runCatching { graph.voskSpeech.models.map { it.locale } }.getOrDefault(emptyList())).mapNotNull { locale ->
                val status = try { graph.speech.availability(locale) } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    app.rakho.speech.SpeechAvailability.UNAVAILABLE
                }
                (locale to status).takeIf { status != app.rakho.speech.SpeechAvailability.UNAVAILABLE }
            }
        }

    /**
     * Captions from the video's speech in [locale] (issue #107), added as one edit, so one Undo
     * removes them all; with [replace], they take the place of the existing captions.
     */
    fun autoCaption(locale: java.util.Locale, replace: Boolean) {
        if (autoJob?.isActive == true) return
        player.pause()
        _state.update { it.copy(autoFailure = null) }
        autoJob = viewModelScope.launch {
            try {
                val t = history.current
                val sources = _state.value.sources
                val hasSound = t.clips.any { c -> !c.muted && c.volume > 0f && sources[c.sourceId]?.hasAudio == true }
                val drafts = app.rakho.speech.AutoCaptions(graph.speech) { timeline, file ->
                    val render = RenderGraph({ uris.getValue(it) }, { sources.getValue(it).durationUs }, hasAudio = { sources[it]?.hasAudio == true })
                    graph.renderer.renderAudio(render.audio(timeline), OutputProfile.of(Quality.P720, timeline.canvas.aspect), file)
                }.run(t, hasSound, locale, java.io.File(graph.appContext.cacheDir, "speech")) { p -> _state.update { it.copy(autoCaptioning = p) } }
                val added = apply("auto captions") { tl ->
                    val start = if (replace) tl.copy(captions = emptyList(), shownLanguage = null) else tl
                    drafts.fold(editor.setCaptionLanguage(start, locale.language)) { r, d ->
                        if (r is EditResult.Applied) editor.addCaption(r.timeline, d.range, d.text) else r
                    }
                }
                _state.update { it.copy(autoCaptioning = null, done = if (added) EditDone.AUTO_CAPTIONED else it.done, donePercent = drafts.size) }
            } catch (e: app.rakho.speech.AutoCaptions.Failure.Unavailable) {
                _state.update { it.copy(autoFailure = AutoCaptionFailure.UNAVAILABLE) }
            } catch (e: app.rakho.speech.AutoCaptions.Failure.NoSpeech) {
                _state.update { it.copy(autoFailure = AutoCaptionFailure.NO_SPEECH) }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.w(TAG, "auto captions failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(autoFailure = AutoCaptionFailure.ERROR) }
            } finally {
                _state.update { it.copy(autoCaptioning = null) }
            }
        }
    }

    fun cancelAutoCaption() {
        autoJob?.cancel()
        _state.update { it.copy(autoCaptioning = null) }
    }

    private var translationJob: Job? = null

    /** Models on the phone, for the Translate sheet. */
    suspend fun downloadedLanguages(): Set<String> = runCatching { graph.translation.downloaded() }.getOrDefault(emptySet())

    /**
     * Translates every caption from [from] into [targets] on the phone (issue #106), then adds
     * all of them, with the captions' own language, as one edit: one Undo removes the run.
     */
    fun translateCaptions(from: String, targets: List<String>, wifiOnly: Boolean, replaceEdited: Boolean) {
        if (translationJob?.isActive == true || targets.isEmpty()) return
        _state.update { it.copy(translateFailed = null, untranslated = 0) }
        translationJob = viewModelScope.launch {
            try {
                val captions = history.current.captions
                val result = app.rakho.translate.CaptionTranslation(graph.translation)
                    .run(captions, from, targets, wifiOnly) { p -> _state.update { it.copy(translating = p) } }
                val changed = apply("translate captions") { t ->
                    result.texts.entries.fold(editor.setCaptionLanguage(t, from)) { r, (language, texts) ->
                        if (r is EditResult.Applied) editor.setTranslations(r.timeline, language, texts, replaceEdited) else r
                    }
                }
                _state.update { it.copy(translating = null, untranslated = result.untranslated, done = if (changed) EditDone.TRANSLATED else it.done) }
            } catch (e: app.rakho.translate.CaptionTranslation.Failed) {
                _state.update { it.copy(translating = null, translateFailed = e.language) }
            } finally {
                _state.update { it.copy(translating = null) }
            }
        }
    }

    fun cancelTranslation() {
        translationJob?.cancel()
        _state.update { it.copy(translating = null) }
    }

    /** Shows (and burns in) a caption language, or the original when null (issue #105). */
    fun showLanguage(language: String?) {
        if (history.current.shownLanguage == language) return
        apply("caption language") { editor.setShownLanguage(it, language) }
    }

    /** Moves or resizes a caption on the timeline. */
    fun retimeCaption(id: CaptionId, range: FrameRange) {
        val c = history.current.captions.firstOrNull { it.id == id } ?: return
        if (c.range == range) return
        if (apply("caption timing") { editor.updateCaption(it, id, range, c.text, c.style) }) _state.update { it.copy(done = EditDone.CAPTION_TIMED) }
    }

    fun deleteCaption() {
        val c = selectedCaptionOrNull() ?: return
        if (apply("remove caption") { editor.removeCaption(it, c.id) }) _state.update { it.copy(selectedCaption = null, done = EditDone.CAPTION_DELETED) }
    }

    private fun selectedCaptionOrNull() = _state.value.selectedCaption?.let { id -> history.current.captions.firstOrNull { it.id == id } }
    fun styleCaptions(style: CaptionStyle) = apply("caption style") { editor.styleAllCaptions(it, style) }
    fun setMusicGain(gain: Float) {
        val m = _state.value.timeline.music ?: return
        if (m.gain == gain) return
        if (apply("music volume") { editor.setMusic(it, m.copy(gain = gain)) }) _state.update { it.copy(done = EditDone.MUSIC_VOLUME, donePercent = percent(gain)) }
    }

    fun removeMusic() {
        if (_state.value.timeline.music == null) return
        if (apply("remove music") { editor.setMusic(it, null) }) _state.update { it.copy(done = EditDone.MUSIC_REMOVED) }
    }

    /** Adds a picked audio file as the music bed. */
    fun pickMusic(uri: Uri) {
        viewModelScope.launch {
            val grant = try {
                graph.appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                GrantState.PERSISTED
            } catch (_: SecurityException) {
                GrantState.TEMPORARY
            }
            val probe = graph.prober.probe(SourceId(UUID.randomUUID().toString()), uri) as? ProbeResult.Readable ?: run {
                _state.update { it.copy(rejection = "unreadable audio") }
                return@launch
            }
            graph.sources.save(probe.info, uri.toString(), probe.displayName, probe.mimeType, grant)
            uris[probe.info.id] = uri
            _state.update { it.copy(sources = it.sources + (probe.info.id to probe.info)) }
            if (apply("music") { editor.setMusic(it, MusicTrack(probe.info.id)) }) _state.update { it.copy(done = EditDone.MUSIC_ADDED) }
        }
    }

    fun undo() {
        _state.update { it.copy(trimmedTo = null, done = null) }
        move(history.undo(), "undo")
    }
    fun redo() = move(history.redo(), "redo")
    fun dismissMessages() = _state.update { it.copy(effects = null, rejection = null) }

    /** Applies an edit; returns whether it was accepted. */
    private fun apply(label: String, edit: (Timeline) -> EditResult): Boolean =
        when (val r = edit(history.current)) {
            is EditResult.Rejected -> {
                _state.update { it.copy(rejection = r.reason.toString()) }
                false
            }
            is EditResult.Applied -> {
                val e = r.effects
                val notable = e.trimmedCaptions.size + e.removedCaptions.size + e.shiftedCaptions.size > 0
                move(history.commit(r.timeline), label, if (notable) e else null)
                true
            }
        }

    private fun move(next: EditHistory, label: String, effects: EditEffects? = null) {
        if (next === history) return
        history = next
        _state.update {
            it.copy(timeline = next.current, canUndo = next.canUndo, canRedo = next.canRedo, effects = effects, rejection = null,
                selected = it.selected?.takeIf { i -> i in next.current.clips.indices },
                selectedCaption = it.selectedCaption?.takeIf { id -> next.current.captions.any { c -> c.id == id } },
                save = SaveStatus.SAVING, playhead = it.playhead.coerceAtMost((next.current.durationFrames - 1).coerceAtLeast(0)))
        }
        refreshPreview()
        persist(label)
    }

    /** Saves the current timeline. Serialized so revisions are written in order. */
    fun persist(label: String = "retry") {
        viewModelScope.launch {
            saveLock.withLock {
                val timeline = history.current
                when (val r = graph.projects.commit(projectId, revisionId, timeline, label)) {
                    is SaveResult.Saved -> {
                        revisionId = r.revisionId
                        if (history.current == timeline) _state.update { it.copy(save = SaveStatus.SAVED) }
                    }
                    is SaveResult.Conflict, SaveResult.ProjectMissing, is SaveResult.Failed -> _state.update { it.copy(save = SaveStatus.FAILED) }
                }
                graph.projects.pruneHistory(projectId, graph.preferences.historyToKeep)
            }
        }
    }

    /**
     * The export sheet's qualities for this project's canvas: each one this phone's encoder can
     * make (in either orientation, issue #47), whether it can also make each as a smaller HEVC
     * file (issue #87), and the one to select first (issue #69).
     */
    suspend fun qualityChoices(): Pair<List<QualityOption>, Quality?> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
        val s = _state.value
        val supported = Quality.entries.associateWith { q ->
            graph.capabilities.check(OutputProfile.of(q, s.timeline.canvas.aspect), emptyList()).encoderSupportsProfile
        }
        val smaller = Quality.entries.associateWith { q ->
            graph.capabilities.check(OutputProfile.of(q, s.timeline.canvas.aspect, smaller = true), emptyList()).encoderSupportsProfile
        }
        val sourceShortEdge = s.timeline.sourceIds.mapNotNull { s.sources[it] }
            .filter { it.hasVideo && it.width > 0 && it.height > 0 }
            .maxOfOrNull { minOf(it.width, it.height) }
        QualityChoice.of(supported, sourceShortEdge, smaller)
    }

    /** Starts (or returns the open) export job for the saved revision. */
    fun export(quality: Quality, smaller: Boolean, rescue: Boolean, onJob: (String) -> Unit) {
        viewModelScope.launch {
            saveLock.withLock {
                if (_state.value.save != SaveStatus.SAVED) return@launch
                val t = history.current
                val started = graph.exports.startOrGet(UUID.randomUUID().toString(), UUID.randomUUID().toString(), projectId,
                    revisionId, OutputProfile.of(quality, t.canvas.aspect, smaller = smaller), t.durationFrames, rescue)
                player.pause()
                try {
                    graph.launcher.start(started.job.id)
                } catch (e: RuntimeException) {
                    app.rakho.diagnostics.CrashReports.record(graph.appContext, e, "start export")
                }
                onJob(started.job.id)
            }
        }
    }

    override fun onCleared() {
        ticker?.cancel()
        thumbnails.close()
        player.release()
    }

    private companion object {
        const val TAG = "RakhoEditor"
        const val NEW_CAPTION_SECONDS = 3L
    }
}
