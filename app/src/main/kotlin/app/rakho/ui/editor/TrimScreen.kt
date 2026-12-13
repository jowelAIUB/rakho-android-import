package app.rakho.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.domain.time.FrameRate
import app.rakho.domain.time.formatTimecode
import app.rakho.ui.theme.Rakho
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Which end of the selection a change moved; the preview shows the frame at that end. */
enum class TrimEnd { START, END }

/**
 * Full-screen trim view: the preview, the whole clip as a filmstrip with a draggable handle at
 * each end, the area outside the selection dimmed, and live start, end and length labels.
 * Stateless: the caller owns the selection and the preview player.
 *
 * @param onChange the new selection and the frame the preview should show.
 * @param preview the preview surface, or nothing (tests, or a source that cannot be read).
 */
@Composable
fun TrimScreen(
    title: String,
    rate: FrameRate,
    selection: TrimSelection,
    aspect: Float,
    thumbnails: List<ImageBitmap?>,
    playing: Boolean,
    onChange: (TrimSelection, TrimEnd) -> Unit,
    onTogglePlay: () -> Unit,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    preview: @Composable () -> Unit = {},
) {
    BackHandler(onBack = onCancel)
    Column(Modifier.fillMaxSize().background(Rakho.Canvas)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onCancel) { Icon(Icons.Filled.Close, stringResource(R.string.cancel)) }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Button(onDone, colors = ButtonDefaults.buttonColors(containerColor = Rakho.Action, contentColor = Rakho.OnAction)) {
                Text(stringResource(R.string.done))
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(aspect, matchHeightConstraintsFirst = true).clip(RoundedCornerShape(16.dp)).background(Rakho.Surface)) {
                preview()
            }
        }

        // Live result: what the clip will be once Done is tapped.
        Text(stringResource(R.string.trim_length, formatTimecode(selection.length, rate)),
            style = MaterialTheme.typography.headlineSmall, color = Rakho.Action,
            modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${stringResource(R.string.trim_start)}  ${formatTimecode(selection.start, rate)}",
                style = MaterialTheme.typography.labelLarge, color = Rakho.Muted, modifier = Modifier.weight(1f))
            FilledIconButton(onTogglePlay, Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Rakho.Raised, contentColor = Rakho.Text)) {
                val description = stringResource(if (playing) R.string.pause else R.string.trim_play_range)
                if (playing) PauseGlyph(description) else Icon(Icons.Filled.PlayArrow, description)
            }
            Text("${stringResource(R.string.trim_end)}  ${formatTimecode(selection.end, rate)}",
                style = MaterialTheme.typography.labelLarge, color = Rakho.Muted, modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }

        TrimTrack(selection, rate, thumbnails, onChange, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))

        // Frame-exact steps: the accessible alternative to dragging.
        val second = rate.frameAt(FrameRate.MICROS).coerceAtLeast(1)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            Stepper(stringResource(R.string.trim_start), second,
                { onChange(selection.withStart(selection.start + it), TrimEnd.START) })
            Stepper(stringResource(R.string.trim_end), second,
                { onChange(selection.withEnd(selection.end + it), TrimEnd.END) })
        }
    }
}

/** Two bars; the core icon set has no pause icon and the extended set is not worth its size. */
@Composable
private fun PauseGlyph(description: String) {
    Row(Modifier.size(24.dp).semantics { contentDescription = description }, horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(5.dp).height(16.dp).background(Rakho.Text, RoundedCornerShape(1.dp)))
        Box(Modifier.width(4.dp))
        Box(Modifier.width(5.dp).height(16.dp).background(Rakho.Text, RoundedCornerShape(1.dp)))
    }
}

@Composable
private fun Stepper(label: String, second: Long, move: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.weight(1f), color = Rakho.Muted)
        androidx.compose.material3.TextButton({ move(-second) }) { Text("−1s") }
        androidx.compose.material3.TextButton({ move(-1) }) { Text("−1f") }
        androidx.compose.material3.TextButton({ move(1) }) { Text("+1f") }
        androidx.compose.material3.TextButton({ move(second) }) { Text("+1s") }
    }
}

private val HandleWidth = 24.dp
private val TrackHeight = 64.dp
private val Dim = Color(0xB3101113)

