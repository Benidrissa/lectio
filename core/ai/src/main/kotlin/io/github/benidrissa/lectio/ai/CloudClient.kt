package io.github.benidrissa.lectio.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.MultipartField
import com.anthropic.core.RequestOptions
import com.anthropic.core.Timeout
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicRetryableException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.CredentialResolutionException
import com.anthropic.errors.GatewayTimeoutException
import com.anthropic.errors.NoCredentialsException
import com.anthropic.errors.NotFoundException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PaymentRequiredException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.RequestTimeoutException
import com.anthropic.errors.ServiceUnavailableException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaFileImageSource
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaRequestDocumentBlock
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import com.anthropic.models.files.FileUploadParams
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.CloudModel
import io.github.benidrissa.lectio.model.CloudModels
import io.github.benidrissa.lectio.model.LlmDetail
import io.github.benidrissa.lectio.model.LlmEffort
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmImage
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import io.github.benidrissa.lectio.model.LlmRoute
import io.github.benidrissa.lectio.model.LlmUsage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The cloud model. Exactly this string, with no date suffix. */
internal const val CLOUD_MODEL = CloudModels.MAIN

/** The small cloud model, for a request that asks for it ([CloudModel.SMALL]). Exactly this string, with no date suffix. */
internal const val CLOUD_MODEL_SMALL = CloudModels.SMALL

/** The name the service knows the model of [request] by. */
internal fun cloudModelOf(request: LlmRequest): String = if (request.cloudModel == CloudModel.SMALL) CLOUD_MODEL_SMALL else CLOUD_MODEL

/**
 * One request to Claude through Anthropic's official Java SDK (beta Messages endpoint, which carries the refusal fallback).
 *
 * What is deliberately absent, because this model rejects it: `temperature`, `top_p`, `top_k` (the SDK no longer has setters for
 * them), a `thinking` block (thinking is always on and the effort setting is its only control), an assistant prefill and a forced
 * `tool_choice`. This class does not decide whether the cloud may be used: [LectioAi] checks the person's agreement before
 * calling it, and again for each call.
 *
 * The small model takes the same request, less the refusal fallback: the service has none for it, so a request it declines stays
 * declined and is reported as such.
 *
 * [baseUrl] is null for the real service; tests point it at a local server.
 */
