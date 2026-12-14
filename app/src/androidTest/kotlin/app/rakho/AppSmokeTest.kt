package app.rakho

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.rakho.settings.Preferences
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Launches the real app on a device: first run, Studio, and the empty-state actions. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun englishFirstRun() {
        val prefs = Preferences(ApplicationProvider.getApplicationContext())
        prefs.language = "en"
    }

    @Test
    fun firstRunReachesStudio() {
        val prefs = Preferences(ApplicationProvider.getApplicationContext())
        if (!prefs.onboarded) {
            // Welcome scrolls; on a small screen the button is below the language list (issue #101).
            compose.onNodeWithText("Start creating").performScrollTo().assertIsDisplayed().performClick()
        }
        compose.onNodeWithText("New project").assertIsDisplayed()
        compose.onNodeWithText("Free export · No watermark").assertIsDisplayed()
        compose.onNodeWithText("Projects").performClick()
        compose.onNodeWithText("Search projects").assertIsDisplayed()
        compose.onNodeWithText("Exports").performClick()
        compose.onNodeWithText("Settings").performClick()
        compose.onNodeWithText("App language").assertIsDisplayed()
    }
}
