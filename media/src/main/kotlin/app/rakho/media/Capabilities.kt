package app.rakho.media

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EncoderUtil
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
    /**
     * HDR sources this phone can't turn into SDR: no decoder with an HDR profile for the codec, or
     * no GPU support for OpenGL tone mapping (GL_EXT_YUV_target). Exports stop before rendering.
     */
    val hdrUnsupported: List<SourceInfo> = emptyList(),
)

/**
 * Whether an HDR clip can be exported as SDR: a decoder advertises one of the codec's HDR profiles
 * (HEVC Main10, VP9 profile 2, ...), and the GPU can tone-map (issue #65).
 */
fun hdrConvertible(decoderProfiles: Set<Int>, hdrProfiles: Set<Int>, gpuToneMapping: Boolean): Boolean =
    gpuToneMapping && decoderProfiles.any { it in hdrProfiles }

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

@OptIn(UnstableApi::class)
/** Queries the device's codecs before export. Results feed Preflight and the rescue capability flag. */
class Capabilities(
    private val list: MediaCodecList = MediaCodecList(MediaCodecList.REGULAR_CODECS),
    /** OpenGL HDR tone mapping samples 10-bit YUV directly, which needs GL_EXT_YUV_target. */
    private val gpuToneMapping: () -> Boolean = { runCatching { GlUtil.isYuvTargetExtensionSupported() }.getOrDefault(false) },
) {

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
        val hdr = sources.filter { it.hasVideo && it.isHdr }
        val toneMapping by lazy(gpuToneMapping)
        val hdrUnsupported = hdr.filterNot { s ->
            val mime = s.videoMime ?: return@filterNot false
            val hdrProfiles = (EncoderUtil.getCodecProfilesForHdrFormat(mime, C.COLOR_TRANSFER_HLG) +
                EncoderUtil.getCodecProfilesForHdrFormat(mime, C.COLOR_TRANSFER_ST2084)).toSet()
            val decoderProfiles = list.codecInfos
                .filter { info -> !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) } }
                .flatMap { info -> info.getCapabilitiesForType(mime).profileLevels.map { it.profile } }
                .toSet()
            hdrConvertible(decoderProfiles, hdrProfiles, toneMapping)
        }
        return CodecReport(
            encoderName = chosen?.first?.name,
            encoderSupportsProfile = chosen != null,
            undecodable = undecodable,
            hardwareEncoder = chosen?.first?.hardware ?: false,
            encodeRotated = chosen?.second ?: false,
            hdrUnsupported = hdrUnsupported,
        )
    }

    private fun isHardware(info: MediaCodecInfo): Boolean = info.isHardwareAccelerated
}
