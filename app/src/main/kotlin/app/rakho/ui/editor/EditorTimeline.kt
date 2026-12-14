package app.rakho.ui.editor

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.domain.layout.CaptionTiming
import app.rakho.domain.layout.Filmstrip
import app.rakho.domain.layout.Reorder
import app.rakho.domain.layout.Tile
import app.rakho.domain.layout.TimelineScale
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.SourceId
import app.rakho.domain.time.FrameRange
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.formatTimecode
import app.rakho.ui.theme.Rakho
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * The editor's timeline (issue #36): each clip as a filmstrip of its own frames, captions and
 * music in rows beneath, under a fixed centre playhead. Dragging the timeline scrubs the
 * preview; while playing, the timeline scrolls with the playhead. Tapping a clip selects it;
 * tapping anywhere else clears the selection.
 *
 * @param thumbnail a small frame of a source at a time, or null; called off the main thread.
 */
@Composable
internal fun EditorTimeline(
    timeline: Timeline,
    playhead: Long,
    selected: Int?,
    missing: Set<SourceId>,
    thumbnail: suspend (SourceId, Long) -> ImageBitmap?,
    onScrub: (Long) -> Unit,
    onSelect: (Int?) -> Unit,
    onCaptions: () -> Unit,
    onMusic: () -> Unit,
    modifier: Modifier = Modifier,
    /** Sources without an audio track: their clips show "No sound" (issue #35). */
    noAudio: Set<SourceId> = emptySet(),
    onAddMusic: () -> Unit = {},
    /** Moves the clip at the first index to the second (issue #70). */
    onMove: (Int, Int) -> Unit = { _, _ -> },
    /** The caption selected on the timeline, with handles to resize it (issue #71). */
    selectedCaption: CaptionId? = null,
    onSelectCaption: (CaptionId) -> Unit = {},
    onRetimeCaption: (CaptionId, FrameRange) -> Unit = { _, _ -> },
) {
    val scale = TimelineScale(DP_PER_FRAME)
    val density = LocalDensity.current
    val pxPerDp = density.density
    val scroll = rememberScrollState()
    val dragged by scroll.interactionSource.collectIsDraggedAsState()
    // True from the user's first drag until the timeline stops moving (a fling included):
    // only then does scrolling move the playhead. Otherwise the playhead moves the timeline.
    var userDriven by remember { mutableStateOf(false) }
    val latestDuration by rememberUpdatedState(timeline.durationFrames)
    val scrub by rememberUpdatedState(onScrub)
    LaunchedEffect(dragged) { if (dragged) userDriven = true }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.isScrollInProgress to dragged }.collect { (moving, drag) -> if (!moving && !drag) userDriven = false }
    }
    LaunchedEffect(scroll) {
        snapshotFlow { scroll.value }.collect { px -> if (userDriven) scrub(scale.frameAt(px / pxPerDp, latestDuration)) }
    }
    LaunchedEffect(playhead, userDriven, timeline.durationFrames) {
        if (!userDriven) {
            val target = (scale.offsetOf(playhead) * pxPerDp).toInt()
            if (target != scroll.value) scroll.scrollTo(target)
        }
    }
    val noRipple = remember { MutableInteractionSource() }
    // Long-press drag to reorder (issue #70): the clip lifted, how far it has moved (dp), and
    // where it would land, with the clips it passed sliding into its place.
    var dragFrom by remember { mutableStateOf<Int?>(null) }
    var dragDx by remember { mutableFloatStateOf(0f) }
    val widths = timeline.clips.map { scale.offsetOf(it.frames) }
    val dropAt = dragFrom?.let { Reorder.target(widths, it, dragDx) }

    BoxWithConstraints(modifier.fillMaxWidth().clickable(noRipple, indication = null) { onSelect(null) }.testTag("timeline")) {
        val half = maxWidth / 2
        val viewportPx = constraints.maxWidth
        // Which half-screen the timeline is scrolled to: thumbnails are loaded around it, and the
        // layout recomposes only when it changes, not on every pixel of a scroll.
        val step = (viewportPx / 2).coerceAtLeast(1)
        val window by remember(step) { derivedStateOf { scroll.value / step } }
        val near = (window * step).toFloat()
        Column(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(vertical = 8.dp)) {
            // Clips
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(half))
                var startDp = 0f
                timeline.clips.forEachIndexed { i, clip ->
                    val width = scale.offsetOf(clip.frames)
                    val left = startDp
                    startDp += width
                    // Thumbnails only for clips near the screen, so a long project doesn't decode everything.
                    val visible = left * pxPerDp < near + viewportPx * 2f &&
                        (left + width) * pxPerDp > near - viewportPx * 1.5f
                    ClipStrip(
                        index = i,
                        label = "${i + 1} · ${formatTimecode(clip.frames, timeline.rate)}",
                        width = width.dp,
                        selected = i == selected,
                        missing = clip.sourceId in missing,
                        sound = when {
                            clip.sourceId in noAudio -> Sound.NONE
                            clip.muted || clip.volume == 0f -> Sound.MUTED
                            else -> Sound.ON
                        },
                        tiles = if (visible) Filmstrip.tiles(width, TILE_DP, clip.sourceStartUs, timeline.rate.startUs(clip.frames)) else emptyList(),
                        source = clip.sourceId,
                        thumbnail = thumbnail,
                        onClick = { onSelect(i) },
                        lifted = dragFrom == i,
                        offsetDp = when (val from = dragFrom) {
                            null -> 0f
                            i -> dragDx
                            else -> Reorder.shift(i, from, dropAt!!, widths[from])
                        },
                        last = i == timeline.clips.lastIndex,
                        onLift = { dragFrom = i; dragDx = 0f },
                        onDrag = { dragDx += it },
                        onDrop = {
                            val from = dragFrom
                            val to = from?.let { Reorder.target(widths, it, dragDx) }
                            dragFrom = null
                            dragDx = 0f
                            if (from != null && to != null && to != from) onMove(from, to)
                        },
                        onMove = onMove,
                    )
                }
                Spacer(Modifier.width(half))
            }
            Spacer(Modifier.height(4.dp))
            // Captions
            val total = scale.offsetOf(timeline.durationFrames).dp
            Row {
                Spacer(Modifier.width(half))
                Box(Modifier.width(total).height(CAPTION_ROW_HEIGHT).clickable(onClick = onCaptions)
                    .semantics { contentDescription = "captions" }.testTag("timeline_captions")) {
                    // In the language being shown (issue #105).
                    timeline.shownCaptions.forEachIndexed { i, cap ->
                        CaptionBlock(cap, i, cap.id == selectedCaption, timeline, { onSelectCaption(cap.id) }, { onRetimeCaption(cap.id, it) })
                    }
                }
                Spacer(Modifier.width(half))
            }
            Spacer(Modifier.height(4.dp))
            // Music: the bar once added, otherwise "+ Add music" where it will go.
            if (timeline.music == null) {
                Row {
                    Spacer(Modifier.width(half))
                    Box(Modifier.height(ROW_HEIGHT).border(1.dp, Rakho.Muted, RoundedCornerShape(6.dp))
                        .clickable(onClick = onAddMusic).padding(horizontal = 10.dp).testTag("timeline_add_music"),
                        contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.music_add), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }
            timeline.music?.let {
                Row {
                    Spacer(Modifier.width(half))
                    Box(Modifier.width(total).height(ROW_HEIGHT).background(Rakho.Action.copy(alpha = 0.18f), RoundedCornerShape(6.dp))
                        .clickable(onClick = onMusic).padding(horizontal = 6.dp).testTag("timeline_music"),
                        contentAlignment = Alignment.CenterStart) {
                        Text(stringResource(R.string.timeline_music), style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                    Spacer(Modifier.width(half))
                }
            }
        }
        // The fixed centre playhead, over every row.
        Box(Modifier.matchParentSize(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.width(2.dp).fillMaxHeight().background(Rakho.Text).testTag("playhead"))
        }
    }
}

