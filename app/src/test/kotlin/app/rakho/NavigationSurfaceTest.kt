package app.rakho

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import app.rakho.ui.isStaying
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Going back from the editor: its video layer must leave on the first frame of the exit fade,
 * not when the fade ends. A SurfaceView ignores the fade, so before this it hung over Home.
 */
@RunWith(RobolectricTestRunner::class)
class NavigationSurfaceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the video layer leaves on the first frame of going back`() {
        lateinit var nav: NavHostController
        compose.setContent {
            nav = rememberNavController()
            NavHost(nav, startDestination = "home") {
                composable("home") { Text("home", Modifier.testTag("home")) }
                composable("editor") {
                    Box(Modifier.fillMaxSize().testTag("editor")) {
                        if (isStaying()) Box(Modifier.fillMaxSize().testTag("video"))
                    }
                }
            }
        }
        compose.runOnIdle { nav.navigate("editor") }
        compose.waitForIdle()
        compose.onNodeWithTag("video").assertExists()

        compose.mainClock.autoAdvance = false
        compose.runOnIdle { nav.popBackStack() }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        // The editor is still fading out, but its video layer is already gone.
        compose.onNodeWithTag("editor").assertExists()
        compose.onNodeWithTag("video").assertDoesNotExist()

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithTag("editor").assertDoesNotExist()
        compose.onNodeWithTag("home").assertExists()
    }
}
