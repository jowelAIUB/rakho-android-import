package app.rakho.domain.export

import app.rakho.domain.render.Quality

/**
 * One export quality as the export sheet offers it.
 *
 * @param smallerSupported whether this phone can also make it as a smaller HEVC file (issue #87).
 */
data class QualityOption(val quality: Quality, val supported: Boolean, val smallerSupported: Boolean = false)

/**
 * Which qualities the export sheet offers, and which it selects first (issue #69). A quality
 * the phone's encoder can't make is shown disabled rather than failing after the export starts.
 */
object QualityChoice {
    /**
     * @param supported whether this phone can encode each quality, for this project's canvas.
     * @param smaller whether this phone can encode each quality as HEVC (issue #87).
     * @param sourceShortEdge the largest short edge among the project's video clips, or null if
     *   unknown. Exporting above it only enlarges the file, so it caps the recommendation.
     * @return the options, highest quality first, and the one to select (null if none works).
     */
    fun of(supported: Map<Quality, Boolean>, sourceShortEdge: Int?, smaller: Map<Quality, Boolean> = emptyMap()): Pair<List<QualityOption>, Quality?> {
        val options = Quality.entries.sortedByDescending { it.shortEdge }.map {
            val ok = supported[it] == true
            QualityOption(it, ok, ok && smaller[it] == true)
        }
        val usable = options.filter { it.supported }.map { it.quality }
        val pick = when {
            usable.isEmpty() -> null
            sourceShortEdge == null -> usable.first()
            else -> usable.firstOrNull { it.shortEdge <= sourceShortEdge } ?: usable.last()
        }
        return options to pick
    }
}
