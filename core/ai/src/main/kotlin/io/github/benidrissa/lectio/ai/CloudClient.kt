package io.github.benidrissa.lectio.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.Timeout
import com.anthropic.errors.AnthropicException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicRetryableException
import com.anthropic.errors.AnthropicServiceException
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
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import io.github.benidrissa.lectio.model.AiEngineKind
import io.github.benidrissa.lectio.model.LlmException
import io.github.benidrissa.lectio.model.LlmFailure
import io.github.benidrissa.lectio.model.LlmReply
import io.github.benidrissa.lectio.model.LlmRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** The cloud model. Exactly this string, with no date suffix. */
internal const val CLOUD_MODEL = "claude-opus-5-5"

/**
 * One request to Claude through Anthropic's official Java SDK (beta Messages endpoint, which carries the refusal fallback).
 *
 * What is deliberately absent, because this model rejects it: `temperature`, `top_p`, `top_k` (the SDK no longer has setters for
 * them), a `thinking` block (thinking is always on and the effort setting is its only control), an assistant prefill and a forced
 * `tool_choice`. This class does not decide whether the cloud may be used: [LectioAi] checks the person's agreement before
 * calling it, and again for each call.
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
        return replyOf(message)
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
            .model(CLOUD_MODEL)
            // Thinking shares this budget with the answer, so it is generous.
            .maxTokens(maxOf(MAX_TOKENS, request.maxOutputTokens).toLong())
            .apply { request.system?.takeIf { it.isNotBlank() }?.let { system(it) } }
            .addUserMessage(request.prompt)
            // The task is short, structured text: the lowest effort is enough, and the cheapest.
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
            // A request the safety classifiers decline is run again, server side, on the model Anthropic recommends.
            .fallbacksDefault()
            .addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
            .build()

    internal fun replyOf(message: BetaMessage): LlmReply {
        // The stop reason comes first: a refusal can come with an empty or partial content.
        val stop = message.stopReason().orElse(null)
        if (stop == BetaStopReason.REFUSAL) {
            throw LlmException(LlmFailure.OTHER, texts.get(R.string.ai_error_cloud_refused))
        }
        val text =
            message.content()
                .mapNotNull { block -> block.text().orElse(null)?.text() }
                .joinToString("")
                .trim()
        if (text.isEmpty()) {
            val problem = if (stop == BetaStopReason.MAX_TOKENS) R.string.ai_error_cloud_truncated else R.string.ai_error_cloud_empty
            throw LlmException(LlmFailure.OTHER, texts.get(problem))
        }
        val served = message.model().asString().ifBlank { CLOUD_MODEL }
        return LlmReply(text = text, engine = AiEngineKind.CLOUD, model = served)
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
            is NotFoundException -> LlmFailure.OTHER to R.string.ai_error_cloud_model_unavailable
            is AnthropicServiceException -> LlmFailure.OTHER to R.string.ai_error_cloud_other
            is AnthropicIoException, is AnthropicRetryableException, is IOException ->
                LlmFailure.NETWORK to R.string.ai_error_cloud_network
            is AnthropicException -> LlmFailure.OTHER to R.string.ai_error_cloud_other
            else -> LlmFailure.OTHER to R.string.ai_error_cloud_other
        }
    return LlmException(failure, texts.get(message), error)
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
