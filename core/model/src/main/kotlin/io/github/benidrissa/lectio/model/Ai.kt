package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File

/** Which model may answer one request. */
enum class LlmRoute {
    /** What the person chose in the settings ([AiPreference]), as [LlmClient.ready] describes it. What every request gets unless it says otherwise. */
    PREFERENCE,

    /** The cloud model, whatever the general preference is, and only with the person's key and agreement. Never falls back on the phone's model. */
    CLOUD,

    /** The model on the phone, and nothing else: no network is used. */
    LOCAL,
}

/** How much the cloud model thinks before it answers: more is slower and dearer. The model on the phone ignores it. */
enum class LlmEffort { LOW, MEDIUM, HIGH }

/** Which model of the cloud answers. The model on the phone ignores it. */
@Serializable
enum class CloudModel {
    /** The model the app asks for: the most able of the two, and the dearest. What every request gets unless it says otherwise. */
    MAIN,

    /**
     * A small and fast model, many times cheaper. Only for a simple task (choosing among sentences that are given), and only where the
     * person chose it: the app never moves a request to it by itself.
     */
    SMALL,
}

/** What a call used, as the service reports it. Thinking tokens are part of [outputTokens]. */
data class LlmUsage(
    val inputTokens: Int,
    val outputTokens: Int,
    val thinkingTokens: Int = 0,
    val cacheReadTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
)

/** The cause behind a failure when the caller can do something about it. Callers that do not care read [LlmFailure] only. */
enum class LlmDetail {
    NONE,

    /** The model declined to answer (its safety classifiers), also on the fallback model. Asking again with less text may pass. */
    REFUSED,

    /** The answer was cut at the output limit and nothing usable came before the cut. */
    TRUNCATED,

    /** The model answered with no text. */
    EMPTY,

    /** The service is overloaded or failing (5xx, 529): worth waiting for. */
    OVERLOADED,

    /** The account has a billing problem: asking again is pointless until the person fixes it. */
    BILLING,

    /** The request does not fit the model's working memory (the model on the phone). */
    TOO_LONG,

    /** The model did not answer in time: the network or the service is slow. Waiting and asking again is the usual cure. */
    TIMEOUT,
}

/**
 * One earlier message of a conversation: what the person wrote, or what the model answered ([fromModel]). A message of the
 * person can come with pictures ([images]), which the cloud model sees before its text.
 */
data class LlmTurn(val fromModel: Boolean, val text: String, val images: List<LlmImage> = emptyList())

/** A picture the cloud service already holds (see [CloudFiles]), for the model to look at with a message of the person. */
data class LlmImage(val fileId: String)

/**
 * A file the cloud service already holds (see [CloudFiles]), for the model to read with a conversation: a PDF, whose pages it
 * sees as they are printed, figures and formulas included.
 */
data class LlmDocument(val fileId: String, val title: String = "")

data class LlmRequest(
    val system: String? = null,
    val prompt: String,
    val maxOutputTokens: Int = 700,
    val temperature: Float = 0.2f,
    /** Who may answer. The default follows the person's general choice. */
    val route: LlmRoute = LlmRoute.PREFERENCE,
    /** Cloud only. Null keeps the module's default (the lowest). Keep it the same for requests that share a [system], or the cache is lost. */
    val effort: LlmEffort? = null,
    /** Cloud only: ask the service to keep [system] in its cache for a few minutes, which makes the next requests with the same text cheaper. */
    val cacheSystem: Boolean = false,
    /**
     * For a conversation: the messages before [prompt], oldest first, the person's and the model's taking turns, the person's first.
     * Empty for a single question. The cloud model receives them as messages; the model on the phone as one text before [prompt].
     * Add to the end only: a conversation whose earlier messages change loses the cache.
     */
    val history: List<LlmTurn> = emptyList(),
    /** Cloud only: which of the cloud's models answers. */
    val cloudModel: CloudModel = CloudModel.MAIN,
    /**
     * Cloud only, for a long conversation: ask the service to keep the whole conversation up to [prompt] in its cache as well, so
     * that the next message pays the earlier ones at the cache's price. Worth it only when [history] is sent again unchanged.
     */
    val cacheConversation: Boolean = false,
    /**
     * Cloud only: files the model reads at the head of the conversation, before its first message. The same for every message
     * of a conversation, or the cache is lost. The model on the phone cannot read them: a request that carries any is never
     * answered by it.
     */
    val documents: List<LlmDocument> = emptyList(),
    /**
     * Cloud only: pictures that come with [prompt], the message being sent. Those of earlier messages are in [history]. The
     * model on the phone cannot see them: a request that carries any, here or in its history, is never answered by it.
     */
    val images: List<LlmImage> = emptyList(),
)

data class LlmReply(
    val text: String,
    val engine: AiEngineKind,
    val model: String,
    /** True when the answer was cut at the output limit: [text] is what came before the cut. */
    val truncated: Boolean = false,
    /** Null when the model on the phone answered, or the service did not say. */
    val usage: LlmUsage? = null,
)

