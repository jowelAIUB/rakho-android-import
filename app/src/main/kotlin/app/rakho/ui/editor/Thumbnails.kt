package app.rakho.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.rakho.domain.model.SourceId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.withContext
import java.io.Closeable

/** Decodes one small frame of a source; null when it can't. Called on one background thread at a time. */
fun interface FrameDecoder : Closeable {
    fun decode(source: SourceId, atUs: Long): Bitmap?
    override fun close() = Unit
}

/**
 * The timeline's thumbnails (issue #36): decoded off the main thread, one at a time (a phone's
 * decoders are shared with the preview), and kept in a cache bounded by bytes. A frame several
 * tiles ask for at once is decoded once.
 */
class ThumbnailCache(
    private val decoder: FrameDecoder,
    maxBytes: Int = DEFAULT_BYTES,
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : Closeable {
    private data class Key(val source: SourceId, val atUs: Long)

    private val cache = object : LruCache<Key, ImageBitmap>(maxBytes) {
        override fun sizeOf(key: Key, value: ImageBitmap): Int = value.width * value.height * BYTES_PER_PIXEL
    }
    private val pending = HashMap<Key, CompletableDeferred<ImageBitmap?>>()

    /** The cached frame, or null; never decodes. */
    fun peek(source: SourceId, atUs: Long): ImageBitmap? = cache.get(Key(source, atUs))

    suspend fun get(source: SourceId, atUs: Long): ImageBitmap? {
        val key = Key(source, atUs)
        cache.get(key)?.let { return it }
        val (deferred, owner) = synchronized(pending) {
            pending[key]?.let { it to false } ?: CompletableDeferred<ImageBitmap?>().also { pending[key] = it }.let { it to true }
        }
        if (!owner) return deferred.await()
        val image = try {
            withContext(dispatcher) { runCatching { decoder.decode(source, atUs) }.getOrNull()?.asImageBitmap() }
        } finally {
            synchronized(pending) { pending.remove(key) }
        }
        image?.let { cache.put(key, it) }
        deferred.complete(image)
        return image
    }

    override fun close() {
        cache.evictAll()
        decoder.close()
    }

    companion object {
        /** About 300 thumbnails of 128x72: a few screens of timeline, a few MB. */
        const val DEFAULT_BYTES = 12 * 1024 * 1024
        private const val BYTES_PER_PIXEL = 4
    }
}

/** Reads frames with one MediaMetadataRetriever per source, kept open while the editor is. */
class RetrieverFrameDecoder(private val context: Context, private val uri: (SourceId) -> Uri?) : FrameDecoder {
    private val retrievers = HashMap<SourceId, MediaMetadataRetriever?>()

    @Synchronized
    override fun decode(source: SourceId, atUs: Long): Bitmap? {
        val retriever = retrievers.getOrPut(source) {
            val u = uri(source) ?: return null
            runCatching { MediaMetadataRetriever().apply { setDataSource(context, u) } }.getOrNull()
        } ?: return null
        return retriever.getScaledFrameAtTime(atUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, THUMB_PX, THUMB_PX)
    }

    @Synchronized
    override fun close() {
        for (r in retrievers.values) try { r?.release() } catch (_: Exception) { }
        retrievers.clear()
    }

    private companion object {
        const val THUMB_PX = 128
    }
}
