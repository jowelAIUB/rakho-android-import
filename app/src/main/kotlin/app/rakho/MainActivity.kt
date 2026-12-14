package app.rakho

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import app.rakho.ui.importer.SharedClips
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import app.rakho.settings.Preferences
import app.rakho.ui.RakhoNavHost
import app.rakho.ui.theme.RakhoTheme
import java.util.Locale

class MainActivity : ComponentActivity() {

    /** Applies the in-app language choice; "system" follows the phone. Works on every supported release. */
    override fun attachBaseContext(newBase: Context) {
        val language = Preferences(newBase).language
        if (language == Preferences.SYSTEM) {
            super.attachBaseContext(newBase)
        } else {
            val config = Configuration(newBase.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            super.attachBaseContext(newBase.createConfigurationContext(config))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val openJob = intent?.getStringExtra(EXTRA_JOB)
        val bangla = resources.configuration.locales[0].language == "bn"
        setContent {
            RakhoTheme(bangla = bangla) {
                RakhoNavHost(graph = graph, startJob = openJob, onLanguageChanged = { recreate() },
                    // Only on first creation: a recreated activity (rotation, language) must not add them again.
                    shared = if (savedInstanceState == null) SharedClips.urisFrom(intent) else emptyList())
            }
        }
    }

    companion object {
        private const val EXTRA_JOB = "job"

        /** Deep link from the export notification to the job's current state. */
        fun openJob(context: Context, jobId: String) = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_JOB, jobId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}
