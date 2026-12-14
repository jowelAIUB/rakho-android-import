package app.rakho.domain.export

import app.rakho.domain.render.Quality
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class QualityChoiceTest {
    private val both = mapOf(Quality.P1080 to true, Quality.P720 to true)

    @Test
    fun `options are listed highest first with their support`() {
        val (options, _) = QualityChoice.of(mapOf(Quality.P1080 to false, Quality.P720 to true), 1080)
        assertThat(options).containsExactly(QualityOption(Quality.P1080, false), QualityOption(Quality.P720, true)).inOrder()
    }

    @Test
    fun `full HD clips get 1080p when the phone can make it`() {
        assertThat(QualityChoice.of(both, 1080).second).isEqualTo(Quality.P1080)
        assertThat(QualityChoice.of(both, 2160).second).isEqualTo(Quality.P1080)
    }

    @Test
    fun `720p clips are not upscaled to 1080p`() {
        // The tester's clips include 1280x720: 1080p would only make the file bigger.
        assertThat(QualityChoice.of(both, 720).second).isEqualTo(Quality.P720)
    }

    @Test
    fun `an unsupported quality is never recommended`() {
        assertThat(QualityChoice.of(mapOf(Quality.P1080 to false, Quality.P720 to true), 1080).second).isEqualTo(Quality.P720)
        assertThat(QualityChoice.of(mapOf(Quality.P720 to false, Quality.P1080 to true), 720).second).isEqualTo(Quality.P1080)
    }

    @Test
    fun `small clips get the lowest supported quality`() {
        assertThat(QualityChoice.of(both, 480).second).isEqualTo(Quality.P720)
    }

    @Test
    fun `unknown clip size takes the highest supported quality`() {
        assertThat(QualityChoice.of(both, null).second).isEqualTo(Quality.P1080)
    }

    @Test
    fun `nothing supported, nothing selected`() {
        val (options, pick) = QualityChoice.of(emptyMap(), 1080)
        assertThat(pick).isNull()
        assertThat(options.none { it.supported }).isTrue()
    }

    @Test
    fun `smaller file is offered only where the quality itself works and HEVC does`() {
        val (options, _) = QualityChoice.of(
            mapOf(Quality.P1080 to true, Quality.P720 to false), 1080,
            smaller = mapOf(Quality.P1080 to true, Quality.P720 to true),
        )
        assertThat(options).containsExactly(QualityOption(Quality.P1080, true, true), QualityOption(Quality.P720, false, false)).inOrder()
        assertThat(QualityChoice.of(both, 1080).first.none { it.smallerSupported }).isTrue()
    }
}