@Composable
private fun ClipStrip(
    index: Int,
    label: String,
    width: Dp,
    selected: Boolean,
    missing: Boolean,
    sound: Sound,
    tiles: List<Tile>,
    source: SourceId,
    thumbnail: suspend (SourceId, Long) -> ImageBitmap?,
    onClick: () -> Unit,
    lifted: Boolean,
    offsetDp: Float,
    last: Boolean,
    onLift: () -> Unit,
    onDrag: (Float) -> Unit,
    onDrop: () -> Unit,
    onMove: (Int, Int) -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    val density = LocalDensity.current.density
    val slide by animateFloatAsState(offsetDp, label = "slide")
    val latestLift by rememberUpdatedState(onLift)
    val latestDrag by rememberUpdatedState(onDrag)
    val latestDrop by rememberUpdatedState(onDrop)
    val earlier = stringResource(R.string.move_earlier)
    val later = stringResource(R.string.move_later)
    val soundLabel = when (sound) {
        Sound.ON -> null
        Sound.MUTED -> stringResource(R.string.timeline_muted)
        Sound.NONE -> stringResource(R.string.timeline_no_sound)
    }
    Box(
        Modifier.width(width).height(CLIP_HEIGHT)
            .zIndex(if (lifted) 1f else 0f)
            .graphicsLayer {
                // The held clip follows the finger exactly; the others glide aside.
                translationX = (if (lifted) offsetDp else slide) * density
                if (lifted) { scaleX = 1.04f; scaleY = 1.12f; shadowElevation = 12f * density }
            }
            .pointerInput(index) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { latestLift() },
                    onDrag = { change, amount -> change.consume(); latestDrag(amount.x / density) },
                    onDragEnd = { latestDrop() },
                    onDragCancel = { latestDrop() },
                )
            }
            .padding(horizontal = 1.dp).clip(shape)
            .background(if (missing) Rakho.Warning else Rakho.Raised)
            .then(if (selected) Modifier.border(3.dp, Rakho.Action, shape) else Modifier)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = listOfNotNull(label, soundLabel).joinToString(", ")
                this.selected = selected
                // The same moves without dragging, for TalkBack and switch access.
                customActions = listOfNotNull(
                    CustomAccessibilityAction(earlier) { onMove(index, index - 1); true }.takeIf { index > 0 },
                    CustomAccessibilityAction(later) { onMove(index, index + 1); true }.takeIf { !last },
                )
            }
            .testTag("clip_$index"),
    ) {
        Row(Modifier.fillMaxHeight()) {
            for (tile in tiles) {
                val image by produceState<ImageBitmap?>(null, source, tile.sourceUs) { value = thumbnail(source, tile.sourceUs) }
                Box(Modifier.width(tile.width.dp).fillMaxHeight()) {
                    image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().fillMaxHeight()) }
                }
            }
        }
        Text(label, style = MaterialTheme.typography.labelSmall, color = Rakho.Text, maxLines = 1,
            modifier = Modifier.padding(4.dp).background(Rakho.Canvas.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
        // Speaker badge: on, muted (orange) or no sound at all (grey).
        Icon(
            if (sound == Sound.ON) AudioIcons.On else AudioIcons.Off, contentDescription = null,
            tint = when (sound) { Sound.ON -> Rakho.Text; Sound.MUTED -> Rakho.Warning; Sound.NONE -> Rakho.Muted },
            modifier = Modifier.align(Alignment.BottomStart).padding(4.dp).size(18.dp)
                .background(Rakho.Canvas.copy(alpha = 0.6f), RoundedCornerShape(4.dp)).padding(2.dp).testTag("sound_$index"),
        )
    }
}

