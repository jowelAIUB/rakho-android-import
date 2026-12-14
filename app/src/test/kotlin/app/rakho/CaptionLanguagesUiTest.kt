package app.rakho

import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.time.FrameRange
import app.rakho.ui.editor.CaptionLanguageSwitcher
import app.rakho.ui.editor.EditorTimeline
import app.rakho.ui.editor.languageName
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #105: choosing which caption language is shown, and showing it on the timeline. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class CaptionLanguagesUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `languages are named in themselves and the shown one is selected`() {
        val shown = mutableListOf<String?>()
        compose.setContent { RakhoTheme { CaptionLanguageSwitcher(listOf("es", "hi"), "es") { shown += it } } }
        compose.onNodeWithText("Español").assertIsSelected()
        compose.onNodeWithText("हिन्दी").assertIsNotSelected().performClick()
        compose.onNodeWithText("Original").assertIsNotSelected().performClick()
        assertThat(shown).containsExactly("hi", null).inOrder()
    }

    @Test
    fun `language names fall back to the tag`() {
        assertThat(languageName("bn")).isEqualTo("বাংলা")
        assertThat(languageName("zh-TW")).startsWith("中文")
        assertThat(languageName("")).isEqualTo("")
    }

    @Test
    fun `the timeline shows captions in the shown language`() {
        val t = Timeline(
            clips = listOf(Clip(ClipId("1"), SourceId("a"), 0, 300)),
            captions = listOf(Caption(CaptionId("c"), FrameRange(30, 90), "Good morning", translations = mapOf("es" to "Buenos días"))),
            shownLanguage = "es",
        )
        compose.setContent { RakhoTheme { EditorTimeline(t, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, Modifier.width(400.dp)) } }
        compose.onNodeWithContentDescription("Caption: Buenos días, 0:01.00 to 0:03.00").assertExists()
    }
}
