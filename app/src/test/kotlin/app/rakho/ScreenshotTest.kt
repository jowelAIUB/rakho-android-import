package app.rakho

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.rakho.data.RakhoDatabase
import app.rakho.domain.export.FailureKind
import app.rakho.domain.export.JobEvent
import app.rakho.domain.export.JobFailure
import app.rakho.domain.export.QualityOption
import app.rakho.domain.model.Aspect
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.model.Clip
import app.rakho.domain.model.ClipId
import app.rakho.domain.model.MusicTrack
import app.rakho.domain.model.SourceId
import app.rakho.domain.model.Timeline
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import app.rakho.domain.time.FrameRange
import app.rakho.domain.time.FrameRate
import app.rakho.ui.editor.CaptionEdit
import app.rakho.ui.editor.CaptionEditor
import app.rakho.ui.editor.EditorTimeline
import app.rakho.ui.editor.ExportSheet
import app.rakho.ui.editor.MusicSheet
import app.rakho.ui.editor.TrimScreen
import app.rakho.ui.editor.TrimSelection
import app.rakho.ui.editor.VolumeSheet
import app.rakho.ui.export.ExportScreen
import app.rakho.ui.exports.ExportsScreen
import app.rakho.ui.projects.ProjectsScreen
import app.rakho.ui.settings.SettingsScreen
import app.rakho.ui.studio.StudioScreen
import app.rakho.ui.theme.Rakho
import app.rakho.ui.theme.RakhoTheme
import app.rakho.ui.welcome.WelcomeScreen
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone

