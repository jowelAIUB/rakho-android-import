package app.rakho.ui.importer

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import java.io.File
import java.util.UUID

/**
 * "Share to Rakho" (issue #103): videos other apps send with the system share sheet (Gallery,
 * Files, WhatsApp, Telegram, a reel saved from Facebook...). Rakho never downloads from links:
 * it has no internet permission, and pulling a file from a social network's page would break
 * that network's terms.
 */
object SharedClips {
    /** The video URIs a share intent carries, in order, without duplicates; empty for any other intent. */
    fun urisFrom(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return emptyList()
        }.ifEmpty { intent.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } }.orEmpty() }
        // Only content the sender lent us: never a file path in another app's storage.
        return uris.filter { it.scheme == "content" }.distinct()
    }
}

/**
 * Copies shared videos into Rakho's private storage. A share lends read access only while this
 * screen is open, so a project that pointed at the sender's file would lose the clip later.
 * The copy is Rakho's own, kept with the project's other data and never backed up.
 */
class SharedClipStore(
    private val context: Context,
    private val dir: File = File(context.filesDir, "shared"),
    /** Free bytes where copies are written. */
    private val freeBytes: (File) -> Long = { StatFs(it.path).availableBytes },
    /** The shared file's size, when its app says. */
    private val sizeOf: (Uri) -> Long? = { uri -> querySize(context, uri) },
) {
    sealed interface Result {
        data class Copied(val uri: Uri) : Result
        /** The copy would leave less than [RESERVE_BYTES] free. */
        data object NoSpace : Result
        data object Unreadable : Result
    }

    fun copy(uri: Uri): Result {
        dir.mkdirs()
        val size = sizeOf(uri)
        if (size != null && freeBytes(dir) - size < RESERVE_BYTES) return Result.NoSpace
        val out = File(dir, "${UUID.randomUUID()}.${extension(uri)}")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return Result.Unreadable
            input.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
            if (out.length() == 0L) { out.delete(); Result.Unreadable } else Result.Copied(Uri.fromFile(out))
        } catch (e: Exception) {
            out.delete()
            if (e is java.io.IOException && freeBytes(dir) < RESERVE_BYTES) Result.NoSpace else Result.Unreadable
        }
    }

    /** Some apps' providers throw for getType; the extension is cosmetic, so fall back to mp4. */
    private fun extension(uri: Uri): String =
        runCatching { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(context.contentResolver.getType(uri)) }.getOrNull() ?: "mp4"

    companion object {
        private fun querySize(context: Context, uri: Uri): Long? = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
            }
        }.getOrNull()

        /** Left free after a copy, so the export and the phone keep room to work. */
        const val RESERVE_BYTES = 200L * 1024 * 1024
    }
}
