package app.rakho.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.rakho.AppGraph
import app.rakho.BuildConfig
import app.rakho.R
import app.rakho.ui.ChoiceList
import app.rakho.ui.formatBytes
import app.rakho.ui.theme.Rakho
import app.rakho.ui.welcome.LanguageChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Screen 24: language, history retention, export default and protected temporary-file cleanup. */
@Composable
fun SettingsScreen(graph: AppGraph, onLanguageChanged: () -> Unit) {
    val prefs = graph.preferences
    val scope = rememberCoroutineScope()
    var reclaimable by remember { mutableLongStateOf(-1L) }
    var history by remember { mutableIntStateOf(prefs.historyToKeep) }
    var rescue by remember { mutableStateOf(prefs.rescueByDefault) }
    var packs by remember { mutableStateOf<List<Pack>?>(null) }
    LaunchedEffect(Unit) {
        // Both at once, so the screen settles in one step.
        val (bytes, langs) = withContext(Dispatchers.IO) {
            graph.sectionStore.reclaimableBytes(graph.exports.protectedJobIds()) to downloadedPacks(graph)
        }
        packs = langs
        reclaimable = bytes
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.settings_language), style = MaterialTheme.typography.titleMedium)
        LanguageChoice(prefs, onLanguageChanged)

        Text(stringResource(R.string.settings_history), style = MaterialTheme.typography.titleMedium)
        ChoiceList(listOf(20, 50, 200).map { n -> n to pluralStringResource(R.plurals.settings_history_value, n, n) }, history,
            onSelect = { n -> history = n; prefs.historyToKeep = n })

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.export_rescue), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Switch(rescue, { rescue = it; prefs.rescueByDefault = it })
        }

        Text(stringResource(R.string.settings_storage), style = MaterialTheme.typography.titleMedium)
        if (reclaimable >= 0) {
            Text(stringResource(R.string.settings_reclaimable, formatBytes(reclaimable)), color = Rakho.Muted)
            TextButton({
                scope.launch {
                    withContext(Dispatchers.IO) { graph.sectionStore.cleanup(graph.exports.protectedJobIds()) }
                    reclaimable = withContext(Dispatchers.IO) { graph.sectionStore.reclaimableBytes(graph.exports.protectedJobIds()) }
                }
            }, enabled = reclaimable > 0) { Text(stringResource(R.string.settings_clear)) }
        }

        // Translation (issue #106) and offline speech (issue #112) models: what's here, and a way to free the space.
        Text(stringResource(R.string.settings_language_packs), style = MaterialTheme.typography.titleMedium)
        packs?.let { list ->
            if (list.isEmpty()) Text(stringResource(R.string.settings_language_packs_none), color = Rakho.Muted)
            for (pack in list) {
                val kind = stringResource(if (pack.speech) R.string.settings_pack_speech else R.string.settings_pack_translation)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${app.rakho.ui.editor.languageName(pack.language)} · $kind", Modifier.weight(1f))
                    TextButton({
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                try { if (pack.speech) graph.voskSpeech.store.delete(pack.id) else graph.translation.delete(pack.id) } catch (e: Exception) {
                                    if (e is kotlinx.coroutines.CancellationException) throw e
                                }
                            }
                            packs = withContext(Dispatchers.IO) { downloadedPacks(graph) }
                        }
                    }) { Text(stringResource(R.string.settings_language_pack_delete), color = Rakho.Warning) }
                }
            }
        }

        Text(stringResource(R.string.settings_about), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.settings_version, BuildConfig.VERSION_NAME), color = Rakho.Muted)
        Text(stringResource(R.string.settings_licenses), color = Rakho.Muted)
    }
}

/** A downloaded model: a translation language, or an offline speech model by its folder name. */
private data class Pack(val id: String, val language: String, val speech: Boolean)

/** Downloaded translation models (English is built in) and offline speech models; none if unavailable. */
private suspend fun downloadedPacks(graph: AppGraph): List<Pack> {
    val translation = try { graph.translation.downloaded().filter { it != "en" }.sorted() } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        emptyList()
    }
    val speech = try {
        val models = graph.voskSpeech.models.associateBy { it.name }
        graph.voskSpeech.store.installed().mapNotNull { name -> models[name]?.let { Pack(name, it.locale.toLanguageTag(), speech = true) } }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        emptyList()
    }
    return translation.map { Pack(it, it, speech = false) } + speech
}
