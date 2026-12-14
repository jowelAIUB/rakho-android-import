package app.rakho

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import app.rakho.translate.CaptionTranslation.Progress
import app.rakho.ui.editor.TranslateSheet
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #106: choosing languages to translate captions into, on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class TranslateSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val runs = mutableListOf<List<Any>>()
    private var cancelled = 0

    private fun show(running: Progress? = null, failed: String? = null, untranslated: Int = 0, hasHandEdits: Boolean = false, captionLanguage: String? = "en") {
        compose.setContent {
            RakhoTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TranslateSheet(listOf("bn", "en", "es", "hi", "ja"), setOf("es"), captionLanguage, listOf("hi"), hasHandEdits, running, failed, untranslated,
                        onTranslate = { f, t, w, r -> runs += listOf(f, t, w, r) }, onCancel = { cancelled++ })
                }
            }
        }
    }

    @Test
    fun `pick languages and translate, Wi-Fi only by default`() {
        show()
        compose.onNodeWithText("Translate into 0 languages").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("translate_es").performScrollTo().performClick()
        compose.onNodeWithTag("translate_bn").performScrollTo().performClick()
        compose.onNodeWithText("Translate into 2 languages").performScrollTo().assertIsEnabled().performClick()
        assertThat(runs).containsExactly(listOf("en", listOf("es", "bn"), true, false))
    }

    @Test
    fun `each language says whether it is here, added or to download, and the source isn't offered`() {
        show()
        compose.onNodeWithTag("translate_en").assertDoesNotExist()
        compose.onNodeWithText("Español").assertExists()
        compose.onNodeWithText("On this phone").assertExists()
        compose.onNodeWithText("Already added").assertExists()
        compose.onNodeWithText("日本語").assertExists()
    }

    @Test
    fun `search finds a language by its own or English name`() {
        show()
        compose.onNodeWithTag("translate_search").performTextInput("japan")
        compose.onNodeWithTag("translate_ja").assertExists()
        compose.onNodeWithTag("translate_es").assertDoesNotExist()
    }

    @Test
    fun `mobile data and replacing hand edits can be chosen`() {
        show(hasHandEdits = true)
        compose.onNodeWithTag("translate_hi").performScrollTo().performClick()
        compose.onNodeWithText("Download on Wi-Fi only").performScrollTo().performClick()
        compose.onNodeWithText("Replace captions I edited by hand").performScrollTo().performClick()
        compose.onNodeWithText("Translate into 1 language").performScrollTo().performClick()
        assertThat(runs.single()).containsExactly("en", listOf("hi"), false, true).inOrder()
    }

    @Test
    fun `progress shows the language and can be cancelled`() {
        show(running = Progress.Translating("es", 3, 10))
        compose.onNodeWithText("Translating into Español: 3 of 10").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        assertThat(cancelled).isEqualTo(1)
    }

    @Test
    fun `a failed download and untranslated captions are explained`() {
        show(failed = "hi", untranslated = 2)
        compose.onNodeWithText("हिन्दी couldn't be downloaded. Connect to Wi-Fi, or turn off Wi-Fi only.").assertExists()
        compose.onNodeWithText("2 captions couldn't be translated and kept their original text.").assertExists()
    }
}
