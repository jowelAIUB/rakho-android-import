package app.rakho

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rakho.data.RakhoDatabase
import app.rakho.ui.settings.SettingsScreen
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #101: Settings' single choices are radio rows that save the choice and never squeeze. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w360dp-h740dp", fontScale = 2f)
class SettingsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val graph = AppGraph(context, RakhoDatabase.build(Room.inMemoryDatabaseBuilder(context, RakhoDatabase::class.java)))

    @Test
    fun `version history is a radio list that saves the choice`() {
        graph.preferences.historyToKeep = 50
        compose.setContent { RakhoTheme { SettingsScreen(graph) {} } }
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onNodeWithText("Last 50 versions").assert(radio).assertIsSelected()
        // At 200 % text on a narrow phone every option is still there, whole and tappable.
        compose.onNodeWithText("Last 200 versions").assert(radio).assertIsNotSelected().performClick()
        compose.onNodeWithText("Last 200 versions").assertIsSelected()
        compose.onNodeWithText("Last 50 versions").assertIsNotSelected()
        assertThat(graph.preferences.historyToKeep).isEqualTo(200)
    }

    @Test
    fun `every language option is reachable`() {
        compose.setContent { RakhoTheme { SettingsScreen(graph) {} } }
        for (label in listOf("Follow the phone", "English", "বাংলা")) {
            assertThat(compose.onAllNodesWithText(label).fetchSemanticsNodes()).hasSize(1)
        }
    }
}
