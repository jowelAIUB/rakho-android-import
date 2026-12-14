package app.rakho.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.ui.theme.Rakho
import kotlin.math.roundToInt

/**
 * Typing a caption on the preview itself (issue #71), where it will appear in the video. The
 * grip beside it drags it up or down; "Move up"/"Move down" do the same for TalkBack. Done
 * saves, Cancel leaves the project as it was. Drawn over the preview frame, which already has
 * the project's aspect ratio, so the position fraction matches the export's.
 */
@Composable
internal fun CaptionEditor(edit: CaptionEdit, onDone: (String, Float) -> Unit, onCancel: () -> Unit, modifier: Modifier = Modifier) {
    val text = remember(edit) { TextFieldState(edit.text) }
    var position by remember(edit) { mutableFloatStateOf(edit.verticalPosition) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(edit) { focus.requestFocus() }
    val up = stringResource(R.string.caption_move_up)
    val down = stringResource(R.string.caption_move_down)
    val placeLabel = stringResource(R.string.percent, (position * 100).roundToInt())

    BoxWithConstraints(modifier.fillMaxSize().background(Rakho.Canvas.copy(alpha = 0.35f)).testTag("caption_editor")) {
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val density = LocalDensity.current
        Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onCancel) { Text(stringResource(R.string.cancel), color = Rakho.Text) }
            Box(Modifier.weight(1f))
            TextButton({ onDone(text.text.toString(), position) }) { Text(stringResource(R.string.done), color = Rakho.Action) }
        }
        // The caption block, centred where it will sit in the video.
        val blockHalf = with(density) { 28.dp.toPx() }
        Row(
            Modifier.fillMaxWidth().offset { IntOffset(0, (position * heightPx - blockHalf).roundToInt()) }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicTextField(
                text,
                textStyle = MaterialTheme.typography.titleMedium.copy(color = Rakho.Text, textAlign = TextAlign.Center),
                cursorBrush = SolidColor(Rakho.Action),
                modifier = Modifier.weight(1f).widthIn(min = 80.dp).background(Rakho.Canvas.copy(alpha = 0.75f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp).focusRequester(focus).testTag("caption_field")
                    .semantics { contentDescription = "caption" },
                decorator = { inner ->
                    Box(contentAlignment = Alignment.Center) {
                        if (text.text.isEmpty()) Text(stringResource(R.string.caption_hint), color = Rakho.Muted, style = MaterialTheme.typography.titleMedium)
                        inner()
                    }
                },
            )
            // Grip: drag to place the caption higher or lower in the frame.
            Box(
                Modifier.padding(start = 8.dp).size(40.dp).background(Rakho.Raised, RoundedCornerShape(20.dp))
                    .pointerInput(heightPx) {
                        detectVerticalDragGestures { change, dy ->
                            change.consume()
                            position = (position + dy / heightPx).coerceIn(MIN_POSITION, MAX_POSITION)
                        }
                    }
                    .semantics {
                        contentDescription = up + " / " + down
                        stateDescription = placeLabel
                        customActions = listOf(
                            CustomAccessibilityAction(up) { position = (position - STEP).coerceAtLeast(MIN_POSITION); true },
                            CustomAccessibilityAction(down) { position = (position + STEP).coerceAtMost(MAX_POSITION); true },
                        )
                    }
                    .testTag("caption_grip"),
                contentAlignment = Alignment.Center,
            ) { Text("↕", color = Rakho.Text) }
        }
    }
}

private const val MIN_POSITION = 0.1f
private const val MAX_POSITION = 0.9f
private const val STEP = 0.05f
