package app.rakho.diagnostics

import android.content.Context
import android.os.Build
import app.rakho.BuildConfig
import java.io.File

/**
 * Keeps a technical report of the last crash on the device, so a tester can read it and choose
 * to share it. Nothing is sent anywhere automatically. Reports never contain media, file names,
 * paths or content URIs: exception messages are scrubbed and only stack frames are kept.
 */
object CrashReports {
    private const val FILE = "last_crash.txt"
    private val CONTENT_URI = Regex("""content://\S+""")
    private val FILE_URI = Regex("""file://\S+""")
    private val PATH = Regex("""(/storage|/sdcard|/data|/mnt)/\S+""")
    private val QUOTED = Regex(""""[^"]{1,200}"|'[^']{1,200}'""")

    /** Removes anything that could identify the user's media from free text. */
    fun scrub(text: String?): String = text.orEmpty()
        .replace(CONTENT_URI, "<uri>")
        .replace(FILE_URI, "<uri>")
        .replace(PATH, "<path>")
        .replace(QUOTED, "<text>")
        .take(300)

    /** A report of [error]: exception types, scrubbed messages and stack frames, with build and OS. */
    fun format(error: Throwable, where: String): String = buildString {
        appendLine("Rakho ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("Where: $where")
        var e: Throwable? = error
        var depth = 0
        while (e != null && depth < 6) {
            appendLine((if (depth == 0) "" else "Caused by: ") + e.javaClass.name + ": " + scrub(e.message))
            e.stackTrace.take(if (depth == 0) 25 else 12).forEach { appendLine("    at $it") }
            e = e.cause.takeIf { it !== e }
            depth++
        }
    }

    fun record(context: Context, error: Throwable, where: String) {
        // Recording must never throw: it runs while something else is already failing.
        try {
            File(context.filesDir, FILE).writeText(format(error, where))
        } catch (_: Exception) {
        }
    }

    fun last(context: Context): String? = File(context.filesDir, FILE).takeIf { it.isFile }?.readText()

    fun clear(context: Context) {
        File(context.filesDir, FILE).delete()
    }

    /** Records uncaught exceptions, then lets Android handle the crash as before. */
    fun install(context: Context) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(app, error, "uncaught on ${thread.name}")
            previous?.uncaughtException(thread, error)
        }
    }
}