/**
 * One caption on the timeline (issue #71). Tap selects it. Long-press and drag slides it; once
 * selected, its edge handles drag its start and end. The block follows the finger and the edit is
 * committed once, on release. TalkBack gets the same moves as actions, half a second at a time.
 */
@Composable
private fun CaptionBlock(cap: Caption, index: Int, selected: Boolean, timeline: Timeline, onSelect: () -> Unit, onRetime: (FrameRange) -> Unit) {
    val density = LocalDensity.current.density
    val duration = timeline.durationFrames
    var preview by remember(cap.range, duration) { mutableStateOf(cap.range) }
    val latest by rememberUpdatedState(onRetime)
    val step = timeline.rate.numerator.toLong() / timeline.rate.denominator / 2
    val earlier = stringResource(R.string.move_earlier)
    val later = stringResource(R.string.move_later)
    val longer = stringResource(R.string.caption_longer)
    val shorter = stringResource(R.string.caption_shorter)
    val description = stringResource(R.string.caption_block, cap.text,
        formatTimecode(cap.range.start, timeline.rate), formatTimecode(cap.range.end, timeline.rate))
    val shape = RoundedCornerShape(6.dp)
    fun frames(dxDp: Float): Long = (dxDp / DP_PER_FRAME).roundToLong()
    Box(
        Modifier.offset { IntOffset(((preview.start * DP_PER_FRAME) * density).roundToInt(), 0) }
            .width((preview.length * DP_PER_FRAME).dp).fillMaxHeight()
            .zIndex(if (selected) 1f else 0f)
            .background(Rakho.Caption.copy(alpha = if (selected) 0.55f else 0.3f), shape)
            .then(if (selected) Modifier.border(2.dp, Rakho.Caption, shape) else Modifier)
            .pointerInput(cap.range, duration) {
                var dx = 0f
                detectDragGesturesAfterLongPress(
                    onDragStart = { dx = 0f },
                    onDrag = { change, amount -> change.consume(); dx += amount.x / density; preview = CaptionTiming.move(cap.range, frames(dx), duration) },
                    onDragEnd = { latest(preview) },
                    onDragCancel = { preview = cap.range },
                )
            }
            .clickable(onClick = onSelect)
            .semantics {
                contentDescription = description
                this.selected = selected
                customActions = listOf(
                    CustomAccessibilityAction(earlier) { latest(CaptionTiming.move(cap.range, -step, duration)); true },
                    CustomAccessibilityAction(later) { latest(CaptionTiming.move(cap.range, step, duration)); true },
                    CustomAccessibilityAction(longer) { latest(CaptionTiming.moveEnd(cap.range, step, duration)); true },
                    CustomAccessibilityAction(shorter) { latest(CaptionTiming.moveEnd(cap.range, -step, duration)); true },
                )
            }
            .testTag("caption_$index"),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(cap.text, style = MaterialTheme.typography.labelSmall, maxLines = 1, modifier = Modifier.padding(horizontal = HANDLE + 2.dp))
        if (selected) {
            for (start in listOf(true, false)) {
                Box(
                    Modifier.align(if (start) Alignment.CenterStart else Alignment.CenterEnd).width(HANDLE).fillMaxHeight()
                        .background(Rakho.Caption, shape)
                        .pointerInput(cap.range, duration, start) {
                            var dx = 0f
                            detectHorizontalDragGestures(
                                onDragStart = { dx = 0f },
                                onHorizontalDrag = { change, amount ->
                                    change.consume()
                                    dx += amount / density
                                    preview = if (start) CaptionTiming.moveStart(cap.range, frames(dx)) else CaptionTiming.moveEnd(cap.range, frames(dx), duration)
                                },
                                onDragEnd = { latest(preview) },
                                onDragCancel = { preview = cap.range },
                            )
                        }
                        .testTag(if (start) "caption_start" else "caption_end"),
                )
            }
        }
    }
}

/** What a clip's speaker badge shows. */
private enum class Sound { ON, MUTED, NONE }

/** 1 dp per frame: 30 dp a second, so a 10 s clip is about one phone width. */
private const val DP_PER_FRAME = 1f
private const val TILE_DP = 40f
private val CLIP_HEIGHT = 64.dp
private val ROW_HEIGHT = 28.dp
private val CAPTION_ROW_HEIGHT = 40.dp
private val HANDLE = 14.dp
