package app.rakho.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rakho.AppGraph
import app.rakho.R
import app.rakho.data.ProjectSummary
import app.rakho.ui.PrimaryButton
import app.rakho.ui.SectionTitle
import app.rakho.ui.theme.Rakho
import java.text.DateFormat
import java.util.Date

/** Screen 02: resume the latest draft, browse recent work or start a project. */
@Composable
fun StudioScreen(graph: AppGraph, onOpen: (String) -> Unit, onNew: () -> Unit, onAll: () -> Unit) {
    val projects by graph.projects.observeProjects().collectAsStateWithLifecycle(initialValue = null)
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Rakho", style = MaterialTheme.typography.headlineLarge, modifier = Modifier.padding(top = 16.dp)) }
        item { CrashReportCard() }
        val list = projects.orEmpty()
        val latest = list.firstOrNull()
        if (latest != null) {
            item {
                SectionTitle(stringResource(R.string.studio_continue)) {
                    TextButton(onClick = onAll) { Text(stringResource(R.string.studio_all_projects), color = Rakho.Action) }
                }
            }
            item { ContinueCard(latest) { onOpen(latest.id) } }
        } else if (projects != null) {
            item { Text(stringResource(R.string.studio_empty), style = MaterialTheme.typography.bodyLarge, color = Rakho.Muted) }
        }
        item { PrimaryButton(stringResource(R.string.studio_new_project), onNew) }
        item {
            Text(stringResource(R.string.studio_terms), style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
        }
        if (list.size > 1) {
            item { SectionTitle(stringResource(R.string.studio_recent)) }
            items(list.drop(1).take(10), key = { it.id }) { p -> ProjectRow(p, onClick = { onOpen(p.id) }) }
        }
    }
}

@Composable
private fun ContinueCard(p: ProjectSummary, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().height(180.dp).background(Rakho.Raised, RoundedCornerShape(24.dp)).clickable(onClick = onClick)
        .padding(20.dp), contentAlignment = Alignment.BottomStart) {
        Column {
            Text(p.name, style = MaterialTheme.typography.headlineMedium)
            Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(p.updatedAtMs)),
                style = MaterialTheme.typography.bodyMedium, color = Rakho.Muted)
        }
    }
}

@Composable
fun ProjectRow(p: ProjectSummary, onClick: () -> Unit, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.height(56.dp).fillMaxWidth(0.18f).background(Rakho.Raised, RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium)
            Text(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(p.updatedAtMs)), style = MaterialTheme.typography.bodyMedium,
                color = Rakho.Muted)
        }
        trailing?.invoke()
    }
}

/** Shown after Rakho closed unexpectedly: the user reads the report and decides whether to share it. */
@Composable
private fun CrashReportCard() {
    val context = androidx.compose.ui.platform.LocalContext.current
    var report by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(app.rakho.diagnostics.CrashReports.last(context)) }
    var open by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    val text = report ?: return
    Column(Modifier.fillMaxWidth().background(Rakho.Raised, RoundedCornerShape(20.dp)).padding(16.dp)) {
        Text(stringResource(R.string.crash_title), style = MaterialTheme.typography.titleMedium, color = Rakho.Warning)
        Text(stringResource(R.string.crash_body), color = Rakho.Muted, style = MaterialTheme.typography.bodyMedium)
        Row {
            TextButton({ open = true }) { Text(stringResource(R.string.crash_view)) }
            TextButton({ app.rakho.diagnostics.CrashReports.clear(context); report = null }) { Text(stringResource(R.string.crash_dismiss)) }
        }
    }
    if (open) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(stringResource(R.string.crash_title)) },
            text = {
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(text, style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.heightIn(max = 360.dp).verticalScroll(androidx.compose.foundation.rememberScrollState()))
                }
            },
            confirmButton = {
                TextButton({
                    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(android.content.Intent.EXTRA_TEXT, text)
                    context.startActivity(android.content.Intent.createChooser(send, null))
                }) { Text(stringResource(R.string.crash_share)) }
            },
            dismissButton = { TextButton({ open = false }) { Text(stringResource(R.string.done)) } },
        )
    }
}