internal class ClaudeCloud(
    private val texts: AiTexts,
    private val baseUrl: String? = null,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val timeouts: CloudTimeouts = CloudTimeouts(),
    /** Null keeps the SDK's own (two retries, with back-off, on connection errors, 429 and 5xx). */
    private val maxRetries: Int? = null,
) {
    private var cached: Pair<String, AnthropicClient>? = null

    /** Sends the request and returns the text of the answer. Throws [LlmException] (and nothing else, but cancellation). */
    suspend fun complete(apiKey: String, request: LlmRequest): LlmReply {
        val message =
            try {
                withContext(dispatcher) {
                    val client = clientFor(apiKey)
                        // A request that names its route comes from the translation engine, which has its own back-off and halves a request
                        // that times out: the SDK's silent retries (three read timeouts of 120 s in a row) would only delay that.
                        .let { if (request.route != LlmRoute.PREFERENCE) it.withOptions { options -> options.maxRetries(0) } else it }
                    client.async().beta().messages().create(paramsFor(request)).awaitCancellable()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw mapCloudError(e, texts)
            } catch (e: LinkageError) {
                // A class of the SDK missing at run time: the cloud is out of order, the app is not.
                throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_cloud_other), e)
            }
        return replyOf(message, cloudModelOf(request))
    }

    /**
     * Deposits [file] at the service under [name], as what [type] says it is (a PDF, a picture), to be erased there after
     * [keepSeconds]. Returns the name the service gives the deposit, which a request then carries in place of the file
     * ([LlmRequest.documents], [LlmTurn.images]). Throws [LlmException] (and nothing else, but cancellation).
     */
    suspend fun deposit(apiKey: String, file: File, name: String, keepSeconds: Long, type: String): String =
        files {
            file.inputStream().use { stream ->
                val part = MultipartField.builder<InputStream>().value(stream).filename(name).contentType(type).build()
                val params = FileUploadParams.builder().file(part).expiresInSeconds(keepSeconds).build()
                // Several megabytes over a mobile connection take longer than an answer does.
                val patient = Timeout.builder().connect(timeouts.connect).read(timeouts.read).write(timeouts.write).request(timeouts.deposit).build()
                // The stream stays open until the service has answered: the file is read while it is sent.
                clientFor(apiKey).withOptions { it.maxRetries(0) }.async().files().upload(params, RequestOptions.builder().timeout(patient).build()).awaitCancellable().id()
            }
        }

    /**
     * True when the service holds the deposit [fileId] for this key. A deposit that is gone (erased, expired) or that belongs to
     * another account is not held; anything else that goes wrong throws [LlmException].
     */
    suspend fun holds(apiKey: String, fileId: String): Boolean =
        files {
            try {
                clientFor(apiKey).withOptions { it.maxRetries(0) }.async().files().retrieveMetadata(fileId).awaitCancellable()
                true
            } catch (e: NotFoundException) {
                false
            } catch (e: PermissionDeniedException) {
                false
            } catch (e: BadRequestException) {
                // A name the service does not take for a deposit of its own.
                false
            }
        }

    private suspend fun <T> files(block: suspend () -> T): T =
        try {
            withContext(dispatcher) { block() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw mapCloudError(e, texts)
        } catch (e: LinkageError) {
            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_cloud_other), e)
        }

    /** Lets go of the connection and forgets the key held by the client. */
    @Synchronized
    fun reset() {
        val old = cached?.second
        cached = null
        try {
            old?.close()
        } catch (_: Exception) {
            // Nothing to save: the client is going away.
        }
    }

    @Synchronized
    private fun clientFor(apiKey: String): AnthropicClient {
        cached?.let { (key, client) -> if (key == apiKey) return client }
        reset()
        val client =
            AnthropicOkHttpClient.builder()
                .apiKey(apiKey)
                // Version 3.17 of the SDK sends a key it is given as "Authorization: Bearer", which the API reserves for OAuth tokens.
                // The documented way for an API key is this header; when it is present the SDK adds nothing of its own.
                .putHeader("X-Api-Key", apiKey)
                .apply { baseUrl?.let { baseUrl(it) } }
                .timeout(
                    Timeout.builder()
                        .connect(timeouts.connect)
                        .read(timeouts.read)
                        .write(timeouts.write)
                        .request(timeouts.request)
                        .build(),
                )
                .apply { maxRetries?.let { maxRetries(it) } }
                .build()
        cached = apiKey to client
        return client
    }

    internal fun paramsFor(request: LlmRequest): MessageCreateParams =
        MessageCreateParams.builder()
            .model(cloudModelOf(request))
            // Thinking shares this budget with the answer, so it is generous.
            .maxTokens(maxOf(MAX_TOKENS, request.maxOutputTokens).toLong())
            .apply {
                request.system?.takeIf { it.isNotBlank() }?.let { text ->
                    if (request.cacheSystem) {
                        // The system prompt is the stable prefix: the service keeps it for five minutes and reads it back for a twentieth of the price.
                        val block = BetaTextBlockParam.builder().text(text).cacheControl(BetaCacheControlEphemeral.builder().build()).build()
                        systemOfBetaTextBlockParams(listOf(block))
                    } else {
                        system(text)
                    }
                }
            }
            // A conversation goes as it was held, text only: without the thinking of the earlier answers nothing is tied to an earlier
            // state of the conversation, so the service has nothing to check against.
            .apply {
                // The files go at the head of the first message the person's side sent, where they stay for the whole conversation.
                val carrier = request.history.indexOfFirst { !it.fromModel }
                request.history.forEachIndexed { index, turn ->
                    if (turn.fromModel) {
                        addAssistantMessage(turn.text)
                    } else {
                        // What the model looks at comes before what the person says about it: the files, then the pictures, then the words.
                        val seen = (if (index == carrier) documentBlocks(request) else emptyList()) + imageBlocks(turn.images)
                        if (seen.isEmpty()) addUserMessage(turn.text) else addUserMessageOfContentBlockParams(seen + words(turn.text))
                    }
                }
                // No message of the person before this one: it is the one that carries the files.
                val seen = (if (carrier < 0) documentBlocks(request) else emptyList()) + imageBlocks(request.images)
                if (request.cacheConversation && request.prompt.isNotBlank()) {
                    // The mark goes on the last thing sent: the service keeps everything up to it, and the next message, which
                    // repeats all of this before its own text, reads it back from the cache.
                    val block = BetaTextBlockParam.builder().text(request.prompt).cacheControl(BetaCacheControlEphemeral.builder().build()).build()
                    addUserMessageOfContentBlockParams(seen + BetaContentBlockParam.ofText(block))
                } else if (seen.isNotEmpty()) {
                    addUserMessageOfContentBlockParams(seen + words(request.prompt))
                } else {
                    addUserMessage(request.prompt)
                }
            }
            // Short, structured text: the lowest effort is the default, and the cheapest. A caller that asks for more keeps it the same for
            // requests that share a system prompt, because a change of effort loses the cache.
            .outputConfig(BetaOutputConfig.builder().effort(effortOf(request.effort)).build())
            .apply {
                // A request the safety classifiers decline is run again, server side, on the model Anthropic recommends. The small
                // model has no such fallback: the parameter is left out for it.
                if (request.cloudModel != CloudModel.SMALL) {
                    fallbacksDefault()
                    addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                }
            }
            .build()

    /**
     * The files of [request] as the service wants them: each named by its deposit, never carried. They are the same from the
     * first message of a conversation to the last, so a request that asks for the cache marks the last of them: the service then
     * keeps the system text and the files together, whatever the conversation after them becomes.
     */
    private fun documentBlocks(request: LlmRequest): List<BetaContentBlockParam> =
        request.documents.mapIndexed { index, document ->
            val block =
                BetaRequestDocumentBlock.builder()
                    .fileSource(document.fileId)
                    .apply { document.title.takeIf { it.isNotBlank() }?.let { title(it) } }
                    .apply {
                        if (index == request.documents.lastIndex && (request.cacheSystem || request.cacheConversation)) cacheControl(BetaCacheControlEphemeral.builder().build())
                    }
                    .build()
            BetaContentBlockParam.ofDocument(block)
        }

    /** The pictures of a message, each named by its deposit and never carried. */
    private fun imageBlocks(images: List<LlmImage>): List<BetaContentBlockParam> =
        images.map { BetaContentBlockParam.ofImage(BetaFileImageSource.builder().fileId(it.fileId).build()) }

    /** The text of a message that comes after pictures or files; a message that is only a picture has none, and the service refuses an empty one. */
    private fun words(text: String): List<BetaContentBlockParam> = if (text.isBlank()) emptyList() else listOf(BetaContentBlockParam.ofText(text))

    /** [asked] is the model the request named: what the reply is put down to when the service does not say which model served it. */
    internal fun replyOf(message: BetaMessage, asked: String = CLOUD_MODEL): LlmReply {
        // The stop reason comes first: a refusal can come with an empty or partial content.
        val stop = message.stopReason().orElse(null)
        if (stop == BetaStopReason.REFUSAL) {
            // The service answered and billed the request: its usage goes with the failure.
            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_cloud_refused), detail = LlmDetail.REFUSED, usage = usageOf(message))
        }
        val text =
            message.content()
                .mapNotNull { block -> block.text().orElse(null)?.text() }
                .joinToString("")
                .trim()
        val truncated = stop == BetaStopReason.MAX_TOKENS
        if (text.isEmpty()) {
            val problem = if (truncated) R.string.ai_error_cloud_truncated else R.string.ai_error_cloud_empty
            throw LlmException(LlmFailure.OTHER, texts.get(problem), detail = if (truncated) LlmDetail.TRUNCATED else LlmDetail.EMPTY, usage = usageOf(message))
        }
        val served = message.model().asString().ifBlank { asked }
        return LlmReply(text = text, engine = AiEngineKind.CLOUD, model = served, truncated = truncated, usage = usageOf(message))
    }

    private fun usageOf(message: BetaMessage): LlmUsage {
        val usage = message.usage()
        return LlmUsage(
            inputTokens = usage.inputTokens().toInt(),
            outputTokens = usage.outputTokens().toInt(),
            thinkingTokens = usage.outputTokensDetails().map { it.thinkingTokens().toInt() }.orElse(0),
            cacheReadTokens = usage.cacheReadInputTokens().orElse(0L).toInt(),
            cacheWriteTokens = usage.cacheCreationInputTokens().orElse(0L).toInt(),
        )
    }

    private fun effortOf(effort: LlmEffort?): BetaOutputConfig.Effort =
        when (effort) {
            null, LlmEffort.LOW -> BetaOutputConfig.Effort.LOW
            LlmEffort.MEDIUM -> BetaOutputConfig.Effort.MEDIUM
            LlmEffort.HIGH -> BetaOutputConfig.Effort.HIGH
        }

    private companion object {
        const val MAX_TOKENS = 16_000
    }
}

