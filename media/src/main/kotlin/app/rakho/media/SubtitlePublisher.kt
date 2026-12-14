package app.rakho.media

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore

/**
 * Saves subtitle files to Download/Rakho (issue #105), where uploads to YouTube or Facebook can
 * pick them. Android lets apps write non-media files only to Downloads without a permission.
 * Writing the same name again (a retried export) replaces that file instead of adding a copy.
 */
class SubtitlePublisher(private val resolver: ContentResolver) {

    /** Writes [text] as [displayName]; returns its URI. */
    fun publish(displayName: String, text: String): Uri {
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val existing = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(displayName, "$PATH/"), null)?.use { c -> if (c.moveToFirst()) android.content.ContentUris.withAppendedId(collection, c.getLong(0)) else null }
        val uri = existing ?: resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: error("Downloads refused a new file")
        (resolver.openOutputStream(uri, "wt") ?: error("cannot write $displayName")).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    companion object {
        val PATH = "${Environment.DIRECTORY_DOWNLOADS}/Rakho"
        const val MIME = "application/x-subrip"
    }
}
