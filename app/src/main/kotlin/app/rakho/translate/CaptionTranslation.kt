package app.rakho.translate

import app.rakho.domain.model.Caption
import app.rakho.domain.model.CaptionId

/**
 * Translates every caption's original text into each chosen language (issue #106), one model
 * download and one caption at a time, reporting progress. A caption the engine can't translate
 * keeps its original text in that language and is counted; a model that can't be downloaded
 * stops the run with [Failed], since nothing in that language could be translated.
 */
class CaptionTranslation(private val engine: TranslationEngine) {
    sealed interface Progress {
        data class Downloading(val language: String, val index: Int, val count: Int) : Progress
        data class Translating(val language: String, val done: Int, val total: Int) : Progress
    }

    class Failed(val language: String, cause: Throwable) : Exception("model for $language: ${cause.javaClass.simpleName}", cause)

    data class Result(val texts: Map<String, Map<CaptionId, String>>, val untranslated: Int)

    suspend fun run(captions: List<Caption>, from: String, targets: List<String>, wifiOnly: Boolean, onProgress: (Progress) -> Unit = {}): Result {
        val languages = targets.filter { it != from }.distinct()
        val have = engine.downloaded()
        val needed = (languages + from).distinct().filter { it !in have && it != ENGLISH }
        needed.forEachIndexed { i, language ->
            onProgress(Progress.Downloading(language, i + 1, needed.size))
            try { engine.download(language, wifiOnly) } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                throw Failed(language, e)
            }
        }
        var untranslated = 0
        val texts = languages.associateWith { language ->
            val out = LinkedHashMap<CaptionId, String>()
            captions.forEachIndexed { i, c ->
                onProgress(Progress.Translating(language, i, captions.size))
                try {
                    out[c.id] = engine.translate(c.text, from, language)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    untranslated++
                }
            }
            onProgress(Progress.Translating(language, captions.size, captions.size))
            out
        }
        return Result(texts, untranslated)
    }

    private companion object {
        /** Built into ML Kit: never downloaded. */
        const val ENGLISH = "en"
    }
}