/**
 * Issue #58: every screen and key state, drawn with Robolectric's native graphics and compared
 * with the goldens in src/test/screenshots. Each is taken four ways: a typical phone, 200 % text,
 * Bangla, and a narrow 360 dp phone. Data and the clock are fixed, so a golden only changes when
 * the UI does. How to update goldens: docs/ci-cd.md, "Screenshot tests".
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScreenshotTest(private val variant: Variant) {
    enum class Variant(val qualifiers: String, val fontScale: Float) {
        PHONE("en-w411dp-h891dp-hdpi", 1f),
        LARGE_TEXT("en-w411dp-h891dp-hdpi", 2f),
        BANGLA("bn-w411dp-h891dp-hdpi", 1f),
        NARROW("en-w360dp-h740dp-hdpi", 1f),
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun variants(): List<Array<Any>> = Variant.entries.map { arrayOf(it) }

        /** 1 Dec 2026, 10:30 UTC: every saved time in the shots. */
        const val NOW = 1_796_121_000_000L
    }

    @get:Rule
    val compose = createComposeRule()

    private lateinit var graph: AppGraph

    @Before
    fun setUp() {
        RuntimeEnvironment.setQualifiers(variant.qualifiers)
        RuntimeEnvironment.setFontScale(variant.fontScale)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val context = ApplicationProvider.getApplicationContext<Context>()
        // No export parts from other tests: Settings shows the space they would free.
        java.io.File(context.filesDir, "exports").deleteRecursively()
        graph = AppGraph(context, RakhoDatabase.build(Room.inMemoryDatabaseBuilder(context, RakhoDatabase::class.java)), clock = { NOW })
    }

    /** A string as this variant's language shows it, to wait for data loaded off the main thread. */
    private fun text(id: Int, vararg args: Any): String = ApplicationProvider.getApplicationContext<Context>().getString(id, *args)

    /** @param waitFor text to wait for; any of several (Bangla shows Bengali digits). */
    private fun shot(name: String, vararg waitFor: String, content: @Composable () -> Unit) {
        // As in the app, where the Scaffold gives every screen the canvas colour and light text.
        compose.setContent { RakhoTheme { Surface(Modifier.fillMaxSize(), color = Rakho.Canvas, contentColor = Rakho.Text) { content() } } }
        if (waitFor.isNotEmpty()) compose.waitUntil(10_000) {
            waitFor.any { compose.onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("src/test/screenshots/${name}_${variant.name.lowercase()}.png")
    }

    private val clips = listOf(7L, 8, 9, 8, 8).mapIndexed { i, s -> Clip(ClipId("c$i"), SourceId("s$i"), 0, s * 30, muted = i == 2) }
    private val timeline = Timeline(
        clips = clips,
        captions = listOf(Caption(CaptionId("t1"), FrameRange(30, 150), "ঢাকা ডায়েরি"), Caption(CaptionId("t2"), FrameRange(300, 420), "Good morning")),
        music = MusicTrack(SourceId("m")),
    )

    private fun seedProjects() = runBlocking {
        graph.projects.create("p1", "Dhaka Diaries", timeline)
        graph.projects.create("p2", "Eid at home", Timeline(clips = clips.take(2)))
        graph.projects.create("p3", "Cox's Bazar trip", Timeline(clips = clips.take(4)))
    }

    /** A 1080p job for project p1, moved through [events]. */
    private fun seedJob(id: String, rescue: Boolean, vararg events: JobEvent): String = runBlocking {
        val draft = graph.projects.load("p1") ?: graph.projects.create("p1", "Dhaka Diaries", timeline)
        graph.exports.startOrGet(id, "a1", "p1", draft.revision.id, OutputProfile.of(Quality.P1080, Aspect.PORTRAIT_9_16), 1200, rescue)
        for (e in events) graph.exports.apply(id, e)
        id
    }

    // ---- Home, projects, exports, settings ------------------------------------------------

    @Test
    fun welcome(): Unit = shot("welcome", "Rakho") { WelcomeScreen(graph.preferences, {}, {}) }

    @Test
    fun studioEmpty(): Unit = shot("studio_empty", text(R.string.studio_empty)) { StudioScreen(graph, {}, {}, {}) }

    @Test
    fun studioWithProjects() {
        seedProjects()
        shot("studio_projects", "Dhaka Diaries") { StudioScreen(graph, {}, {}, {}) }
    }

    @Test
    fun projects() {
        seedProjects()
        shot("projects", "Eid at home") { ProjectsScreen(graph) {} }
    }

    @Test
    fun exportsList() {
        seedJob("done", false, JobEvent.BeginChecks("a1"), JobEvent.ChecksPassed("a1"), JobEvent.SectionVerified("a1", 1200),
            JobEvent.VideoComplete("a1"), JobEvent.Assembled("a1"), JobEvent.Published("a1", "content://media/1", 42_000_000))
        seedJob("failed", true, JobEvent.BeginChecks("a1"), JobEvent.Failed("a1", JobFailure(FailureKind.DECODE_ERROR, frame = 1020)))
        shot("exports", "1080x1920") { ExportsScreen(graph) {} }
    }

    @Test
    fun settings(): Unit = shot("settings", text(R.string.settings_reclaimable, "1 KB")) { SettingsScreen(graph) {} }

    // ---- Export progress and rescue -------------------------------------------------------

    @Test
    fun exportInProgress() {
        val job = seedJob("run", true, JobEvent.BeginChecks("a1"), JobEvent.ChecksPassed("a1"), JobEvent.SectionVerified("a1", 480))
        shot("export_progress", "0:40", "০:৪০") { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) }
    }

    @Test
    fun exportFailedWithRescue() {
        val job = seedJob("fail", true, JobEvent.BeginChecks("a1"), JobEvent.ChecksPassed("a1"), JobEvent.SectionVerified("a1", 960),
            JobEvent.Failed("a1", JobFailure(FailureKind.DECODE_ERROR, frame = 1020)))
        // The clip number is a second load after the job (issue #98): wait for it, in either language.
        shot("export_failed", "in clip 5", "ক্লিপ ৫") { ExportScreen(graph, job, onClose = {}, onOpenProject = {}) }
    }

    // ---- Editor ---------------------------------------------------------------------------

    @Composable
    private fun EditorParts(selected: Int?, selectedCaption: CaptionId? = null) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp)) {
                Box(Modifier.aspectRatio(9f / 16f, matchHeightConstraintsFirst = true).background(Rakho.Surface))
            }
            EditorTimeline(timeline, 240, selected, emptySet(), { _, _ -> null }, {}, {}, {}, {},
                noAudio = setOf(SourceId("s4")), selectedCaption = selectedCaption)
        }
    }

    @Test
    fun editorTimeline(): Unit = shot("editor_timeline") { EditorParts(selected = null) }

    @Test
    fun editorClipSelected(): Unit = shot("editor_clip_selected") { EditorParts(selected = 1) }

    @Test
    fun editorCaptionSelected(): Unit = shot("editor_caption_selected") { EditorParts(selected = null, selectedCaption = CaptionId("t1")) }

    @Test
    fun editorCaptionLanguages(): Unit = shot("editor_caption_languages") {
        val translated = timeline.copy(
            captions = timeline.captions.map { it.copy(translations = mapOf("es" to "Buenos días, Dhaka", "hi" to "सुप्रभात")) },
            shownLanguage = "es",
        )
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth())
            app.rakho.ui.editor.CaptionLanguageSwitcher(translated.captionLanguages, translated.shownLanguage) {}
            EditorTimeline(translated, 240, null, emptySet(), { _, _ -> null }, {}, {}, {}, {})
        }
    }

    @Test
    fun translateSheet(): Unit = shot("translate") {
        Column(Modifier.padding(20.dp)) {
            app.rakho.ui.editor.TranslateSheet(listOf("bn", "en", "es", "hi", "ja", "zh"), setOf("es"), "en", listOf("hi"), false, null, null, 0, { _, _, _, _ -> }, {})
        }
    }

    @Test
    fun autoCaptions(): Unit = shot("auto_captions") {
        Column(Modifier.padding(20.dp)) {
            app.rakho.ui.editor.AutoCaptionSheet(listOf(
                java.util.Locale.forLanguageTag("en-US") to app.rakho.speech.SpeechAvailability.AVAILABLE,
                java.util.Locale.forLanguageTag("bn-BD") to app.rakho.speech.SpeechAvailability.DOWNLOADABLE,
                java.util.Locale.forLanguageTag("hi-IN") to app.rakho.speech.SpeechAvailability.DOWNLOADABLE,
            ), hasCaptions = true, running = null, failure = null, onStart = { _, _ -> }, onCancel = {})
        }
    }

    @Test
    fun captionOnPreview(): Unit = shot("caption_editor") {
        Box(Modifier.padding(24.dp).aspectRatio(9f / 16f).background(Rakho.Surface)) {
            CaptionEditor(CaptionEdit(CaptionId("t1"), "ঢাকা ডায়েরি · শুভ সকাল", 0.7f), onDone = { _, _ -> }, onCancel = {})
        }
    }

    @Test
    fun trim(): Unit = shot("trim") {
        TrimScreen(title = "Trim clip 2", rate = FrameRate(30, 1), selection = TrimSelection(30, 120, 300), aspect = 9f / 16f,
            thumbnails = List(10) { null }, playing = false, onChange = { _, _ -> }, onTogglePlay = {}, onCancel = {}, onDone = {})
    }

    @Test
    fun exportSheet(): Unit = shot("export_sheet") {
        Column(Modifier.padding(20.dp)) {
            ExportSheet(listOf(QualityOption(Quality.P1080, true, true), QualityOption(Quality.P720, true, true)), Quality.P1080,
                Aspect.PORTRAIT_9_16, 1200, rescueDefault = true) { _, _, _ -> }
        }
    }

    @Test
    fun exportSheetUnsupported(): Unit = shot("export_sheet_unsupported") {
        Column(Modifier.padding(20.dp)) {
            ExportSheet(listOf(QualityOption(Quality.P1080, false), QualityOption(Quality.P720, true, false)), Quality.P720,
                Aspect.PORTRAIT_9_16, 1200, rescueDefault = false) { _, _, _ -> }
        }
    }

    @Test
    fun volume(): Unit = shot("volume") { Column(Modifier.padding(20.dp)) { VolumeSheet(2, true, 1.5f, false, {}, {}) } }

    @Test
    fun music(): Unit = shot("music") { Column(Modifier.padding(20.dp)) { MusicSheet(0.5f, {}, {}, {}) } }
}
