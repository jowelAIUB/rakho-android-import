package app.rakho

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Temporary (issue #56 spike): every export fails on API 37 emulators with the encoder released
 * mid-stream. Is it the platform's software encoder, or Rakho's pipeline? Two baselines without
 * any Rakho code: Media3 Transformer with no effects, and raw MediaCodec with byte-buffer input.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class Api37BaselineEncodeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun media3TransformerWithoutEffects() {
        val dir = FixtureProject.dir(context, InstrumentationRegistry.getArguments())
        val input = File(dir, "clip1-avc.mp4")
        val out = File(context.cacheDir, "baseline.mp4").apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val transformer = Transformer.Builder(context).addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.countDown()
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    error = exportException
                    done.countDown()
                }
            }).build()
            transformer.start(MediaItem.fromUri(Uri.fromFile(input)), out.path)
        }
        assertTrue("timed out", done.await(120, TimeUnit.SECONDS))
        assertEquals("Media3 baseline failed: ${error?.errorCodeName} ${error?.cause}", null, error)
    }

    @Test
    fun rawMediaCodecEncodesSixtyFrames() {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, 360, 640).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val name = codec.name
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        val frame = ByteArray(360 * 640 * 3 / 2) { 128.toByte() }
        val info = MediaCodec.BufferInfo()
        var fed = 0
        var encoded = 0
        val deadline = System.currentTimeMillis() + 60_000
        while (encoded < 60 && System.currentTimeMillis() < deadline) {
            if (fed < 60) {
                val i = codec.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    codec.getInputBuffer(i)!!.put(frame)
                    codec.queueInputBuffer(i, 0, frame.size, fed * 33_333L, if (fed == 59) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    fed++
                }
            }
            val o = codec.dequeueOutputBuffer(info, 10_000)
            if (o >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) encoded++
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop()
        codec.release()
        assertTrue("$name encoded $encoded of 60 frames", encoded >= 55)
    }
}
