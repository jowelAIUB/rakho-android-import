package app.rakho

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.rakho.domain.export.QualityChoice
import app.rakho.domain.model.Aspect
import app.rakho.domain.render.OutputProfile
import app.rakho.domain.render.Quality
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Issue #69 on a device: what the export sheet offers, asked of the real codecs. Every emulator
 * in CI can make both qualities in every canvas, encoding rotated where its limits are stated for
 * landscape only (issue #47), so nothing may be offered disabled there.
 */
@RunWith(AndroidJUnit4::class)
class QualityChoiceDeviceTest {
    private val graph = ApplicationProvider.getApplicationContext<Context>().graph

    @Test
    fun everyCanvasOffersBothQualities() {
        for (aspect in Aspect.entries) {
            val supported = Quality.entries.associateWith { q ->
                graph.capabilities.check(OutputProfile.of(q, aspect), emptyList()).encoderSupportsProfile
            }
            assertEquals("$aspect: $supported", Quality.entries.associateWith { true }, supported)
            assertEquals(aspect.toString(), Quality.P1080, QualityChoice.of(supported, 1080).second)
        }
    }
}
