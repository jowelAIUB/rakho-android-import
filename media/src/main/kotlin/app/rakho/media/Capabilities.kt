package app.rakho.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import app.rakho.domain.model.SourceInfo
import app.rakho.domain.render.OutputProfile

data class CodecReport(
    val encoderName: String?,
    val encoderSupportsProfile: Boolean,
    /** Sources whose video cannot be decoded at their size on this device. */
    val undecodable: List<SourceInfo>,
    val hardwareEncoder: Boolean,
    /**
     * The encoder takes this portrait size only turned a quarter: encode landscape pixels with a
     * rotation tag, as phone cameras store portrait video (issue #47).
     */
    val encodeRotated: Boolean = false,
)

/** Whether one encoder can take the output size as asked, and turned a quarter. */
data class EncoderFit(val name: String, val asRequested: Boolean, val quarterTurned: Boolean, val hardware: Boolean)

/**
 * Picks the first encoder (the device's own preference order) that takes the size as asked, so
 * output stays upright pixels wherever possible. Otherwise, for portrait output only, the first
 * that takes it a quarter turned: Transformer can encode portrait frames as landscape plus a
 * rotation tag, but not the reverse. Returns the encoder and whether to encode rotated.
 */
fun chooseEncoder(fits: List<EncoderFit>, portrait: Boolean): Pair<EncoderFit, Boolean>? =
    fits.firstOrNull { it.asRequested }?.let { it to false }
        ?: fits.firstOrNull { portrait && it.quarterTurned }?.let { it to true }

/** Queries the device's codecs before export. Results feed Preflight and the rescue capability flag. */
class Capabilities(private val list: MediaCodecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)) {

    fun check(profile: OutputProfile, sources: Collection<SourceInfo>): CodecReport {
        val fps = profile.rate.numerator.toDouble() / profile.rate.denominator
        val fits = list.codecInfos.filter { info ->
            info.isEncoder && info.supportedTypes.any { it.equals(profile.videoMime, ignoreCase = true) }
        }.mapNotNull { info ->
            val caps = info.getCapabilitiesForType(profile.videoMime).videoCapabilities ?: return@mapNotNull null
            EncoderFit(info.name, caps.areSizeAndRateSupported(profile.width, profile.height, fps),
                caps.areSizeAndRateSupported(profile.height, profile.width, fps), isHardware(info))
        }
        val chosen = chooseEncoder(fits, portrait = profile.height > profile.width)
        val undecodable = sources.filter { it.hasVideo }.filterNot { s ->
            val mime = s.videoMime ?: return@filterNot false
            list.codecInfos.any { info ->
                !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                    info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(s.width, s.height) == true
            }
        }
        return CodecReport(
            encoderName = chosen?.first?.name,
            encoderSupportsProfile = chosen != null,
            undecodable = undecodable,
            hardwareEncoder = chosen?.first?.hardware ?: false,
            encodeRotated = chosen?.second ?: false,
        )
    }

    private fun isHardware(info: MediaCodecInfo): Boolean = info.isHardwareAccelerated
}
