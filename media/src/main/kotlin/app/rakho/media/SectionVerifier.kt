package app.rakho.media

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.rakho.domain.render.OutputProfile
import java.io.File
import java.security.MessageDigest

sealed interface SectionCheck {
    data class Valid(val sha256: String, val bytes: Long, val codecConfigDigest: String) : SectionCheck
    data class Invalid(val reason: String) : SectionCheck
}

/**
 * Checks a rendered section before it may be committed: one video track in the output
 * profile's codec and size, a sync sample first, and pictures that [SectionTiming] can place on
 * the section's frames (in order, near their own time, without long gaps). Also hashes
 * the file and digests the codec configuration (SPS/PPS) for the assembly gate.
 */
@OptIn(UnstableApi::class)
class SectionVerifier(private val context: Context) {

    fun check(file: File, frames: Long, profile: OutputProfile): SectionCheck {
        if (!file.isFile || file.length() == 0L) return SectionCheck.Invalid("empty file")
        val reader = try {
            TrackReader.open(context, file, "video/")
        } catch (e: Exception) {
            return SectionCheck.Invalid("unreadable: ${e.javaClass.simpleName}")
        }
        reader.use { r ->
            val f = r.format
            if (f.sampleMimeType != profile.videoMime) return SectionCheck.Invalid("codec ${f.sampleMimeType}")
            if (f.width != profile.width || f.height != profile.height) return SectionCheck.Invalid("size ${f.width}x${f.height}")
            if (f.initializationData.isEmpty()) return SectionCheck.Invalid("no codec configuration")
            // Pictures are placed on the frame grid the way the assembler will write them: camera
            // footage at a variable frame rate may hold one picture over two frames (issue #52).
            when (val placement = SectionTiming.place(context, file, frames, profile.rate)) {
                is SectionTiming.Placement.Bad -> return SectionCheck.Invalid(placement.reason)
                is SectionTiming.Placement.Ok -> Unit
            }
            val config = MessageDigest.getInstance("SHA-256").apply { f.initializationData.forEach { update(it) } }.digest()
            return SectionCheck.Valid(sha256(file), file.length(), config.joinToString("") { "%02x".format(it) })
        }
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1 shl 16).use { input ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

    }
}