enum class LlmFailure { NOT_READY, OUT_OF_MEMORY, NETWORK, UNAUTHORIZED, RATE_LIMITED, OTHER }

class LlmException(
    val failure: LlmFailure,
    message: String? = null,
    cause: Throwable? = null,
    val detail: LlmDetail = LlmDetail.NONE,
    /** What the request used when the service did answer, and so billed it: a refusal, an answer cut short, an empty answer. */
    val usage: LlmUsage? = null,
) : Exception(message, cause)

/** A language model, on the phone or in the cloud. The document text only goes to the cloud with explicit agreement. */
interface LlmClient {
    /** Which model would answer now ([AiEngineKind.LOCAL_MODEL] or [AiEngineKind.CLOUD]), or null when none is ready. */
    suspend fun ready(): AiEngineKind?

    /**
     * Which model would answer a request sent with [route]. The default asks [ready] and keeps the answer only if it is the model the
     * route names, which is right for any client that does not know routes (a test double, say).
     */
    suspend fun ready(route: LlmRoute): AiEngineKind? {
        val engine = ready()
        return when (route) {
            LlmRoute.PREFERENCE -> engine
            LlmRoute.CLOUD -> engine.takeIf { it == AiEngineKind.CLOUD }
            LlmRoute.LOCAL -> engine.takeIf { it == AiEngineKind.LOCAL_MODEL }
        }
    }

    /** Throws [LlmException]. */
    suspend fun complete(request: LlmRequest): LlmReply
}

/**
 * Files kept at the cloud service, so that a request names them instead of carrying them: the pages of a chapter are sent once,
 * and every message of the conversation refers to them, from this phone or from another one that uses the same key. Only with
 * the person's key and agreement, as for any request to the cloud.
 */
interface CloudFiles {
    /**
     * Deposits [file] under [name], as what [type] says it is (a PDF, a JPEG picture); the service erases it by itself after
     * [keepDays] days. Returns the name the service gives the deposit. Throws [LlmException].
     */
    suspend fun deposit(file: File, name: String, keepDays: Int, type: String = PDF): String = throw LlmException(LlmFailure.NOT_READY)

    /**
     * True when the service still holds [fileId] for the person's key. False when it is gone: erased, expired, or deposited with
     * another key. Throws [LlmException] when the service cannot be asked.
     */
    suspend fun holds(fileId: String): Boolean = false

    companion object {
        const val PDF = "application/pdf"
        const val JPEG = "image/jpeg"
    }
}

/** An open model that can be downloaded to run on the phone. */
data class AiModelInfo(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val license: String,
    /** What to know before downloading, in French. */
    val note: String,
    /** RAM the phone should have, in GB. */
    val minRamGb: Int,
)

enum class AiPreference {
    /** On the phone if a model is installed, else the cloud if agreed, else the built-in rules. */
    AUTO,
    RULES_ONLY,
    LOCAL_ONLY,
    CLOUD,
}

data class AiStatus(
    /** False when this phone cannot run a model on the device (32-bit, or too little memory). */
    val localSupported: Boolean = false,
    /** The model on the phone that answers: the one the person chose among [installedModels], or null when none is installed. */
    val installedModel: AiModelInfo? = null,
    /** Every model kept on the phone, in the order of the catalogue, a file picked by the person last. */
    val installedModels: List<AiModelInfo> = emptyList(),
    /** 0..1 while a model downloads or is copied, else null. */
    val downloadProgress: Float? = null,
    val downloadingModelId: String? = null,
    /** True when a cloud API key is stored. */
    val cloudKeySet: Boolean = false,
    /** True when the person agreed to send document text to the cloud. */
    val cloudConsent: Boolean = false,
    val cloudModel: String = "",
    val preference: AiPreference = AiPreference.AUTO,
    /** True while a model is answering. */
    val busy: Boolean = false,
    /** The last problem, in French, or null. */
    val lastError: String? = null,
)

/** The on-device model, the optional cloud model, and the choice between them. Implemented in `:core:ai`. */
interface AiManager : LlmClient, CloudFiles {
    val status: StateFlow<AiStatus>

    /** Models offered for download. */
    val catalog: List<AiModelInfo>

    /** Downloads a model. On mobile data it only starts when [allowMetered] is true. */
    fun downloadModel(id: String, allowMetered: Boolean = false)

    fun cancelDownload()

    /** Installs a `.litertlm` model file picked by the person (a `content://` URI). */
    fun importModel(uri: String)

    /** Makes an installed model the one that answers. Nothing happens when [id] is not installed. */
    suspend fun selectModel(id: String)

    /** Removes an installed model from the phone: the one named, or the one that answers when [id] is null. */
    suspend fun deleteModel(id: String? = null)

    /** Stores the cloud API key (kept encrypted on the phone), or removes it with null. */
    suspend fun setCloudKey(key: String?)

    suspend fun setCloudConsent(consent: Boolean)

    suspend fun setPreference(preference: AiPreference)

    /** Asks the active model one short question. Returns its answer, or a failure. */
    suspend fun selfTest(): Result<LlmReply>

    /** Frees the model's memory when the system runs low. */
    fun trimMemory()
}
