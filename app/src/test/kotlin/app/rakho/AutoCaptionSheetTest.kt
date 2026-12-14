package app.rakho

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.rakho.speech.AutoCaptions.Progress
import app.rakho.speech.SpeechAvailability
import app.rakho.ui.editor.AutoCaptionFailure
import app.rakho.ui.editor.AutoCaptionSheet
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

/** Issue #107: choosing the spoken language and following automatic captioning. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class AutoCaptionSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val starts = mutableListOf<Pair<Locale, Boolean>>()
    private var cancelled = 0

    private fun show(languages: List<Pair<Locale, SpeechAvailability>>?, hasCaptions: Boolean = false, running: Progress? = null, failure: AutoCaptionFailure? = null) {
        compose.setContent {
            RakhoTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    AutoCaptionSheet(languages, hasCaptions, running, failure, onStart = { l, r -> starts += l to r }, onCancel = { cancelled++ })
                }
            }
        }
    }

    private val two = listOf(Locale.forLanguageTag("en-US") to SpeechAvailability.AVAILABLE, Locale.forLanguageTag("hi-IN") to SpeechAvailability.DOWNLOADABLE)

    @Test
    fun `only languages this phone can do are offered, and a download is said`() {
        show(two)
        compose.onNodeWithText("English (United States)").assertExists()
        compose.onNodeWithText("हिन्दी (भारत) · download first").performClick()
        compose.onNodeWithText("Make captions").performScrollTo().performClick()
        assertThat(starts).containsExactly(Locale.forLanguageTag("hi-IN") to false)
    }

    @Test
    fun `existing captions can be replaced`() {
        show(two, hasCaptions = true)
        compose.onNodeWithText("Replace the captions I have").performScrollTo().performClick()
        compose.onNodeWithText("Make captions").performScrollTo().performClick()
        assertThat(starts).containsExactly(Locale.forLanguageTag("en-US") to true)
    }

    @Test
    fun `while checking nothing can start`() {
        show(null)
        compose.onNodeWithText("Checking which languages this phone can recognise…").assertExists()
        compose.onNodeWithText("Make captions").assertDoesNotExist()
    }

    @Test
    fun `a phone that can't recognise speech says so`() {
        show(emptyList())
        compose.onNodeWithText("This phone can't turn speech into captions yet", substring = true).assertExists()
        compose.onNodeWithText("Make captions").assertDoesNotExist()
    }

    @Test
    fun `listening shows what it hears and can be cancelled`() {
        show(two, running = Progress.Listening("Good morning"))
        compose.onNodeWithText("Listening…").assertExists()
        compose.onNodeWithText("“Good morning”").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(cancelled).isEqualTo(1)
    }

    @Test
    fun `failures are explained`() {
        show(two, failure = AutoCaptionFailure.NO_SPEECH)
        compose.onNodeWithText("No speech was found. Clips may be muted or have no sound.").assertExists()
    }
}
