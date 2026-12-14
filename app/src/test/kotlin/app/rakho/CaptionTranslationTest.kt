package app.rakho

import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.time.FrameRange
import app.rakho.translate.CaptionTranslation
import app.rakho.translate.CaptionTranslation.Progress
import app.rakho.translate.TranslationEngine
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertThrows
import org.junit.Test

/** Issue #106: translating captions with an on-device engine, here a fake. */
class CaptionTranslationTest {
    private class Fake(
        have: Set<String> = emptySet(),
        private val failDownload: String? = null,
        private val failText: String? = null,
    ) : TranslationEngine {
        val downloads = mutableListOf<Pair<String, Boolean>>()
        val owned = have.toMutableSet()
        override val languages = listOf("bn", "en", "es", "hi")
        override suspend fun downloaded() = owned.toSet()
        override suspend fun download(language: String, wifiOnly: Boolean) {
            if (language == failDownload) error("no network")
            downloads += language to wifiOnly
            owned += language
        }
        override suspend fun translate(text: String, from: String, to: String): String {
            if (text == failText) error("engine error")
            return "[$from>$to] $text"
        }
        override suspend fun delete(language: String) { owned -= language }
    }

    private val captions = listOf(
        Caption(CaptionId("a"), FrameRange(0, 30), "Good morning"),
        Caption(CaptionId("b"), FrameRange(30, 60), "Dhaka"),
    )

    @Test
    fun `each caption is translated into each language, models downloaded once`(): Unit = runBlocking {
        val engine = Fake(have = setOf("es"))
        val progress = mutableListOf<Progress>()
        val result = CaptionTranslation(engine).run(captions, "en", listOf("es", "hi", "en", "hi"), wifiOnly = true) { progress += it }
        assertThat(result.texts.keys).containsExactly("es", "hi").inOrder()
        assertThat(result.texts.getValue("hi")).containsExactly(CaptionId("a"), "[en>hi] Good morning", CaptionId("b"), "[en>hi] Dhaka")
        assertThat(result.untranslated).isEqualTo(0)
        // English is built in and Spanish is already here: only Hindi is fetched, on Wi-Fi.
        assertThat(engine.downloads).containsExactly("hi" to true)
        assertThat(progress.first()).isEqualTo(Progress.Downloading("hi", 1, 1))
        assertThat(progress.last()).isEqualTo(Progress.Translating("hi", 2, 2))
    }

    @Test
    fun `the source language's model is fetched too`(): Unit = runBlocking {
        val engine = Fake()
        CaptionTranslation(engine).run(captions, "bn", listOf("en"), wifiOnly = false)
        assertThat(engine.downloads).containsExactly("bn" to false)
    }

    @Test
    fun `a caption the engine can't translate is counted and left out`(): Unit = runBlocking {
        val result = CaptionTranslation(Fake(failText = "Dhaka")).run(captions, "en", listOf("es"), wifiOnly = true)
        assertThat(result.texts.getValue("es").keys).containsExactly(CaptionId("a"))
        assertThat(result.untranslated).isEqualTo(1)
    }

    @Test
    fun `a model that can't be downloaded stops the run and names its language`() {
        val failed = assertThrows(CaptionTranslation.Failed::class.java) {
            runBlocking { CaptionTranslation(Fake(failDownload = "hi")).run(captions, "en", listOf("es", "hi"), wifiOnly = true) }
        }
        assertThat(failed.language).isEqualTo("hi")
    }
}
