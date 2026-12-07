package io.github.benidrissa.lectio.model

import kotlinx.coroutines.flow.StateFlow

data class LlmRequest(
    val system: String? = null,
    val prompt: String,
    val maxOutputTokens: Int = 700,
    val temperature: Float = 0.2f,
)

data class LlmReply(val text: String, val engine: AiEngineKind, val model: String)

enum class LlmFailure { NOT_READY, OUT_OF_MEMORY, NETWORK, UNAUTHORIZED, RATE_LIMITED, OTHER }

class LlmException(val failure: LlmFailure, message: String? = null, cause: Throwable? = null) : Exception(message, cause)

/** A language model, on the phone or in the cloud. The document text only goes to the cloud with explicit agreement. */
interface LlmClient {
    /** Which model would answer now ([AiEngineKind.LOCAL_MODEL] or [AiEngineKind.CLOUD]), or null when none is ready. */
    suspend fun ready(): AiEngineKind?

    /** Throws [LlmException]. */
    suspend fun complete(request: LlmRequest): LlmReply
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
    /** The model on the phone, if one is installed. */
    val installedModel: AiModelInfo? = null,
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
interface AiManager : LlmClient {
    val status: StateFlow<AiStatus>

    /** Models offered for download. */
    val catalog: List<AiModelInfo>

    /** Downloads a model. On mobile data it only starts when [allowMetered] is true. */
    fun downloadModel(id: String, allowMetered: Boolean = false)

    fun cancelDownload()

    /** Installs a `.litertlm` model file picked by the person (a `content://` URI). */
    fun importModel(uri: String)

    suspend fun deleteModel()

    /** Stores the cloud API key (kept encrypted on the phone), or removes it with null. */
    suspend fun setCloudKey(key: String?)

    suspend fun setCloudConsent(consent: Boolean)

    suspend fun setPreference(preference: AiPreference)

    /** Asks the active model one short question. Returns its answer, or a failure. */
    suspend fun selfTest(): Result<LlmReply>

    /** Frees the model's memory when the system runs low. */
    fun trimMemory()
}
