package app.rakho.ui.importer

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a clip with the phone's own camera app. The video is written straight into the
 * user's gallery (DCIM/Rakho), so it belongs to them and survives deleting the draft or
 * uninstalling Rakho. Rakho itself needs no camera or microphone permission: the camera app
 * records and Rakho only grants it write access to that one new gallery item.
 */
object CameraCapture {
    /** True when a camera app on this phone can record video for us. */
    fun available(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) &&
            Intent(MediaStore.ACTION_VIDEO_CAPTURE).resolveActivity(context.packageManager) != null

    /** Creates the empty gallery item the camera app records into. */
    fun newTarget(context: Context): Uri? {
        val name = "Rakho_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.ROOT).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DCIM}/Rakho")
        }
        return try {
            context.contentResolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
        } catch (_: Exception) {
            null
        }
    }

    /** Removes the empty item when recording was cancelled, so nothing blank stays in the gallery. */
    fun discard(context: Context, uri: Uri) {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (_: Exception) {
        }
    }
}
