package app.rakho.translate

import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** On-device translation (issue #106). Languages are ML Kit's tags: "en", "es", "zh", "bn"... */
interface TranslationEngine {
    /** Every language this engine translates to and from. */
    val languages: List<String>

    /** Languages whose model is already on the phone. */
    suspend fun downloaded(): Set<String>

    /** Fetches [language]'s model once; afterwards translation works offline. */
    suspend fun download(language: String, wifiOnly: Boolean)

    suspend fun translate(text: String, from: String, to: String): String

    suspend fun delete(language: String)
}

/**
 * Google ML Kit Translation: the models behind Google Translate's offline mode, about 59
 * languages, each roughly 30 MB downloaded once. English is built in. Nothing is sent to a
 * server to translate; only model downloads use the network.
 */
class MlKitTranslationEngine : TranslationEngine {
    private val models = RemoteModelManager.getInstance()

    override val languages: List<String> = TranslateLanguage.getAllLanguages().sorted()

    override suspend fun downloaded(): Set<String> =
        models.getDownloadedModels(TranslateRemoteModel::class.java).await().map { it.language }.toSet()

    override suspend fun download(language: String, wifiOnly: Boolean) {
        val conditions = DownloadConditions.Builder().apply { if (wifiOnly) requireWifi() }.build()
        models.download(TranslateRemoteModel.Builder(language).build(), conditions).await()
    }

    override suspend fun translate(text: String, from: String, to: String): String {
        val client = Translation.getClient(TranslatorOptions.Builder().setSourceLanguage(from).setTargetLanguage(to).build())
        return try { client.translate(text).await() } finally { client.close() }
    }

    override suspend fun delete(language: String) {
        models.deleteDownloadedModel(TranslateRemoteModel.Builder(language).build()).await()
    }
}

/** A Play services Task as a suspending call; cancelling the caller stops waiting. */
internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resumeWithException(it) }
    addOnCanceledListener { cont.cancel() }
}
