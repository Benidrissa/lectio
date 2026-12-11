package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncProblem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The Google client the app presents itself as: an OAuth client of the kind « Desktop app », created in a Google Cloud project.
 * For an installed app its "secret" protects nothing (Google says so itself): it only names the app.
 */
internal data class GoogleClient(val id: String, val secret: String)

/** What the app keeps between the page it sends the browser to and the answer the browser brings back. */
internal class SignInRequest(
    /** Google's page, with all it has to know in its address. */
    val url: String,
    /** Where Google's page sends the browser back: said again, word for word, when the code is exchanged. */
    val redirectUri: String,
    /** Comes back with the answer. An answer without it was not asked for by this app. */
    val state: String,
    /** The kept half of the proof that whoever exchanges the code is whoever asked for it (PKCE, RFC 7636). */
    val verifier: String,
)

/** What Google gives once the person has agreed: the access for now, and the authorisation that renews it. */
internal class Granted(val accessToken: String, val expiresInSeconds: Long, val refreshToken: String?)

internal class AccessToken(val token: String, val expiresInSeconds: Long)

internal class AuthException(val problem: SyncProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Google's sign-in for an installed app, over plain HTTPS (OAuth 2.0 "authorization code" with PKCE, RFC 8252).
 *
 * The person answers on Google's own page, in the phone's browser: the app never sees their password. The page sends the browser
 * back to an address on the phone itself ([LoopbackDoor]) with a code, and the code is exchanged here for the access. No Google
 * library is linked: Google Play Services is not free software (see docs/decisions.md, 6 and 28).
 */
internal class GoogleAuth(
    private val http: Call.Factory,
    private val authorisationUrl: String = "https://accounts.google.com/o/oauth2/v2/auth",
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
    private val random: SecureRandom = SecureRandom(),
) {
    private class Answer(val code: Int, val json: JsonObject)

    /**
     * The page to open in the browser for this linking. [email] is what the person typed as their Google address, if anything:
     * the page then opens on that account instead of asking which one. Nothing is sent by this call.
     */
    fun request(client: GoogleClient, redirectUri: String, email: String?): SignInRequest {
        val state = randomText(STATE_BYTES)
        val verifier = randomText(VERIFIER_BYTES)
        val challenge = base64Url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val url =
            authorisationUrl.toHttpUrl().newBuilder()
                .addQueryParameter("client_id", client.id)
                .addQueryParameter("redirect_uri", redirectUri)
                .addQueryParameter("response_type", "code")
                .addQueryParameter("scope", SCOPE)
                .addQueryParameter("code_challenge", challenge)
                .addQueryParameter("code_challenge_method", "S256")
                .addQueryParameter("state", state)
                // An authorisation that lasts, and the question put again each time: a device linked a second time gets its own.
                .addQueryParameter("access_type", "offline")
                .addQueryParameter("prompt", "consent")
                .apply { if (!email.isNullOrBlank()) addQueryParameter("login_hint", email.trim()) }
                .build()
        return SignInRequest(url.toString(), redirectUri, state, verifier)
    }

    /** Exchanges the code the browser brought back for the access. The code is good once, and for a few minutes. */
    suspend fun exchange(client: GoogleClient, request: SignInRequest, code: String): Granted {
        val answer =
            post(
                tokenUrl,
                "client_id" to client.id,
                "client_secret" to client.secret,
                "code" to code,
                "code_verifier" to request.verifier,
                "grant_type" to "authorization_code",
                "redirect_uri" to request.redirectUri,
            )
        if (answer.code in 200..299) {
            val token = answer.json.text("access_token") ?: throw AuthException(SyncProblem.FAILED, "Google sent no token")
            // Google's page lets the person agree without ticking the access to Drive: what they gave then is of no use here.
            val scopes = answer.json.text("scope")
            if (scopes != null && SCOPE !in scopes.split(' ')) throw AuthException(SyncProblem.DENIED, "The access to Drive was not given")
            return Granted(token, answer.json.long("expires_in") ?: 3600, answer.json.text("refresh_token"))
        }
        // Google does not take the code (too old, already used): linking has to start again. refusal() says so as a plain failure.
        throw refusal(answer)
    }

    /** A new access token from the saved authorisation. [SyncProblem.SIGNED_OUT] when Google no longer accepts it. */
    suspend fun refresh(client: GoogleClient, refreshToken: String): AccessToken {
        val answer =
            post(
                tokenUrl,
                "client_id" to client.id,
                "client_secret" to client.secret,
                "refresh_token" to refreshToken,
                "grant_type" to "refresh_token",
            )
        if (answer.code in 200..299) {
            val token = answer.json.text("access_token") ?: throw AuthException(SyncProblem.FAILED, "Google sent no token")
            return AccessToken(token, answer.json.long("expires_in") ?: 3600)
        }
        if (answer.json.text("error") == "invalid_grant") throw AuthException(SyncProblem.SIGNED_OUT, "Google no longer accepts the saved authorisation")
        throw refusal(answer)
    }

    private fun refusal(answer: Answer): AuthException {
        val error = answer.json.text("error")
        val problem =
            when {
                error == "invalid_client" || error == "unauthorized_client" || error == "invalid_scope" || error == "redirect_uri_mismatch" -> SyncProblem.BAD_CLIENT
                answer.code >= 500 || answer.code == 429 -> SyncProblem.OFFLINE
                else -> SyncProblem.FAILED
            }
        return AuthException(problem, "Google answered ${answer.code}${error?.let { " ($it)" }.orEmpty()}")
    }

    private suspend fun post(url: String, vararg fields: Pair<String, String>): Answer {
        val form = FormBody.Builder().apply { fields.forEach { (name, value) -> add(name, value) } }.build()
        val request = Request.Builder().url(url).post(form).build()
        return try {
            http.call(request) { response ->
                val json =
                    try {
                        SyncJson.parseToJsonElement(response.body.string()) as? JsonObject
                    } catch (_: IOException) {
                        throw AuthException(SyncProblem.OFFLINE, "Google's answer was cut short")
                    } catch (_: Exception) {
                        null
                    }
                Answer(response.code, json ?: JsonObject(emptyMap()))
            }
        } catch (e: AuthException) {
            throw e
        } catch (e: IOException) {
            throw AuthException(SyncProblem.OFFLINE, "Google could not be reached", e)
        }
    }

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }

    private fun JsonObject.long(key: String): Long? = (get(key) as? JsonPrimitive)?.content?.toLongOrNull()

    private fun randomText(bytes: Int): String = base64Url(ByteArray(bytes).also { random.nextBytes(it) })

    private fun base64Url(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    companion object {
        /** The only permission asked for: the files the app itself created. Nothing else of the person's Drive can be read. */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"

        // 128 bits that nobody can guess; and a verifier of 64 characters (the rule allows 43 to 128).
        private const val STATE_BYTES = 16
        private const val VERIFIER_BYTES = 48
    }
}

/**
 * The linked account's access token, renewed from the saved authorisation when it is about to expire or was refused.
 */
internal class GoogleSession(
    private val auth: GoogleAuth,
    private val secrets: SyncSecrets,
    private val clock: () -> Long,
) : TokenSource {
    private val lock = Mutex()
    private var access: String? = null
    private var expiresAt = 0L

    override suspend fun token(refresh: Boolean): String =
        lock.withLock {
            val current = access
            if (!refresh && current != null && clock() < expiresAt - MARGIN_MS) return current
            val saved =
                try {
                    secrets.load()
                } catch (e: SecretStorageException) {
                    // The phone's key storage is busy or locked: the authorisation is still there, it cannot be read this time.
                    throw RemoteException(RemoteFailure.FAILED, "The saved authorisation cannot be read just now", e)
                }
            val client = saved?.client
            val refreshToken = saved?.refreshToken
            if (client == null || refreshToken == null) throw RemoteException(RemoteFailure.AUTH, "No Google account is linked")
            val renewed =
                try {
                    auth.refresh(client, refreshToken)
                } catch (e: AuthException) {
                    when (e.problem) {
                        // The authorisation was withdrawn or has expired, or the Google client itself is gone: only a new linking helps.
                        SyncProblem.SIGNED_OUT, SyncProblem.BAD_CLIENT -> {
                            secrets.forgetAuthorisation()
                            forgetLocked()
                            throw RemoteException(RemoteFailure.AUTH, e.message.orEmpty(), e)
                        }
                        SyncProblem.OFFLINE -> throw RemoteException(RemoteFailure.OFFLINE, e.message.orEmpty(), e)
                        else -> throw RemoteException(RemoteFailure.FAILED, e.message.orEmpty(), e)
                    }
                }
            access = renewed.token
            expiresAt = clock() + renewed.expiresInSeconds * 1000
            renewed.token
        }

    /** Takes the token Google gave at the end of a linking, so that the first requests do not ask for another. */
    suspend fun adopt(granted: Granted) =
        lock.withLock {
            access = granted.accessToken
            expiresAt = clock() + granted.expiresInSeconds * 1000
        }

    suspend fun forget() = lock.withLock { forgetLocked() }

    private fun forgetLocked() {
        access = null
        expiresAt = 0
    }

    private companion object {
        const val MARGIN_MS = 60_000L
    }
}