/** The filmstrip of the whole source, the dimmed outside, the selection frame and two handles. */
@Composable
private fun TrimTrack(
    selection: TrimSelection,
    rate: FrameRate,
    thumbnails: List<ImageBitmap?>,
    onChange: (TrimSelection, TrimEnd) -> Unit,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(selection)
    val change by rememberUpdatedState(onChange)
    BoxWithConstraints(modifier.fillMaxWidth().height(TrackHeight)) {
        val density = LocalDensity.current
        val handlePx = with(density) { HandleWidth.toPx() }
        val trackPx = (constraints.maxWidth - 2 * handlePx).coerceAtLeast(1f)
        val startX = handlePx + selection.fraction(selection.start) * trackPx
        val endX = handlePx + selection.fraction(selection.end) * trackPx

        Row(Modifier.padding(horizontal = HandleWidth).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(Rakho.Raised)) {
            for (thumb in thumbnails) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (thumb != null) Image(thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
        }
        Canvas(Modifier.fillMaxSize()) {
            val h = size.height
            val edge = 3.dp.toPx()
            drawRect(Dim, Offset(handlePx, 0f), Size((startX - handlePx).coerceAtLeast(0f), h))
            drawRect(Dim, Offset(endX, 0f), Size((handlePx + trackPx - endX).coerceAtLeast(0f), h))
            drawRect(Rakho.Action, Offset(startX, 0f), Size(endX - startX, edge))
            drawRect(Rakho.Action, Offset(startX, h - edge), Size(endX - startX, edge))
        }

        val second = rate.frameAt(FrameRate.MICROS).coerceAtLeast(1)
        TrimHandle(
            label = stringResource(R.string.trim_handle_start),
            frame = selection.start, rate = rate, sourceFrames = selection.sourceFrames, second = second,
            x = startX - handlePx,
            set = { change(current.withStart(it), TrimEnd.START) },
            frameAt = { x -> current.frameAt(x / trackPx) },
            originX = { current.fraction(current.start) * trackPx },
            current = { current.start },
        )
        TrimHandle(
            label = stringResource(R.string.trim_handle_end),
            frame = selection.end, rate = rate, sourceFrames = selection.sourceFrames, second = second,
            x = endX,
            set = { change(current.withEnd(it), TrimEnd.END) },
            frameAt = { x -> current.frameAt((x - handlePx) / trackPx) },
            originX = { handlePx + current.fraction(current.end) * trackPx },
            current = { current.end },
        )
    }
}

/**
 * One draggable handle. TalkBack reads it as an adjustable control: swipe up or down (or the
 * volume keys) moves it, and the actions menu steps it by a frame or a second.
 *
 * @param x left edge of the handle in pixels.
 * @param frameAt the frame under a handle whose left edge is at the given x.
 * @param originX the current handle's left edge, read when a drag starts.
 */
@Composable
private fun TrimHandle(
    label: String,
    frame: Long,
    rate: FrameRate,
    sourceFrames: Long,
    second: Long,
    x: Float,
    set: (Long) -> Unit,
    frameAt: (Float) -> Long,
    originX: () -> Float,
    current: () -> Long,
) {
    var dragX by remember { mutableFloatStateOf(0f) }
    val time = formatTimecode(frame, rate)
    val laterFrame = stringResource(R.string.trim_later_frame)
    val earlierFrame = stringResource(R.string.trim_earlier_frame)
    val laterSecond = stringResource(R.string.trim_later_second)
    val earlierSecond = stringResource(R.string.trim_earlier_second)
    Box(
        Modifier
            .offset { IntOffset(x.roundToInt(), 0) }
            .width(HandleWidth).fillMaxHeight()
            .background(Rakho.Action, RoundedCornerShape(6.dp))
            .pointerInput(Unit) {
                detectHorizontalDragGestures(onDragStart = { dragX = originX() }) { change, dx ->
                    change.consume()
                    dragX += dx
                    set(frameAt(dragX))
                }
            }
            .semantics {
                contentDescription = label
                stateDescription = time
                progressBarRangeInfo = ProgressBarRangeInfo(frame.toFloat(), 0f..sourceFrames.toFloat())
                setProgress { target -> set(target.roundToLong()); true }
                customActions = listOf(
                    CustomAccessibilityAction(earlierFrame) { set(current() - 1); true },
                    CustomAccessibilityAction(laterFrame) { set(current() + 1); true },
                    CustomAccessibilityAction(earlierSecond) { set(current() - second); true },
                    CustomAccessibilityAction(laterSecond) { set(current() + second); true },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.width(3.dp).height(20.dp).background(Rakho.OnAction, RoundedCornerShape(2.dp)))
    }
}
