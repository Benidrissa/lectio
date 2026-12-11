package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncProblem
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.FormBody
import okhttp3.Call
import okhttp3.Request
import java.io.IOException

/**
 * The Google client the app presents itself as: an OAuth client of the kind « TVs and Limited Input devices », created in a
 * Google Cloud project. For an installed app its "secret" protects nothing (Google says so itself): it only names the app.
 */
internal data class GoogleClient(val id: String, val secret: String)

/** Google's answer to "a person wants to link this app": the code they must type, where, and how long it stays good. */
internal data class DeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSeconds: Long,
    val intervalSeconds: Long,
)

internal sealed interface Poll {
    /** The person has not answered yet. */
    data object Pending : Poll

    /** Asked too often: wait longer between two questions. */
    data object SlowDown : Poll

    data object Denied : Poll

    data object Expired : Poll

    class Granted(val accessToken: String, val expiresInSeconds: Long, val refreshToken: String?) : Poll
}

internal class AccessToken(val token: String, val expiresInSeconds: Long)

internal class AuthException(val problem: SyncProblem, message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Google's sign-in for apps without a browser of their own (OAuth 2.0 "device authorization grant", RFC 8628), over plain HTTPS.
 *
 * It is the one sign-in Google documents for an app that links no Google library and that still allows the `drive.file`
 * permission: the redirect to a custom address is no longer accepted for Android clients, and Google Play Services is not free
 * software (see docs/decisions.md, 28). The person types a short code on Google's own page; the app never sees their password.
 */
internal class GoogleAuth(
    private val http: Call.Factory,
    private val deviceCodeUrl: String = "https://oauth2.googleapis.com/device/code",
    private val tokenUrl: String = "https://oauth2.googleapis.com/token",
) {
    private class Answer(val code: Int, val json: JsonObject)

    suspend fun requestCode(client: GoogleClient): DeviceCode {
        val answer = post(deviceCodeUrl, "client_id" to client.id, "scope" to SCOPE)
        if (answer.code !in 200..299) throw refusal(answer)
        val deviceCode = answer.json.text("device_code")
        val userCode = answer.json.text("user_code")
        if (deviceCode == null || userCode == null) throw AuthException(SyncProblem.FAILED, "Google sent no code")
        return DeviceCode(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUrl = answer.json.text("verification_url") ?: answer.json.text("verification_uri") ?: DEFAULT_VERIFICATION_URL,
            expiresInSeconds = answer.json.long("expires_in") ?: 1800,
            intervalSeconds = (answer.json.long("interval") ?: 5).coerceIn(1, 60),
        )
    }

    /** Asks whether the person has typed the code and agreed. */
    suspend fun poll(client: GoogleClient, deviceCode: String): Poll {
        val answer =
            post(
                tokenUrl,
                "client_id" to client.id,
                "client_secret" to client.secret,
                "device_code" to deviceCode,
                "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
            )
        if (answer.code in 200..299) {
            val token = answer.json.text("access_token") ?: throw AuthException(SyncProblem.FAILED, "Google sent no token")
            return Poll.Granted(token, answer.json.long("expires_in") ?: 3600, answer.json.text("refresh_token"))
        }
        return when (answer.json.text("error")) {
            "authorization_pending" -> Poll.Pending
            // Asked too often, under whichever name Google says it.
            "slow_down", "rate_limit_exceeded", "polling_too_frequently" -> Poll.SlowDown
            "access_denied" -> Poll.Denied
            "expired_token", "invalid_grant" -> Poll.Expired
            else -> throw refusal(answer)
        }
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
                error == "invalid_client" || error == "unauthorized_client" || error == "invalid_scope" -> SyncProblem.BAD_CLIENT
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

    companion object {
        /** The only permission asked for: the files the app itself created. Nothing else of the person's Drive can be read. */
        const val SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val DEFAULT_VERIFICATION_URL = "https://www.google.com/device"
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
    suspend fun adopt(granted: Poll.Granted) =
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
