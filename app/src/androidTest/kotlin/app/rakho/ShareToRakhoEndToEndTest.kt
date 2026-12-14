package app.rakho

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.provider.MediaStore
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Issue #103 on a device: a video shared to Rakho, as the Gallery's share sheet sends it (a
 * MediaStore content URI with a read grant), opens the clip list; Start editing creates a
 * project whose clip is Rakho's private copy, so it keeps working after the grant ends.
 */
@RunWith(AndroidJUnit4::class)
class ShareToRakhoEndToEndTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun aSharedVideoBecomesAProjectWithItsOwnCopy() {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val clip = File(dir, "clip1-avc.mp4").takeIf { it.exists() } ?: dir.listFiles()!!.first { it.name.startsWith("clip") && it.extension == "mp4" }
        // Put the clip in the shared Movies collection, as a gallery item another app would share.
        val resolver = context.contentResolver
        val item = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "shared-${System.nanoTime()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        })!!
        resolver.openOutputStream(item)!!.use { out -> clip.inputStream().use { it.copyTo(out) } }
        val graph = context.graph
        val before = runBlocking { graph.projects.observeProjects().first().map { it.id }.toSet() }

        val share = Intent(Intent.ACTION_SEND).setClassName(context, MainActivity::class.java.name).setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, item).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ActivityScenario.launch<MainActivity>(share).use {
            // Start editing is enabled once the clip is copied and probed. On a timeout, say what
            // the screen shows instead (an unreadable or no-space message, or another screen).
            try {
                compose.waitUntilAtLeastOneExists(hasText("Start editing") and hasClickAction() and isEnabled(), TIMEOUT_MS)
            } catch (e: Throwable) {
                val screen = runCatching { compose.onRoot(useUnmergedTree = true).printToString() }.getOrElse { "no screen: $it" }
                val copies = File(context.filesDir, "shared").listFiles().orEmpty().map { "${it.name} ${it.length()}" }
                val free = android.os.StatFs(context.filesDir.path).availableBytes
                throw AssertionError("shared clip never became editable; copies=$copies free=$free\n$screen", e)
            }
            compose.onNodeWithText("Start editing").performScrollTo().performClick()
            var created: String? = null
            compose.waitUntil(TIMEOUT_MS) {
                created = runBlocking { graph.projects.observeProjects().first().map { it.id }.firstOrNull { it !in before } }
                created != null
            }
            val timeline = runBlocking { graph.projects.load(created!!)!!.timeline }
            assertEquals(1, timeline.clips.size)
            val source = runBlocking { graph.sources.entities(timeline.sourceIds).single() }
            assertTrue("the clip should be Rakho's own copy, not the shared URI: ${source.uri}",
                source.uri.startsWith("file:") && source.uri.contains("/files/shared/"))
            assertTrue(File(android.net.Uri.parse(source.uri).path!!).length() == clip.length())
        }
        resolver.delete(item, null, null)
    }

    private companion object {
        const val TIMEOUT_MS = 30_000L
    }
}
