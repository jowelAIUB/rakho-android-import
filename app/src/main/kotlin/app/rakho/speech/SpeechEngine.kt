package app.rakho.speech

import app.rakho.domain.layout.TimedWord
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.genai.speechrecognition.speechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.speechRecognizerRequest
import kotlinx.coroutines.flow.takeWhile
import java.io.File
import java.util.Locale

/** Whether this phone can turn speech in a language into text (issue #107). */
enum class SpeechAvailability { UNAVAILABLE, DOWNLOADABLE, DOWNLOADING, AVAILABLE }

/** On-device speech recognition with word timings (issue #107). */
interface SpeechEngine {
    suspend fun availability(locale: Locale): SpeechAvailability

    /** Fetches the language's model; [onProgress] gets bytes done and the total when known. */
    suspend fun download(locale: Locale, onProgress: (done: Long, total: Long?) -> Unit)

    /** The words spoken in [audio], each with when it starts; [onHeard] gets text as it is recognised. */
    suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit): List<TimedWord>
}

/**
 * Google ML Kit Speech Recognition (beta): on the phone, with word timings. The Advanced mode
 * (Gemini on recent phones) is asked for and the Basic mode is used where it isn't there.
 * Which languages work depends on the phone; models are managed by the system.
 */
class MlKitSpeechEngine : SpeechEngine {
    private fun client(locale: Locale) = SpeechRecognition.getClient(speechRecognizerOptions {
        this.locale = locale
        preferredMode = SpeechRecognizerOptions.Mode.MODE_ADVANCED
    })

    override suspend fun availability(locale: Locale): SpeechAvailability = client(locale).use { c ->
        when (c.checkStatus()) {
            FeatureStatus.AVAILABLE -> SpeechAvailability.AVAILABLE
            FeatureStatus.DOWNLOADABLE -> SpeechAvailability.DOWNLOADABLE
            FeatureStatus.DOWNLOADING -> SpeechAvailability.DOWNLOADING
            else -> SpeechAvailability.UNAVAILABLE
        }
    }

    override suspend fun download(locale: Locale, onProgress: (Long, Long?) -> Unit) = client(locale).use { c ->
        var total: Long? = null
        c.download().takeWhile { it !is DownloadStatus.DownloadCompleted }.collect { s ->
            when (s) {
                is DownloadStatus.DownloadStarted -> { total = s.bytesToDownload; onProgress(0, total) }
                is DownloadStatus.DownloadProgress -> onProgress(s.totalBytesDownloaded, total)
                is DownloadStatus.DownloadFailed -> throw s.e
                else -> Unit
            }
        }
    }

    override suspend fun transcribe(audio: File, locale: Locale, onHeard: (String) -> Unit): List<TimedWord> = client(locale).use { c ->
        AudioSource.fromFile(audio).use { source ->
            val words = mutableListOf<TimedWord>()
            c.startRecognition(speechRecognizerRequest {
                audioSource = source
                recognitionOptions { enableWordTiming = true }
            }).takeWhile { it !is SpeechRecognizerResponse.CompletedResponse }.collect { r ->
                when (r) {
                    is SpeechRecognizerResponse.PartialTextResponse -> onHeard(r.text)
                    is SpeechRecognizerResponse.FinalTextResponse -> {
                        onHeard(r.text)
                        words += r.wordTimings.map { TimedWord(it.text, it.timestampMs) }
                    }
                    is SpeechRecognizerResponse.ErrorResponse -> throw r.e
                    else -> Unit
                }
            }
            words
        }
    }
}
