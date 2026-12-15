package app.rakho.speech

import app.rakho.domain.layout.CaptionDraft
import app.rakho.domain.layout.CaptionSegmenter
import app.rakho.domain.model.Timeline
import java.io.File
import java.util.Locale

/**
 * Captions from the speech in a video (issue #107): the clips' own sound (as mixed, without
 * music, so word times are timeline times) is rendered to a file, recognised on the phone with
 * word timings, and split into readable captions by [CaptionSegmenter].
 *
 * @param renderSpeech writes the timeline's spoken audio to the given file.
 */
class AutoCaptions(private val engine: SpeechEngine, private val renderSpeech: suspend (Timeline, File) -> Unit) {
    sealed interface Progress {
        data class Downloading(val done: Long, val total: Long?) : Progress
        data object Preparing : Progress
        data class Listening(val heard: String) : Progress
    }

    sealed class Failure(message: String) : Exception(message) {
        /** This phone can't recognise speech in the language. */
        class Unavailable(val locale: Locale) : Failure("speech in $locale unavailable")
        /** No clip has sound, or nothing was recognised. */
        class NoSpeech : Failure("no speech")
    }

    suspend fun run(timeline: Timeline, hasSound: Boolean, locale: Locale, workDir: File, onProgress: (Progress) -> Unit = {}): List<CaptionDraft> {
        if (!hasSound) throw Failure.NoSpeech()
        when (engine.availability(locale)) {
            SpeechAvailability.UNAVAILABLE -> throw Failure.Unavailable(locale)
            SpeechAvailability.DOWNLOADABLE, SpeechAvailability.DOWNLOADING ->
                engine.download(locale) { done, total -> onProgress(Progress.Downloading(done, total)) }
            SpeechAvailability.AVAILABLE -> Unit
        }
        onProgress(Progress.Preparing)
        val audio = File(workDir.apply { mkdirs() }, "speech.m4a")
        try {
            renderSpeech(timeline.copy(music = null), audio)
            val words = engine.transcribe(audio, locale) { onProgress(Progress.Listening(it)) }
            val drafts = CaptionSegmenter.segment(words, timeline.rate, timeline.durationFrames)
            if (drafts.isEmpty()) throw Failure.NoSpeech()
            return drafts
        } finally {
            audio.delete()
        }
    }

    companion object {
        /**
         * Spoken languages offered; each is checked on the phone and only those it can do are
         * shown. Broad on purpose: recognition support differs between phones and updates.
         */
        val CANDIDATES: List<Locale> = listOf(
            "en-US", "en-GB", "en-IN", "es-ES", "es-US", "fr-FR", "de-DE", "it-IT", "pt-BR", "pt-PT", "nl-NL", "sv-SE",
            "da-DK", "nb-NO", "fi-FI", "pl-PL", "cs-CZ", "ro-RO", "hu-HU", "el-GR", "ru-RU", "uk-UA", "tr-TR", "ar-SA",
            "ar-EG", "he-IL", "fa-IR", "hi-IN", "bn-BD", "bn-IN", "ur-PK", "ta-IN", "te-IN", "mr-IN", "gu-IN", "kn-IN",
            "ml-IN", "th-TH", "vi-VN", "id-ID", "ms-MY", "fil-PH", "ja-JP", "ko-KR", "zh-CN", "zh-TW", "sw-KE",
        ).map(Locale::forLanguageTag)

        /** [CANDIDATES] plus every language an offline model exists for (issue #112). */
        fun candidates(offline: List<Locale>): List<Locale> =
            (CANDIDATES + offline.filter { o -> CANDIDATES.none { it.language == o.language } }).distinct()
    }
}
