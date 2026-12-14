package app.rakho

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.rakho.domain.export.QualityOption
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.Quality
import app.rakho.ui.editor.ExportSheet
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #69: the export sheet offers only what this phone's encoder can make. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class ExportSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private var started: Pair<Quality, Boolean>? = null

    private fun show(options: List<QualityOption>?, recommended: Quality?, rescueDefault: Boolean = true) {
        compose.setContent {
            RakhoTheme {
                Column {
                    ExportSheet(options, recommended, Aspect.PORTRAIT_9_16, 1200, rescueDefault) { q, r -> started = q to r }
                }
            }
        }
    }

    private val both = listOf(QualityOption(Quality.P1080, true), QualityOption(Quality.P720, true))

    @Test
    fun `the recommended quality is selected and exported`() {
        show(both, Quality.P1080)
        compose.onNodeWithText("1080p").assertIsSelected().assertIsEnabled()
        compose.onNodeWithText("720p").assertIsNotSelected().assertIsEnabled()
        compose.onNodeWithText("isn't available", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Start export").performClick()
        assertThat(started).isEqualTo(Quality.P1080 to true)
    }

    @Test
    fun `a quality the encoder can't make is disabled and says why`() {
        show(listOf(QualityOption(Quality.P1080, false), QualityOption(Quality.P720, true)), Quality.P720)
        compose.onNodeWithText("1080p").assertIsNotEnabled().assertIsNotSelected()
        compose.onNodeWithText("720p").assertIsSelected()
        compose.onNodeWithText("1080p isn't available: this phone's video encoder can't make that size.").assertExists()
        compose.onNodeWithText("1080p").performClick()
        compose.onNodeWithText("720p").assertIsSelected()
        compose.onNodeWithText("Start export").performClick()
        assertThat(started).isEqualTo(Quality.P720 to true)
    }

    @Test
    fun `the user can pick another supported quality`() {
        show(both, Quality.P1080, rescueDefault = false)
        compose.onNodeWithText("720p").performClick()
        compose.onNodeWithText("720p").assertIsSelected()
        compose.onNodeWithText("Start export").performClick()
        assertThat(started).isEqualTo(Quality.P720 to false)
    }

    @Test
    fun `while the phone is being checked nothing can start`() {
        show(null, null)
        compose.onNodeWithText("Checking what this phone can export…").assertExists()
        compose.onNodeWithText("Start export").assertIsNotEnabled()
    }

    @Test
    fun `a phone that can make none of them says so and cannot start`() {
        show(listOf(QualityOption(Quality.P1080, false), QualityOption(Quality.P720, false)), null)
        compose.onNodeWithText("This phone's video encoder can't make any of these sizes.").assertExists()
        compose.onNodeWithText("Start export").assertIsNotEnabled()
        compose.onNodeWithText("Start export").performClick()
        assertThat(started).isNull()
    }
}
