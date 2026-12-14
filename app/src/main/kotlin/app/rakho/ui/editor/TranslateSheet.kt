package app.rakho.ui.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.rakho.R
import app.rakho.translate.CaptionTranslation.Progress
import app.rakho.ui.PrimaryButton
import app.rakho.ui.theme.Rakho
import java.util.Locale

/**
 * Translate every caption on the phone (issue #106): the captions' own language, the languages
 * to add (each named in itself, with whether its model is already here), Wi-Fi-only downloads,
 * and progress while it runs. Stateless: the editor owns the run.
 *
 * @param downloaded models on the phone, or null while that is being checked.
 * @param failed the language whose model couldn't be downloaded in the last run.
 */
@Composable
internal fun TranslateSheet(
    languages: List<String>,
    downloaded: Set<String>?,
    captionLanguage: String?,
    added: List<String>,
    hasHandEdits: Boolean,
    running: Progress?,
    failed: String?,
    untranslated: Int,
    onTranslate: (from: String, targets: List<String>, wifiOnly: Boolean, replaceEdited: Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    Text(stringResource(R.string.translate_title), style = MaterialTheme.typography.titleLarge)
    if (running != null) {
        val (label, fraction) = when (running) {
            is Progress.Downloading -> stringResource(R.string.translate_downloading, languageName(running.language), running.index, running.count) to null
            is Progress.Translating -> stringResource(R.string.translate_translating, languageName(running.language), running.done, running.total) to
                (running.done.toFloat() / running.total.coerceAtLeast(1))
        }
        Text(label)
        if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
        TextButton(onCancel) { Text(stringResource(R.string.cancel), color = Rakho.Warning) }
        return
    }
    val defaultFrom = captionLanguage ?: Locale.getDefault().language.takeIf { it in languages } ?: "en"
    var from by rememberSaveable(captionLanguage) { mutableStateOf(defaultFrom) }
    var chosen by rememberSaveable { mutableStateOf(listOf<String>()) }
    var wifiOnly by rememberSaveable { mutableStateOf(true) }
    var replace by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }

    failed?.let { Text(stringResource(R.string.translate_failed, languageName(it)), color = Rakho.Warning) }
    if (untranslated > 0) Text(pluralStringResource(R.plurals.translate_untranslated, untranslated, untranslated), color = Rakho.Warning)
    Text(stringResource(R.string.translate_offline_note), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)

    Text(stringResource(R.string.translate_from), style = MaterialTheme.typography.titleMedium)
    LanguagePicker(languages, from) { from = it; chosen = chosen - it }

    Text(stringResource(R.string.translate_to), style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(query, { query = it }, label = { Text(stringResource(R.string.translate_search)) }, singleLine = true,
        modifier = Modifier.fillMaxWidth().testTag("translate_search"))
    val shown = languages.filter { it != from }.filter { q -> query.isBlank() || languageName(q).contains(query, true) ||
        Locale.forLanguageTag(q).getDisplayName(Locale.ENGLISH).contains(query, true) || q.equals(query, true) }
    Column {
        for (tag in shown) {
            val on = tag in chosen
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(on, role = Role.Checkbox) { chosen = if (it) chosen + tag else chosen - tag }
                    .testTag("translate_$tag"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(on, onCheckedChange = null)
                Column(Modifier.padding(start = 12.dp).weight(1f)) {
                    Text(languageName(tag))
                    val note = when {
                        tag in added -> stringResource(R.string.translate_added)
                        downloaded == null -> ""
                        tag in downloaded || tag == "en" -> stringResource(R.string.translate_downloaded)
                        else -> stringResource(R.string.translate_download_size)
                    }
                    if (note.isNotEmpty()) Text(note, style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().toggleable(wifiOnly, role = Role.Switch) { wifiOnly = it }, verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.translate_wifi_only), Modifier.weight(1f))
        Switch(wifiOnly, onCheckedChange = null)
    }
    if (hasHandEdits) {
        Row(Modifier.fillMaxWidth().toggleable(replace, role = Role.Checkbox) { replace = it }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(replace, onCheckedChange = null)
            Text(stringResource(R.string.translate_replace_edited), Modifier.padding(start = 12.dp))
        }
    }
    PrimaryButton(pluralStringResource(R.plurals.translate_start, chosen.size, chosen.size),
        { onTranslate(from, chosen, wifiOnly, replace) }, enabled = chosen.isNotEmpty())
}

/** The captions' own language: tap to pick from every language. */
@Composable
private fun LanguagePicker(languages: List<String>, selected: String, onSelect: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { open = true }.testTag("translate_from"),
            verticalAlignment = Alignment.CenterVertically) {
            Text(languageName(selected), Modifier.weight(1f))
            Text("▾", color = Rakho.Muted)
        }
        DropdownMenu(open, { open = false }) {
            for (tag in languages) DropdownMenuItem(text = { Text(languageName(tag)) }, onClick = { onSelect(tag); open = false })
        }
    }
}
