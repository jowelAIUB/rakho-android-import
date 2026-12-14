package app.rakho.ui.editor

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.ui.PrimaryButton
import app.rakho.ui.ValueSlider
import app.rakho.ui.theme.Rakho
import kotlin.math.roundToInt

/** Volume as people read it: 1.0 is 100 %. */
internal fun percent(gain: Float): Int = (gain * 100).roundToInt()

/**
 * A selected clip's sound (issue #35): volume 0–200 % with its percentage, and Mute. A clip
 * whose source has no audio track says so instead of offering controls that would do nothing.
 * Changes are committed when the slider is let go, so one drag is one Undo step.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VolumeSheet(clipNumber: Int, hasAudio: Boolean, volume: Float, muted: Boolean, onVolume: (Float) -> Unit, onMute: (Boolean) -> Unit) {
    Text(stringResource(R.string.volume_title, clipNumber), style = MaterialTheme.typography.titleLarge)
    if (!hasAudio) {
        Text(stringResource(R.string.no_audio), color = Rakho.Muted)
        return
    }
    var value by remember(volume) { mutableFloatStateOf(volume) }
    val label = stringResource(R.string.percent, percent(value))
    VolumeRow(stringResource(R.string.clip_volume), label, value, muted, onChange = { value = it }, onDone = { onVolume(value) }, tag = "clip_volume")
    // The whole row is the switch, so TalkBack reads "Mute clip, switch, on" as one control.
    Row(Modifier.toggleable(muted, role = Role.Switch, onValueChange = onMute).testTag("clip_mute"), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.clip_mute), Modifier.weight(1f))
        Switch(muted, onCheckedChange = null)
    }
}

/**
 * The music bed (issue #35): add one, or set its volume and remove it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MusicSheet(gain: Float?, onAdd: () -> Unit, onGain: (Float) -> Unit, onRemove: () -> Unit) {
    Text(stringResource(R.string.music_title), style = MaterialTheme.typography.titleLarge)
    if (gain == null) {
        Text(stringResource(R.string.music_none), color = Rakho.Muted)
        PrimaryButton(stringResource(R.string.music_add), onAdd)
        return
    }
    var value by remember(gain) { mutableFloatStateOf(gain) }
    VolumeRow(stringResource(R.string.music_volume), stringResource(R.string.percent, percent(value)), value, muted = false,
        onChange = { value = it }, onDone = { onGain(value) }, tag = "music_volume")
    TextButton(onRemove) { Text(stringResource(R.string.music_remove), color = Rakho.Warning) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VolumeRow(title: String, label: String, value: Float, muted: Boolean, onChange: (Float) -> Unit, onDone: () -> Unit, tag: String) {
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f))
            Text(if (muted) stringResource(R.string.timeline_muted) else label, color = if (muted) Rakho.Warning else Rakho.Text)
        }
        ValueSlider(value, onChange, 0f..MAX_GAIN, Modifier.testTag(tag).semantics { stateDescription = label; contentDescription = title },
            onValueChangeFinished = onDone)
    }
}

private const val MAX_GAIN = 2f

/** Speaker icons for the timeline's clip badges (Material "volume_up" and "volume_off" paths). */
internal object AudioIcons {
    val On: ImageVector = icon("speaker", "M3,9v6h4l5,5V4L7,9H3zM16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v8.05c1.48,-0.73 2.5,-2.25 2.5,-4.02zM14,3.23v2.06c2.89,0.86 5,3.54 5,6.71s-2.11,5.85 -5,6.71v2.06c4.01,-0.91 7,-4.49 7,-8.77s-2.99,-7.86 -7,-8.77z")
    val Off: ImageVector = icon("speaker_off", "M16.5,12c0,-1.77 -1.02,-3.29 -2.5,-4.03v2.21l2.45,2.45c0.03,-0.2 0.05,-0.41 0.05,-0.63zM19,12c0,0.94 -0.2,1.82 -0.54,2.64l1.51,1.51C20.63,14.91 21,13.5 21,12c0,-4.28 -2.99,-7.86 -7,-8.77v2.06c2.89,0.86 5,3.54 5,6.71zM4.27,3L3,4.27 7.73,9H3v6h4l5,5v-6.73l4.25,4.25c-0.67,0.52 -1.42,0.93 -2.25,1.18v2.06c1.38,-0.31 2.63,-0.95 3.69,-1.81L19.73,21 21,19.73l-9,-9L4.27,3zM12,4L9.91,6.09 12,8.18V4z")

    private fun icon(name: String, path: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).addPath(addPathNodes(path), fill = SolidColor(androidx.compose.ui.graphics.Color.Black)).build()
}
