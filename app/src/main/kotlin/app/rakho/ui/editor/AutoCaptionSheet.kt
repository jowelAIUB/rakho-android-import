package app.rakho.ui.editor

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.speech.AutoCaptions.Progress
import app.rakho.speech.SpeechAvailability
import app.rakho.ui.ChoiceList
import app.rakho.ui.PrimaryButton
import app.rakho.ui.theme.Rakho
import java.util.Locale

/** Why the last automatic captioning stopped. */
enum class AutoCaptionFailure { UNAVAILABLE, NO_SPEECH, ERROR }

/**
 * Captions from the speech in the video (issue #107): the spoken language, chosen from those
 * this phone can recognise, then progress while it listens. Stateless: the editor owns the run.
 *
 * @param languages what this phone can recognise, or null while that is being checked.
 */
@Composable
internal fun AutoCaptionSheet(
    languages: List<Pair<Locale, SpeechAvailability>>?,
    hasCaptions: Boolean,
    running: Progress?,
    failure: AutoCaptionFailure?,
    onStart: (Locale, replace: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    Text(stringResource(R.string.auto_title), style = MaterialTheme.typography.titleLarge)
    if (running != null) {
        when (running) {
            is Progress.Downloading -> {
                val fraction = running.total?.takeIf { it > 0 }?.let { (running.done.toFloat() / it).coerceIn(0f, 1f) }
                Text(stringResource(R.string.auto_downloading))
                if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
            }
            Progress.Preparing -> { Text(stringResource(R.string.auto_preparing)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
            is Progress.Listening -> {
                Text(stringResource(R.string.auto_listening))
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (running.heard.isNotBlank()) Text("“${running.heard.takeLast(120)}”", color = Rakho.Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        TextButton(onCancel) { Text(stringResource(R.string.cancel), color = Rakho.Warning) }
        return
    }
    failure?.let {
        Text(stringResource(when (it) {
            AutoCaptionFailure.UNAVAILABLE -> R.string.auto_failed_unavailable
            AutoCaptionFailure.NO_SPEECH -> R.string.auto_failed_no_speech
            AutoCaptionFailure.ERROR -> R.string.auto_failed_error
        }), color = Rakho.Warning)
    }
    Text(stringResource(R.string.auto_note), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
    if (languages == null) {
        Text(stringResource(R.string.auto_checking), color = Rakho.Muted)
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if (languages.isEmpty()) {
        Text(stringResource(R.string.auto_none), color = Rakho.Warning)
        return
    }
    var chosen by rememberSaveable { mutableStateOf(languages.first().first.toLanguageTag()) }
    var replace by rememberSaveable { mutableStateOf(false) }
    val download = stringResource(R.string.auto_needs_download)
    Text(stringResource(R.string.auto_spoken), style = MaterialTheme.typography.titleMedium)
    ChoiceList(languages.map { (locale, status) ->
        val name = locale.getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }
        locale.toLanguageTag() to if (status == SpeechAvailability.AVAILABLE) name else "$name · $download"
    }, chosen, onSelect = { chosen = it })
    if (hasCaptions) {
        Row(Modifier.fillMaxWidth().toggleable(replace, role = Role.Checkbox) { replace = it }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(replace, onCheckedChange = null)
            Text(stringResource(R.string.auto_replace), Modifier.padding(start = 12.dp))
        }
    }
    PrimaryButton(stringResource(R.string.auto_start), { onStart(Locale.forLanguageTag(chosen), replace) })
}
