package app.rakho.ui

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import app.rakho.AppGraph
import app.rakho.R
import app.rakho.ui.editor.EditorScreen
import app.rakho.ui.export.ExportScreen
import app.rakho.ui.exports.ExportsScreen
import app.rakho.ui.importer.ImportScreen
import app.rakho.ui.projects.ProjectsScreen
import app.rakho.ui.settings.SettingsScreen
import app.rakho.ui.studio.StudioScreen
import app.rakho.ui.theme.Rakho
import app.rakho.ui.welcome.WelcomeScreen

/**
 * Whether this destination is, or is becoming, the shown screen: false from the first frame of its
 * exit transition. The editor's video is a SurfaceView, a separate window layer that ignores the
 * exit fade, so it would stay on top of the next screen until the fade ended. Screens with a
 * SurfaceView remove it as soon as this turns false.
 */
@Composable
internal fun AnimatedContentScope.isStaying(): Boolean = transition.targetState == EnterExitState.Visible

/** Stable destinations. Editors and jobs are routed by ID so they reopen after process death. */
object Routes {
    const val WELCOME = "welcome"
    const val STUDIO = "studio"
    const val PROJECTS = "projects"
    const val EXPORTS = "exports"
    const val SETTINGS = "settings"
    const val IMPORT = "import"
    const val EDITOR = "editor/{projectId}"
    const val JOB = "job/{jobId}"
    fun editor(id: String) = "editor/$id"
    fun job(id: String) = "job/$id"
}

private data class Tab(val route: String, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(Routes.STUDIO, R.string.nav_studio, Icons.Filled.Home),
    Tab(Routes.PROJECTS, R.string.nav_projects, Icons.AutoMirrored.Filled.List),
    Tab(Routes.EXPORTS, R.string.nav_exports, Icons.Filled.Share),
    Tab(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
)

@Composable
fun RakhoNavHost(graph: AppGraph, startJob: String?, onLanguageChanged: () -> Unit, shared: List<android.net.Uri> = emptyList()) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val start = if (graph.preferences.onboarded) Routes.STUDIO else Routes.WELCOME
    LaunchedEffect(startJob) { if (startJob != null && graph.preferences.onboarded) nav.navigate(Routes.job(startJob)) }
    // Videos shared from another app open straight into a new project's clip list (issue #103).
    var pendingShare by rememberSaveable { mutableStateOf(shared.map { it.toString() }) }
    LaunchedEffect(Unit) {
        if (pendingShare.isNotEmpty()) {
            graph.preferences.onboarded = true
            nav.navigate(Routes.IMPORT) { popUpTo(start) { inclusive = start == Routes.WELCOME } }
        }
    }

    Scaffold(
        containerColor = Rakho.Canvas,
        bottomBar = {
            if (tabs.any { it.route == route }) {
                NavigationBar(containerColor = Rakho.Canvas) {
                    for (tab in tabs) {
                        NavigationBarItem(
                            selected = route == tab.route,
                            onClick = { nav.switchTab(tab.route) },
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.label)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = Rakho.Action, selectedTextColor = Rakho.Action,
                                indicatorColor = Rakho.Raised, unselectedIconColor = Rakho.Muted, unselectedTextColor = Rakho.Muted,
                            ),
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = start, modifier = Modifier.padding(padding)) {
            composable(Routes.WELCOME) {
                WelcomeScreen(graph.preferences, onLanguageChanged) {
                    graph.preferences.onboarded = true
                    nav.navigate(Routes.STUDIO) { popUpTo(Routes.WELCOME) { inclusive = true } }
                }
            }
            composable(Routes.STUDIO) {
                StudioScreen(graph, onOpen = { nav.navigate(Routes.editor(it)) }, onNew = { nav.navigate(Routes.IMPORT) },
                    onAll = { nav.switchTab(Routes.PROJECTS) })
            }
            composable(Routes.PROJECTS) { ProjectsScreen(graph, onOpen = { nav.navigate(Routes.editor(it)) }) }
            composable(Routes.EXPORTS) { ExportsScreen(graph, onOpen = { nav.navigate(Routes.job(it)) }) }
            composable(Routes.SETTINGS) { SettingsScreen(graph, onLanguageChanged) }
            composable(Routes.IMPORT) {
                ImportScreen(graph, shared = pendingShare.map { it.toUri() }, onSharedTaken = { pendingShare = emptyList() },
                    onBack = { if (!nav.popBackStack()) nav.navigate(Routes.STUDIO) }, onCreated = { id ->
                    nav.navigate(Routes.editor(id)) { popUpTo(Routes.IMPORT) { inclusive = true } }
                })
            }
            composable(Routes.EDITOR) { e ->
                EditorScreen(graph, e.arguments?.getString("projectId")!!, onBack = { nav.popBackStack() },
                    onExportStarted = { nav.navigate(Routes.job(it)) }, showPreview = isStaying())
            }
            composable(Routes.JOB) { e ->
                ExportScreen(graph, e.arguments?.getString("jobId")!!, onClose = { nav.popBackStack() },
                    onOpenProject = { nav.navigate(Routes.editor(it)) })
            }
        }
    }
}

/** Switches top-level tabs, keeping each tab's state (scroll position, search) on return. */
private fun NavHostController.switchTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}
