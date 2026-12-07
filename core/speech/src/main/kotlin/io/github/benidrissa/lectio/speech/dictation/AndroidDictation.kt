package io.github.benidrissa.lectio.speech.dictation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import io.github.benidrissa.lectio.model.Dictation
import io.github.benidrissa.lectio.model.DictationEvent
import io.github.benidrissa.lectio.speech.embedded.NetworkMonitor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn

/** What the recogniser's error codes mean for the recall screen. Pure, so that it is tested without a phone. */
internal object DictationErrors {
    // Constants of android.speech.SpeechRecognizer, copied because the newer ones do not exist before Android 12 and 13.
    const val NETWORK_TIMEOUT = 1
    const val NETWORK = 2
    const val SERVER = 4
    const val SPEECH_TIMEOUT = 6
    const val NO_MATCH = 7
    const val LANGUAGE_NOT_SUPPORTED = 12
    const val LANGUAGE_UNAVAILABLE = 13

    /**
     * The event for an error. [offlineMissing] is set when the phone has no offline speech pack for the language: the recogniser
     * says so itself (codes 12 and 13), or it needed the network and there is none. When the person said something and then fell
     * silent, what was heard is returned as the final text.
     */
    fun eventFor(code: Int, online: Boolean, lastPartial: String): DictationEvent =
        when (code) {
            LANGUAGE_NOT_SUPPORTED, LANGUAGE_UNAVAILABLE -> DictationEvent.Failed(offlineMissing = true)
            NETWORK_TIMEOUT, NETWORK, SERVER -> DictationEvent.Failed(offlineMissing = !online)
            SPEECH_TIMEOUT, NO_MATCH -> if (lastPartial.isNotBlank()) DictationEvent.Final(lastPartial) else DictationEvent.Failed(offlineMissing = false)
            else -> DictationEvent.Failed(offlineMissing = false)
        }

    private val tags = mapOf("fr" to "fr-FR", "en" to "en-US", "es" to "es-ES", "de" to "de-DE", "it" to "it-IT", "pt" to "pt-PT", "nl" to "nl-NL")

    /** The language tag the recogniser expects: "fr" becomes "fr-FR". */
    fun languageTag(language: String): String = tags[language.lowercase()] ?: language
}

/**
 * Speech to text with Android's `SpeechRecognizer`, on the device when the phone allows it (design: "la reconnaissance vocale
 * fonctionne hors ligne"): from Android 12 the on-device recogniser if there is one, otherwise the default one asked to prefer
 * offline recognition. Every recogniser call is made on the main thread; cancelling the flow stops listening and destroys it.
 */
internal class AndroidDictation(private val context: Context, private val network: NetworkMonitor) : Dictation {
    override val available: Boolean
        get() = SpeechRecognizer.isRecognitionAvailable(context)

    override fun listen(language: String): Flow<DictationEvent> =
        callbackFlow {
            val recognizer = createRecognizer()
            if (recognizer == null) {
                trySend(DictationEvent.Failed(offlineMissing = false))
                close()
                awaitClose { }
                return@callbackFlow
            }
            var lastPartial = ""
            recognizer.setRecognitionListener(
                object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit

                    override fun onBeginningOfSpeech() = Unit

                    override fun onRmsChanged(rmsdB: Float) = Unit

                    override fun onBufferReceived(buffer: ByteArray?) = Unit

                    override fun onEndOfSpeech() = Unit

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        val text = best(partialResults)
                        if (text.isNotBlank()) {
                            lastPartial = text
                            trySend(DictationEvent.Partial(text))
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val text = best(results).ifBlank { lastPartial }
                        trySend(if (text.isBlank()) DictationEvent.Failed(offlineMissing = false) else DictationEvent.Final(text))
                        close()
                    }

                    override fun onError(error: Int) {
                        trySend(DictationErrors.eventFor(error, network.isOnline(), lastPartial))
                        close()
                    }
                },
            )
            try {
                recognizer.startListening(intentFor(language))
            } catch (_: RuntimeException) {
                trySend(DictationEvent.Failed(offlineMissing = false))
                close()
            }
            awaitClose {
                runCatching { recognizer.cancel() }
                runCatching { recognizer.destroy() }
            }
        }.flowOn(Dispatchers.Main.immediate)

    private fun createRecognizer(): SpeechRecognizer? =
        try {
            // isOnDeviceRecognitionAvailable exists from Android 13 only (createOnDeviceSpeechRecognizer from 12): asking it on Android
            // 12 would throw NoSuchMethodError, which is not a RuntimeException.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            } else if (SpeechRecognizer.isRecognitionAvailable(context)) {
                SpeechRecognizer.createSpeechRecognizer(context)
            } else {
                null
            }
        } catch (_: RuntimeException) {
            null
        } catch (_: LinkageError) {
            null
        }

    private fun intentFor(language: String): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, DictationErrors.languageTag(language))
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // Offline first: the recall and the guesses are private, and must work without a connection.
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }

    private fun best(bundle: Bundle?): String =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()
}
