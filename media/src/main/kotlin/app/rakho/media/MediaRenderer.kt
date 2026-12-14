package app.rakho.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Codec
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import app.rakho.domain.render.OutputProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Why a render stopped, mapped from Media3 error codes. Never contains paths or media names. */
class RenderException(val kind: Kind, val code: Int, cause: Throwable?) : Exception("render failed: $kind ($code)", cause) {
    enum class Kind { SOURCE_IO, DECODER, ENCODER, MUXER, EFFECT, UNSUPPORTED, UNKNOWN }
}

data class RenderResult(val durationMs: Long, val videoEncoder: String?, val audioEncoder: String?, val fallbackApplied: Boolean)

/**
 * Runs Media3 Transformer exports as cancellable suspend calls. Transformer is confined to
 * the main looper; cancelling the coroutine cancels the export and deletes nothing itself
 * (the caller owns temporary files).
 */
@OptIn(UnstableApi::class)
class MediaRenderer(private val context: Context, private val priming: AacPrimingCache? = null) {

    /**
     * Encodes a video-only section. Encoder fallback is disabled: a silent change of size or
     * profile on one section would make the sections impossible to join, so the render fails
     * instead and the job offers a standard export.
     */
    suspend fun renderSection(
        composition: Composition, profile: OutputProfile, sectionSeconds: Float, out: File,
        encodeRotated: Boolean = false, onProgress: (Int) -> Unit = {},
    ): RenderResult =
        run(composition, out, profile, encoderFactory(profile, keyFrameSeconds = sectionSeconds, allowFallback = false), encodeRotated, onProgress)

    /** Encodes the continuous audio mix only. */
    suspend fun renderAudio(composition: Composition, profile: OutputProfile, out: File, onProgress: (Int) -> Unit = {}): RenderResult =
        run(composition, out, profile, encoderFactory(profile, keyFrameSeconds = 1f, allowFallback = false), encodeRotated = false, onProgress)

    /** Encodes the whole timeline in one pass, allowing a reported fallback when the device needs it. */
    suspend fun renderFull(
        composition: Composition, profile: OutputProfile, out: File,
        encodeRotated: Boolean = false, onProgress: (Int) -> Unit = {},
    ): RenderResult =
        run(composition, out, profile, encoderFactory(profile, keyFrameSeconds = 1f, allowFallback = true), encodeRotated, onProgress)

    private fun encoderFactory(profile: OutputProfile, keyFrameSeconds: Float, allowFallback: Boolean): Codec.EncoderFactory {
        val base = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(profile.videoBitrate)
                    .setiFrameIntervalSeconds(keyFrameSeconds)
                    .build(),
            )
            .setEnableFallback(allowFallback)
            .build()
        // Report each AAC encoder's measured priming so audio is shifted by the true delay.
        return priming?.let { PrimingCorrectedEncoderFactory(base, it) } ?: base
    }

    /**
     * @param encodeRotated the device's encoder takes this portrait size only as landscape
     *   (issue #47): let Transformer encode landscape pixels with a quarter-turn rotation tag.
     */
    private suspend fun run(composition: Composition, out: File, profile: OutputProfile, factory: Codec.EncoderFactory, encodeRotated: Boolean, onProgress: (Int) -> Unit): RenderResult =
        withContext(Dispatchers.Main.immediate) {
            coroutineScope {
                var fallback = false
                val transformer = Transformer.Builder(context)
                    // H.264, or HEVC for "Smaller file" (issue #87). Part of every section digest.
                    .setVideoMimeType(profile.videoMime)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(factory)
                    // Upright pixels wherever the encoder takes the portrait size. Where it states
                    // its limits for landscape only (e.g. 1920x1088 on Android 10's software
                    // encoder), landscape pixels plus a rotation tag, as phone cameras store video.
                    .setPortraitEncodingEnabled(!encodeRotated)
                    .build()
                val poll = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                        delay(250)
                    }
                }
                try {
                    suspendCancellableCoroutine { cont ->
                        transformer.addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                cont.resume(RenderResult(exportResult.approximateDurationMs, exportResult.videoEncoderName, exportResult.audioEncoderName, fallback))
                            }

                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                cont.resumeWithException(map(exportException))
                            }

                            override fun onFallbackApplied(composition: Composition, originalTransformationRequest: androidx.media3.transformer.TransformationRequest, fallbackTransformationRequest: androidx.media3.transformer.TransformationRequest) {
                                fallback = true
                            }
                        })
                        cont.invokeOnCancellation { transformer.cancel() }
                        transformer.start(composition, out.absolutePath)
                    }
                } finally {
                    poll.cancel()
                }
            }
        }

    private fun map(e: ExportException): RenderException {
        val kind = when (e.errorCode) {
            in ExportException.ERROR_CODE_IO_UNSPECIFIED..ExportException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE -> RenderException.Kind.SOURCE_IO
            ExportException.ERROR_CODE_DECODER_INIT_FAILED, ExportException.ERROR_CODE_DECODING_FAILED,
            ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> RenderException.Kind.DECODER
            ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FAILED,
            ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED -> RenderException.Kind.ENCODER
            ExportException.ERROR_CODE_MUXING_FAILED, ExportException.ERROR_CODE_MUXING_TIMEOUT,
            ExportException.ERROR_CODE_MUXING_APPEND -> RenderException.Kind.MUXER
            ExportException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED, ExportException.ERROR_CODE_AUDIO_PROCESSING_FAILED -> RenderException.Kind.EFFECT
            else -> RenderException.Kind.UNKNOWN
        }
        return RenderException(kind, e.errorCode, e)
    }
}
