package app.rakho.media

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.inspector.MediaExtractorCompat
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.SourceInfo
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

sealed interface ProbeResult {
    data class Readable(val info: SourceInfo, val displayName: String?, val mimeType: String?) : ProbeResult

    /** Access was revoked or the item was deleted. */
    data object Missing : ProbeResult

    /** The provider exists but the bytes are not on the device (e.g. a cloud item offline). */
    data object Unavailable : ProbeResult

    /** Readable but has no usable video track or an unsupported container. */
    data class Unsupported(val reason: String) : ProbeResult
}

/** Reads track facts and content digests from selected media. Never logs URIs or names. */
@OptIn(UnstableApi::class)
class SourceProber(private val context: Context) {

    /**
     * Average pictures per second over the first [RATE_WINDOW_US] of the track, from the picture
     * times themselves: container frame-rate fields are often missing or nominal ("30") on
     * variable-rate camera files. Only timestamps are read, no picture data.
     */
    private fun measureFrameRate(extractor: MediaExtractorCompat, track: Int): Float? {
        extractor.selectTrack(track)
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        var count = 0
        while (count < MAX_RATE_SAMPLES) {
            val t = extractor.sampleTime
            if (t < 0) break
            if (first != Long.MAX_VALUE && t > first + RATE_WINDOW_US) break
            first = minOf(first, t)
            last = maxOf(last, t)
            count++
            if (!extractor.advance()) break
        }
        extractor.unselectTrack(track)
        if (count < 2 || last <= first) return null
        return ((count - 1) * 1_000_000.0 / (last - first)).toFloat()
    }

    suspend fun probe(id: SourceId, uri: Uri): ProbeResult = withContext(Dispatchers.IO) {
        // File URIs (app-private compatibility copies, test fixtures) have no provider to query.
        val (name, size) = if (uri.scheme == "file") {
            val f = java.io.File(uri.path ?: "")
            if (!f.isFile) return@withContext ProbeResult.Missing
            f.name to f.length()
        } else try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) 0L else c.getLong(1)) else null
            } ?: return@withContext ProbeResult.Missing
        } catch (_: SecurityException) {
            return@withContext ProbeResult.Missing
        }
        val extractor = MediaExtractorCompat(context)
        try {
            if (uri.scheme == "file") extractor.setDataSource(uri.path!!) else extractor.setDataSource(context, uri, null)
        } catch (_: FileNotFoundException) {
            extractor.release()
            return@withContext ProbeResult.Missing
        } catch (_: SecurityException) {
            extractor.release()
            return@withContext ProbeResult.Missing
        } catch (e: Exception) {
            extractor.release()
            return@withContext if (size == 0L) ProbeResult.Unavailable else ProbeResult.Unsupported(e.javaClass.simpleName)
        }
        try {
            var video: MediaFormat? = null
            var videoTrack = -1
            var audio: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (video == null && mime.startsWith("video/")) { video = f; videoTrack = i }
                if (audio == null && mime.startsWith("audio/")) audio = f
            }
            val duration = listOfNotNull(video, audio).maxOfOrNull { if (it.containsKey(MediaFormat.KEY_DURATION)) it.getLong(MediaFormat.KEY_DURATION) else 0L } ?: 0L
            if (video == null && audio == null) return@withContext ProbeResult.Unsupported("no tracks")
            val transfer = video?.takeIf { it.containsKey(MediaFormat.KEY_COLOR_TRANSFER) }?.getInteger(MediaFormat.KEY_COLOR_TRANSFER)
            val info = SourceInfo(
                id = id,
                durationUs = duration,
                width = video?.getInteger(MediaFormat.KEY_WIDTH) ?: 0,
                height = video?.getInteger(MediaFormat.KEY_HEIGHT) ?: 0,
                rotationDegrees = video?.takeIf { it.containsKey(MediaFormat.KEY_ROTATION) }?.getInteger(MediaFormat.KEY_ROTATION)?.let { ((it % 360) + 360) % 360 } ?: 0,
                hasVideo = video != null,
                hasAudio = audio != null,
                videoMime = video?.getString(MediaFormat.KEY_MIME),
                audioMime = audio?.getString(MediaFormat.KEY_MIME),
                isHdr = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG,
                sizeBytes = size,
                frameRate = if (videoTrack >= 0) measureFrameRate(extractor, videoTrack) else null,
            )
            ProbeResult.Readable(info, name, context.contentResolver.getType(uri))
        } finally {
            extractor.release()
        }
    }

    /** SHA-256 of the source bytes, read off the main thread and cancellable between chunks. */
    suspend fun digest(uri: Uri): String? = withContext(Dispatchers.IO) {
        val md = MessageDigest.getInstance("SHA-256")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    coroutineContext.ensureActive()
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            } ?: return@withContext null
        } catch (_: FileNotFoundException) {
            return@withContext null
        } catch (_: SecurityException) {
            return@withContext null
        }
        md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** How much of the video track measures its frame rate: enough for a stable average, fast to read. */
private const val RATE_WINDOW_US = 3_000_000L
private const val MAX_RATE_SAMPLES = 400
