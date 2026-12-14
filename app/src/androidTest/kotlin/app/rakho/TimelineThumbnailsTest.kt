package app.rakho

import android.content.Context
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.domain.model.SourceId
import app.rakho.ui.editor.RetrieverFrameDecoder
import app.rakho.ui.editor.ThumbnailCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #36: the timeline's thumbnails from real imported clips, through the platform's
 * MediaMetadataRetriever: small, different at different times, and null (not a crash) for a
 * source that can't be read.
 */
@RunWith(AndroidJUnit4::class)
class TimelineThumbnailsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val graph = context.graph

    @Test
    fun decodesSmallDistinctFramesOfImportedClips() {
        runBlocking {
            val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
            val (_, timeline) = FixtureProject.import(graph, dir)
            val uris = graph.sources.entities(timeline.sourceIds).associate { SourceId(it.id) to it.uri.toUri() }
            ThumbnailCache(RetrieverFrameDecoder(context) { uris[it] }).use { cache ->
                val source = timeline.clips.first().sourceId
                val early = cache.get(source, 500_000)
                val later = cache.get(source, 2_500_000)
                assertNotNull("no frame at 0.5 s", early)
                assertNotNull("no frame at 2.5 s", later)
                early!!
                later!!
                assertTrue("thumbnail ${early.width}x${early.height} is not small", maxOf(early.width, early.height) <= 128)
                val a = IntArray(early.width * early.height).also { early.readPixels(it) }
                val b = IntArray(later.width * later.height).also { later.readPixels(it) }
                // The fixture prints the frame number into every picture.
                assertNotEquals(a.toList(), b.toList())
                assertNull(cache.get(SourceId("missing"), 0))
            }
        }
    }
}
