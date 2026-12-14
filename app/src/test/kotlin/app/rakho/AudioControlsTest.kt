package app.rakho

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.ui.editor.DoneNotice
import app.rakho.ui.editor.EditDone
import app.rakho.ui.editor.EditorTimeline
import app.rakho.ui.editor.MusicSheet
import app.rakho.ui.editor.VolumeSheet
import app.rakho.ui.theme.RakhoTheme
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Issue #35: clip volume and mute, music add/volume/remove, badges and confirmations. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class AudioControlsTest {
    @get:Rule
    val compose = createComposeRule()

    private val volumes = mutableListOf<Float>()
    private val mutes = mutableListOf<Boolean>()

    private fun volumeSheet(hasAudio: Boolean = true, volume: Float = 1f, muted: Boolean = false) {
        compose.setContent {
            RakhoTheme { Column { VolumeSheet(2, hasAudio, volume, muted, onVolume = { volumes += it }, onMute = { mutes += it }) } }
        }
    }

    @Test
    fun `the volume shows as a percentage and a drag commits once`() {
        volumeSheet()
        compose.onNodeWithText("Sound · clip 2").assertExists()
        compose.onNodeWithTag("clip_volume").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "100%"))
        // Set to 150 %, as TalkBack would.
        compose.onNodeWithTag("clip_volume").performSemanticsAction(SemanticsActions.SetProgress) { check(it(1.5f)) }
        compose.onNodeWithText("150%").assertExists()
        compose.waitForIdle()
        assertThat(volumes).containsExactly(1.5f)
    }

    @Test
    fun `mute is one switch with its label`() {
        volumeSheet()
        compose.onNodeWithTag("clip_mute").assertIsOff().performClick()
        assertThat(mutes).containsExactly(true)
    }

    @Test
    fun `a muted clip says so and its switch is on`() {
        volumeSheet(muted = true)
        compose.onNodeWithTag("clip_mute").assertIsOn()
        compose.onNodeWithText("Muted").assertExists()
    }

    @Test
    fun `a clip without sound says so and offers no controls`() {
        volumeSheet(hasAudio = false)
        compose.onNodeWithText("This clip has no sound.").assertExists()
        compose.onNodeWithTag("clip_volume").assertDoesNotExist()
        compose.onNodeWithTag("clip_mute").assertDoesNotExist()
    }

    @Test
    fun `without music the sheet offers to add it`() {
        var added = 0
        compose.setContent { RakhoTheme { Column { MusicSheet(null, onAdd = { added++ }, onGain = {}, onRemove = {}) } } }
        compose.onNodeWithText("No music yet.").assertExists()
        compose.onNodeWithText("+ Add music").performClick()
        assertThat(added).isEqualTo(1)
    }

    @Test
    fun `music volume and remove`() {
        val gains = mutableListOf<Float>()
        var removed = 0
        compose.setContent { RakhoTheme { Column { MusicSheet(0.5f, onAdd = {}, onGain = { gains += it }, onRemove = { removed++ }) } } }
        compose.onNodeWithTag("music_volume").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "50%"))
        compose.onNodeWithTag("music_volume").performSemanticsAction(SemanticsActions.SetProgress) { check(it(0.25f)) }
        compose.waitForIdle()
        assertThat(gains).containsExactly(0.25f)
        compose.onNodeWithText("Remove music").performClick()
        assertThat(removed).isEqualTo(1)
    }

    @Test
    fun `clips show their sound, and the audio row offers music`() {
        val a = SourceId("a")
        val silent = SourceId("silent")
        val t = Timeline(clips = listOf(Clip(ClipId("1"), a, 0, 60), Clip(ClipId("2"), a, 0, 60, muted = true), Clip(ClipId("3"), silent, 0, 60)))
        var add = 0
        compose.setContent {
            RakhoTheme {
                EditorTimeline(t, 0, null, emptySet(), { _, _ -> null }, {}, {}, {}, {}, noAudio = setOf(silent), onAddMusic = { add++ })
            }
        }
        compose.onNodeWithContentDescription("1 · 0:02.00").assertExists()
        compose.onNodeWithContentDescription("2 · 0:02.00, Muted").assertExists()
        compose.onNodeWithContentDescription("3 · 0:02.00, No sound").assertExists()
        compose.onNodeWithTag("timeline_add_music").performClick()
        assertThat(add).isEqualTo(1)
    }

    @Test
    fun `a volume change confirms with its percentage and Undo`() {
        var undone = 0
        compose.setContent {
            RakhoTheme {
                val host = remember { SnackbarHostState() }
                DoneNotice(EditDone.VOLUME, 150, host, onUndo = { undone++ }, onDismiss = {})
                SnackbarHost(host)
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Volume 150%")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertThat(undone).isEqualTo(1)
    }
}
