package app.rakho.diagnostics

import android.content.Context
import android.media.MediaCodecList
import android.os.Build
import app.rakho.BuildConfig
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.render.OutputProfile
import java.io.File

/**
 * A technical report for each failed export, so a tester can read it and choose to share it from
 * the failure screen. Nothing is sent anywhere automatically. Like [CrashReports], reports never
 * contain media, file names, paths or content URIs: only formats, codec names, scrubbed exception
 * messages and stack frames.
 */
object ExportReports {
    private const val DIR = "export-reports"
    private const val KEEP = 10

    /** What the export was doing, for the report header. */
    data class Context(
        val where: String,
        val profile: OutputProfile? = null,
        val encoder: String? = null,
        val sources: Collection<SourceInfo> = emptyList(),
        val frame: Long? = null,
    )

    fun format(jobId: String, at: Context, error: Throwable?): String = buildString {
        appendLine("Rakho ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Export ${jobId.take(8)}: ${at.where}")
        at.profile?.let { appendLine("Output: ${it.id}, ${it.videoMime}, ${it.videoBitrate / 1000} kbps") }
        appendLine("Encoder chosen: ${at.encoder ?: "none"}")
        at.frame?.let { appendLine("Frame: $it") }
        at.sources.forEachIndexed { i, s ->
            appendLine("Source ${i + 1}: ${s.videoMime ?: "no video"} ${s.width}x${s.height} rot ${s.rotationDegrees}" +
                (if (s.isHdr) " HDR" else "") + ", ${s.durationUs / 1000} ms, audio ${s.audioMime ?: "none"}")
        }
        at.profile?.let { appendLine("Video encoders for ${it.videoMime}: ${encodersFor(it.videoMime)}") }
        at.profile?.let { p -> encoderFit(p).forEach { appendLine(it) } }
        if (error != null) append(CrashReports.format(error, at.where).lineSequence().drop(3).joinToString("\n"))
    }

    fun record(context: android.content.Context, jobId: String, at: Context, error: Throwable? = null) {
        // Recording must never throw: it runs while an export is already failing.
        try {
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            File(dir, fileName(jobId)).writeText(format(jobId, at, error))
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        } catch (_: Exception) {
        }
    }

    fun forJob(context: android.content.Context, jobId: String): String? =
        File(File(context.filesDir, DIR), fileName(jobId)).takeIf { it.isFile }?.readText()

    /** Job ids are UUIDs; anything else is reduced to safe characters. */
    private fun fileName(jobId: String) = jobId.filter { it.isLetterOrDigit() || it == '-' }.take(64) + ".txt"

    /**
     * For each encoder: can it encode this exact size, portrait and landscape, at the profile's
     * rate? Plus its alignment and the heights it allows at this width, which says why not.
     */
    private fun encoderFit(profile: OutputProfile): List<String> = try {
        val fps = profile.rate.numerator.toDouble() / profile.rate.denominator
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals(profile.videoMime, ignoreCase = true) } }
            .mapNotNull { info ->
                val caps = info.getCapabilitiesForType(profile.videoMime).videoCapabilities ?: return@mapNotNull null
                val heights = runCatching { caps.getSupportedHeightsFor(profile.width).toString() }.getOrDefault("none")
                "  ${info.name}: ${profile.width}x${profile.height}@${fps.toInt()} " +
                    "${caps.areSizeAndRateSupported(profile.width, profile.height, fps)}, " +
                    "${profile.height}x${profile.width}@${fps.toInt()} ${caps.areSizeAndRateSupported(profile.height, profile.width, fps)}, " +
                    "align ${caps.widthAlignment}x${caps.heightAlignment}, heights at width ${profile.width}: $heights"
            }
    } catch (_: RuntimeException) {
        emptyList()
    }

    private fun encodersFor(mime: String): String = try {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { info -> info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
            .joinToString { info ->
                val caps = info.getCapabilitiesForType(mime).videoCapabilities
                "${info.name} (${caps?.supportedWidths}x${caps?.supportedHeights})"
            }.ifEmpty { "none" }
    } catch (_: RuntimeException) {
        "unknown"
    }
}
