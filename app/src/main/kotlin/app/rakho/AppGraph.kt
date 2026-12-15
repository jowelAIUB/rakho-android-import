package app.rakho

import android.content.Context
import app.rakho.speech.CompositeSpeechEngine
import app.rakho.speech.MlKitSpeechEngine
import app.rakho.speech.VoskSpeechEngine
import app.rakho.speech.SpeechEngine
import app.rakho.translate.MlKitTranslationEngine
import app.rakho.translate.TranslationEngine
import app.rakho.data.ExportRepository
import app.rakho.data.ProjectRepository
import app.rakho.data.RakhoDatabase
import app.rakho.data.SourceRepository
import app.rakho.export.ExportCoordinator
import app.rakho.export.ExportLauncher
import app.rakho.settings.Preferences
import app.rakho.media.Capabilities
import app.rakho.media.AacPrimingCache
import app.rakho.media.GalleryPublisher
import app.rakho.media.MediaRenderer
import app.rakho.media.SectionStore
import app.rakho.media.SectionVerifier
import app.rakho.media.SourceProber
import app.rakho.diagnostics.CrashReports
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File

/** Application-wide objects, created once. Constructor wiring keeps every dependency explicit and testable. */
class AppGraph(
    context: Context,
    val database: RakhoDatabase = RakhoDatabase.open(context),
    /** Wall clock for saved times; screenshot tests fix it so dates in the UI never change. */
    clock: () -> Long = System::currentTimeMillis,
) {
    val appContext: Context = context.applicationContext
    private val app = appContext
    /** Background work; an unexpected error is recorded for the crash report instead of closing the app. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
        CrashReports.record(context.applicationContext, e, "background")
    })
    val projects = ProjectRepository(database, clock = clock)
    val sources = SourceRepository(database)
    val exports = ExportRepository(database, clock = clock)
    val prober = SourceProber(app)
    /** Measured AAC encoder priming per device build; see AacPriming. */
    val priming = AacPrimingCache(app.getSharedPreferences("aac_priming", Context.MODE_PRIVATE))
    val renderer = MediaRenderer(app, priming)

    /** Recoverable work lives in durable app-private storage, excluded from backup (see backup rules). */
    val sectionStore = SectionStore(File(app.filesDir, "exports"), SectionVerifier(app))
    val publisher = GalleryPublisher(app.contentResolver)
    /** What this phone's codecs can do: preflight in the coordinator, and the export sheet's qualities. */
    val capabilities = Capabilities()
    /** On-device caption translation (issue #106); created on first use, never in tests that don't ask. */
    val translation: TranslationEngine by lazy { MlKitTranslationEngine() }
    /** On-device speech recognition for automatic captions (issue #107); created on first use. */
    /** Google's engine where the phone has it, otherwise offline Vosk (issue #112). */
    val voskSpeech: VoskSpeechEngine by lazy { VoskSpeechEngine(appContext) }
    val speech: SpeechEngine by lazy { CompositeSpeechEngine(MlKitSpeechEngine(), voskSpeech) }
    val coordinator = ExportCoordinator(app, projects, sources, exports, sectionStore, renderer, prober, publisher, capabilities)
    val preferences = Preferences(app)

    /** Created on first use from the main thread (it observes the process lifecycle). */
    val launcher: ExportLauncher by lazy { ExportLauncher(app, this) }
}