/** How long to wait. Generous: the model thinks before it answers, and the answer is not streamed. */
internal data class CloudTimeouts(
    val connect: Duration = Duration.ofSeconds(20),
    val read: Duration = Duration.ofSeconds(120),
    val write: Duration = Duration.ofSeconds(60),
    val request: Duration = Duration.ofSeconds(180),
    /** For the deposit of a file, the whole of it: the pages of a chapter over a slow connection. */
    val deposit: Duration = Duration.ofMinutes(10),
)

/**
 * The SDK's typed exceptions, most specific first, as the failures of the contract. The messages are for the person to read.
 * A server that is overloaded or failing (5xx) is [LlmFailure.OTHER] with its own message: only a timeout counts as the network.
 */
internal fun mapCloudError(error: Throwable, texts: AiTexts): LlmException {
    if (error is LlmException) return error
    val (failure, message) =
        when (error) {
            is UnauthorizedException, is PermissionDeniedException ->
                LlmFailure.UNAUTHORIZED to R.string.ai_error_cloud_unauthorized
            is NoCredentialsException, is CredentialResolutionException ->
                LlmFailure.UNAUTHORIZED to R.string.ai_error_cloud_no_key
            is RateLimitException -> LlmFailure.RATE_LIMITED to R.string.ai_error_cloud_rate_limited
            is GatewayTimeoutException, is RequestTimeoutException -> LlmFailure.NETWORK to R.string.ai_error_cloud_network
            is OverloadedException, is ServiceUnavailableException -> LlmFailure.OTHER to R.string.ai_error_cloud_overloaded
            is PaymentRequiredException -> LlmFailure.OTHER to R.string.ai_error_cloud_billing
            // A spent credit balance (or usage limit) is answered 400 invalid_request_error, with the reason in the message.
            is BadRequestException ->
                LlmFailure.OTHER to (if (isSpendLimit(spendText(error))) R.string.ai_error_cloud_billing else R.string.ai_error_cloud_other)
            is NotFoundException -> LlmFailure.OTHER to R.string.ai_error_cloud_model_unavailable
            is AnthropicServiceException -> LlmFailure.OTHER to R.string.ai_error_cloud_other
            is AnthropicIoException, is AnthropicRetryableException, is IOException ->
                LlmFailure.NETWORK to R.string.ai_error_cloud_network
            is AnthropicException -> LlmFailure.OTHER to R.string.ai_error_cloud_other
            else -> LlmFailure.OTHER to R.string.ai_error_cloud_other
        }
    val detail =
        when {
            error is OverloadedException || error is ServiceUnavailableException -> LlmDetail.OVERLOADED
            error is PaymentRequiredException -> LlmDetail.BILLING
            // A 429 is usually a rate limit, but the service also answers it when the account's own spend limit or credit is spent.
            error is RateLimitException && isSpendLimit(spendText(error)) -> LlmDetail.BILLING
            error is BadRequestException && isSpendLimit(spendText(error)) -> LlmDetail.BILLING
            error is GatewayTimeoutException || error is RequestTimeoutException || error.cause is java.net.SocketTimeoutException -> LlmDetail.TIMEOUT
            // Overloaded or failing: any other 5xx too (500, 502...), so that the engine backs off for all of them.
            error is AnthropicServiceException && error.statusCode() >= 500 -> LlmDetail.OVERLOADED
            else -> LlmDetail.NONE
        }
    return LlmException(failure, texts.get(message), error, detail)
}

/** What the service said, whichever way the SDK carries it. */
private fun spendText(error: AnthropicServiceException): String = "${error.apiMessage().orElse("")} ${error.message.orEmpty()}"

private val SPEND_LIMIT_MARKERS = listOf("spend limit", "spending limit", "usage limit", "credit balance", "billing")

/** True when the text of a 429 names the account's spend rather than the pace of the requests. */
internal fun isSpendLimit(message: String?): Boolean {
    val text = message?.lowercase() ?: return false
    return SPEND_LIMIT_MARKERS.any { it in text }
}

/** Waits for the future without blocking a thread, and abandons it when the coroutine is cancelled. */
private suspend fun <T> CompletableFuture<T>.awaitCancellable(): T =
    suspendCancellableCoroutine { continuation ->
        whenComplete { value, error ->
            val cause = error?.cause
            when {
                error == null -> continuation.resume(value)
                error is CompletionException && cause != null -> continuation.resumeWithException(cause)
                else -> continuation.resumeWithException(error)
            }
        }
        continuation.invokeOnCancellation { cancel(true) }
    }
