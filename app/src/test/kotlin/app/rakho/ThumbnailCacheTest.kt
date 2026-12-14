package app.rakho

import android.graphics.Bitmap
import app.rakho.domain.model.SourceId
import app.rakho.ui.editor.FrameDecoder
import app.rakho.ui.editor.ThumbnailCache
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/** Issue #36: thumbnails are decoded once, kept within a byte budget, and failures don't throw. */
@RunWith(RobolectricTestRunner::class)
class ThumbnailCacheTest {
    private val s = SourceId("s")

    private class Counting(private val gate: CompletableDeferred<Unit>? = null, private val fail: Boolean = false) : FrameDecoder {
        val calls = AtomicInteger()
        var closed = false
        override fun decode(source: SourceId, atUs: Long): Bitmap? {
            calls.incrementAndGet()
            gate?.let { runBlocking { it.await() } }
            if (fail) error("unreadable")
            return Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        }
        override fun close() { closed = true }
    }

    @Test
    fun `a frame asked for by many tiles at once is decoded once`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val decoder = Counting(gate)
        val cache = ThumbnailCache(decoder, dispatcher = Dispatchers.IO)
        val asks = List(5) { async(Dispatchers.Default) { cache.get(s, 1_000_000) } }
        while (decoder.calls.get() == 0) Thread.sleep(5)
        gate.complete(Unit)
        val images = asks.awaitAll()
        assertThat(images.all { it != null }).isTrue()
        assertThat(decoder.calls.get()).isEqualTo(1)
        // And later asks are served from the cache.
        assertThat(cache.get(s, 1_000_000)).isSameInstanceAs(images.first())
        assertThat(cache.peek(s, 1_000_000)).isNotNull()
        assertThat(decoder.calls.get()).isEqualTo(1)
    }

    @Test
    fun `the cache stays within its byte budget`(): Unit = runBlocking {
        val decoder = Counting()
        // Room for two 10x10 frames (400 bytes each).
        val cache = ThumbnailCache(decoder, maxBytes = 800, dispatcher = Dispatchers.IO)
        for (us in listOf(0L, 1L, 2L)) cache.get(s, us)
        assertThat(cache.peek(s, 0)).isNull()
        assertThat(cache.peek(s, 1)).isNotNull()
        assertThat(cache.peek(s, 2)).isNotNull()
    }

    @Test
    fun `a frame that can't be decoded is null and the cache closes its decoder`(): Unit = runBlocking {
        val decoder = Counting(fail = true)
        val cache = ThumbnailCache(decoder, dispatcher = Dispatchers.IO)
        assertThat(cache.get(s, 0)).isNull()
        cache.close()
        assertThat(decoder.closed).isTrue()
    }
}
