package app.rakho.ui.editor

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.res.stringResource
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.compose.PlayerSurface
import app.rakho.R
import app.rakho.domain.model.SourceInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private val SelectionSaver = listSaver<TrimSelection, Long>(
    save = { listOf(it.start, it.end, it.sourceFrames) },
    restore = { TrimSelection(it[0], it[1], it[2]) },
)

/**
 * The trim view for the selected clip. Its own player shows the whole source so a handle can be
 * dragged past the current cut; Play loops the selection. Nothing is saved until Done.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun TrimRoute(vm: EditorViewModel, s: EditorState, onClose: () -> Unit) {
    val index = s.selected
    val clip = s.timeline.clips.getOrNull(index)
    val info = clip?.let { s.sources[it.sourceId] }
    if (clip == null || info == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    val rate = s.timeline.rate
    val uri = vm.sourceUri(clip.sourceId)
    var selection by rememberSaveable(clip.id, stateSaver = SelectionSaver) { mutableStateOf(TrimSelection.of(clip, rate, info.durationUs)) }
    var playing by remember { mutableStateOf(false) }

    val context = LocalContext.current
    val player = remember(uri) { uri?.let { previewPlayer(context, it) } }
    DisposableEffect(player) { onDispose { player?.release() } }

    // Show the frame under the first handle when the view opens.
    LaunchedEffect(player) { player?.seekTo(rate.startUs(selection.start) / 1000) }
    // Play loops the selection, restarting whenever a handle moves.
    LaunchedEffect(player, playing, selection) {
        val p = player ?: return@LaunchedEffect
        if (!playing) { p.pause(); return@LaunchedEffect }
        val startMs = rate.startUs(selection.start) / 1000
        val endMs = rate.startUs(selection.end) / 1000
        if (p.currentPosition !in startMs until endMs) p.seekTo(startMs)
        p.play()
        while (isActive) {
            if (p.currentPosition >= endMs || p.playbackState == Player.STATE_ENDED) p.seekTo(startMs)
            delay(LOOP_POLL_MS)
        }
    }

    val thumbnails = rememberFilmstrip(context, uri, info)
    TrimScreen(
        title = stringResource(R.string.trim_title, index + 1),
        rate = rate,
        selection = selection,
        aspect = displayAspect(info),
        thumbnails = thumbnails,
        playing = playing,
        onChange = { next, end ->
            playing = false
            selection = next
            player?.seekTo(rate.startUs(if (end == TrimEnd.START) next.start else (next.end - 1).coerceAtLeast(0)) / 1000)
        },
        onTogglePlay = { playing = !playing },
        onCancel = onClose,
        onDone = {
            playing = false
            vm.applyTrim(selection)
            onClose()
        },
        preview = { if (player != null) PlayerSurface(player, Modifier.fillMaxSize()) },
    )
}

@OptIn(UnstableApi::class)
private fun previewPlayer(context: Context, uri: Uri): ExoPlayer =
    ExoPlayer.Builder(context).build().apply {
        // Exact seeks so the preview shows the very frame under the handle, not the nearest key frame.
        setSeekParameters(SeekParameters.EXACT)
        setMediaItem(MediaItem.fromUri(uri))
        prepare()
    }

/** Width over height as the clip is displayed, after its rotation. */
private fun displayAspect(info: SourceInfo): Float {
    if (info.width <= 0 || info.height <= 0) return 16f / 9f
    val rotated = info.rotationDegrees % 180 != 0
    return if (rotated) info.height.toFloat() / info.width else info.width.toFloat() / info.height
}

/** [FILMSTRIP_FRAMES] evenly spaced, small frames of the whole source, decoded off the main thread. */
@Composable
private fun rememberFilmstrip(context: Context, uri: Uri?, info: SourceInfo): List<ImageBitmap?> {
    val empty = List<ImageBitmap?>(FILMSTRIP_FRAMES) { null }
    val frames by produceState(empty, uri, info.durationUs) {
        if (uri == null) return@produceState
        value = withContext(Dispatchers.IO) { decodeFilmstrip(context, uri, info.durationUs) }
    }
    return frames
}

private fun decodeFilmstrip(context: Context, uri: Uri, durationUs: Long): List<ImageBitmap?> {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(context, uri)
        List(FILMSTRIP_FRAMES) { i ->
            val atUs = durationUs * (2 * i + 1) / (2 * FILMSTRIP_FRAMES)
            runCatching {
                retriever.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_PX, THUMB_PX)?.asImageBitmap()
            }.getOrNull()
        }
    } catch (_: RuntimeException) {
        // An unreadable source keeps the plain filmstrip; trimming still works.
        List(FILMSTRIP_FRAMES) { null }
    } finally {
        try {
            retriever.release()
        } catch (_: java.io.IOException) {
            // Nothing to do: the frames are already decoded.
        }
    }
}

private const val FILMSTRIP_FRAMES = 10
private const val THUMB_PX = 160
private const val LOOP_POLL_MS = 20L
