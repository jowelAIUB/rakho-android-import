package app.rakho

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId
import app.rakho.domain.time.FrameRange
import app.rakho.translate.CaptionTranslation
import app.rakho.translate.MlKitTranslationEngine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #106 with the real Google ML Kit on a device: the Spanish model downloads (once, about
 * 30 MB), captions translate on the phone, and the model can be deleted again. The emulator's
 * network isn't Wi-Fi, so the download allows any network.
 */
@RunWith(AndroidJUnit4::class)
class MlKitTranslationDeviceTest {
    @Test
    fun translatesCaptionsEnglishToSpanishOnTheDevice() {
        runBlocking {
            val engine = MlKitTranslationEngine()
            assertTrue("ML Kit should offer Spanish and Bengali", engine.languages.containsAll(listOf("es", "bn", "hi", "en")))
            val captions = listOf(
                Caption(CaptionId("a"), FrameRange(0, 30), "Good morning"),
                Caption(CaptionId("b"), FrameRange(30, 60), "Thank you very much"),
            )
            val result = withTimeout(5 * 60_000L) { CaptionTranslation(engine).run(captions, "en", listOf("es"), wifiOnly = false) }
            assertEquals(0, result.untranslated)
            val es = result.texts.getValue("es")
            assertTrue("got ${es[CaptionId("a")]}", es.getValue(CaptionId("a")).contains("buen", ignoreCase = true))
            assertTrue("got ${es[CaptionId("b")]}", es.getValue(CaptionId("b")).contains("gracias", ignoreCase = true))
            assertTrue("es" in engine.downloaded())
            engine.delete("es")
            assertTrue("es" !in engine.downloaded())
        }
    }
}
