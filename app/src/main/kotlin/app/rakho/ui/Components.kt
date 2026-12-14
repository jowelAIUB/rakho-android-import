package app.rakho.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.rakho.ui.theme.Rakho

/** Full-width lime action. 56 dp tall, above the 48 dp touch target minimum. */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick, enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
        shape = RoundedCornerShape(28.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Rakho.Action, contentColor = Rakho.OnAction,
            disabledContainerColor = Rakho.Raised, disabledContentColor = Rakho.Muted),
    ) { Text(text, style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(text, style = MaterialTheme.typography.labelLarge, color = Rakho.Text)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        action?.invoke()
    }
}

/** Progress with an accessible text value; announced as text, not every percentage tick. */
@Composable
fun Progress(fraction: Float, label: String, modifier: Modifier = Modifier) {
    LinearProgressIndicator(
        progress = { fraction.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().heightIn(min = 8.dp).semantics { contentDescription = label },
        color = Rakho.Action, trackColor = Rakho.Raised,
    )
}

/** A slider driven by a plain value, built on the state-based Material 3 slider. */
@androidx.compose.material3.ExperimentalMaterial3Api
@Composable
fun ValueSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    onValueChangeFinished: () -> Unit = {},
) {
    val state = androidx.compose.runtime.remember(valueRange) { androidx.compose.material3.SliderState(value, 0, valueRange) }
    androidx.compose.runtime.LaunchedEffect(value) { if (state.value != value) state.value = value }
    androidx.compose.material3.Slider(
        state = state,
        onValueChange = { state.value = it; onValueChange(it) },
        onValueChangeFinished = onValueChangeFinished,
        modifier = modifier,
    )
}

/**
 * A single choice as a list of radio rows (issue #101): each option has the full width, so its
 * label never squeezes, at any text size or in any language, and the whole row is the touch
 * target. TalkBack reads "radio button, 2 of 3".
 */
@Composable
fun <T> ChoiceList(options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.selectableGroup()) {
        for ((value, label) in options) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .selectable(selected = value == selected, role = Role.RadioButton, onClick = { onSelect(value) })
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = value == selected, onClick = null)
                Text(label, Modifier.padding(start = 12.dp))
            }
        }
    }
}
