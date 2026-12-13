package app.rakho

import android.content.Context
import android.net.Uri
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.rakho.domain.time.FrameRate
import app.rakho.media.FrameWatch
import com.google.common.collect.ImmutableList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Temporary (issue #56 spike): Rakho's exports fail on API 37 emulators while raw MediaCodec
 * works. Each rung adds one ingredient of Rakho's section render to a plain Media3 export; the
 * first failing rung names the cause.
 */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class Api37BisectTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun input(): Uri = Uri.fromFile(File(FixtureProject.dir(context, InstrumentationRegistry.getArguments()), "clip1-avc.mp4"))

    private fun run(
        clip: Boolean = false,
        effects: List<Effect> = listOf(Presentation.createForWidthAndHeight(360, 640, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)),
        portrait: Boolean = false,
        rakhoEncoder: Boolean = false,
    ) {
        val uri = input()
        val item = MediaItem.Builder().setUri(uri).apply {
            if (clip) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionUs(0).setEndPositionUs(4_000_000).build())
        }.build()
        val edited = EditedMediaItem.Builder(item).setRemoveAudio(true).setEffects(Effects(emptyList(), effects)).build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(setOf(androidx.media3.common.C.TRACK_TYPE_VIDEO)).addItem(edited).build()).build()
        val out = File(context.cacheDir, "bisect.mp4").apply { delete() }
        val done = CountDownLatch(1)
        var error: ExportException? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val builder = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H264).setPortraitEncodingEnabled(portrait)
            if (rakhoEncoder) {
                builder.setEncoderFactory(DefaultEncoderFactory.Builder(context)
                    .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(1_500_000).setiFrameIntervalSeconds(4f).build())
                    .setEnableFallback(false).build())
            }
            builder.addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.countDown()
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    error = exportException
                    done.countDown()
                }
            }).build().start(composition, out.path)
        }
        assertTrue("timed out", done.await(120, TimeUnit.SECONDS))
        assertEquals("failed: ${error?.errorCodeName} ${generateSequence(error as Throwable?) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }.take(600)}", null, error)
    }

    private fun watch(): Effect = OverlayEffect(ImmutableList.of<TextureOverlay>(FrameWatch(FrameRate.FPS_30, 0)))

    @Test fun rung1_gpuScaleAndEncode() = run()
    @Test fun rung2_plusPortraitEncoding() = run(portrait = true)
    @Test fun rung3_plusRakhoEncoderSettings() = run(portrait = true, rakhoEncoder = true)
    @Test fun rung4_plusClipping() = run(clip = true, portrait = true, rakhoEncoder = true)
    @Test fun rung5_plusFrameWatchOverlay() = run(clip = true, portrait = true, rakhoEncoder = true,
        effects = listOf(Presentation.createForWidthAndHeight(360, 640, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP), watch()))
    @Test fun rung6_overlayOnlyNoRakhoSettings() = run(effects = listOf(Presentation.createForWidthAndHeight(360, 640, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP), watch()))
}
