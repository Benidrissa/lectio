package io.github.benidrissa.lectio.sync

import io.github.benidrissa.lectio.model.SyncAccount
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Gives the access token of the linked account. [refresh] asks for a new one, after the service refused the last one. */
internal fun interface TokenSource {
    suspend fun token(refresh: Boolean): String
}

/** The phone itself could not write what was received (no room left, most often). Never taken for a network failure. */
internal class LocalStorageException(cause: IOException) : IOException(cause.message, cause)

/**
 * The folder, in Google Drive, through the Drive REST API (version 3) and nothing else: no Google library is linked.
 *
 * The app asks Google for the `drive.file` permission only: it can see the files it created itself, from any of the person's
 * devices, and nothing else of their Drive. Each file carries private marks (`appProperties`) that say what it is: the folder is
 * found by its mark, not by its name, so the person may rename or move it.
 */
internal class DriveStore(
    private val http: Call.Factory,
    private val tokens: TokenSource,
    private val api: String = "https://www.googleapis.com/drive/v3",
    private val uploads: String = "https://www.googleapis.com/upload/drive/v3",
    /** The wait before trying again what the service asked to try again; [attempt] starts at 1. */
    private val pause: suspend (attempt: Int) -> Unit = { attempt -> delay(500L shl attempt.coerceAtMost(5)) },
    /**
     * For the bytes of a book: a client that does not send a request again by itself when the connection drops. Sent again that
     * way, a big book would start over from its first byte; here it carries on from where Drive stopped.
     */
    private val uploader: Call.Factory = (http as? OkHttpClient)?.newBuilder()?.retryOnConnectionFailure(false)?.build() ?: http,
) : RemoteStore {
    override suspend fun account(): SyncAccount =
        send({ it.url(url("$api/about") { addQueryParameter("fields", "user(displayName,emailAddress)") }).get() }) { response ->
            val user = parse(response)["user"] as? JsonObject
            val name = user.text("displayName")
            SyncAccount(email = user.text("emailAddress") ?: name.orEmpty(), name = name)
        }

    override suspend fun openFolder(known: String?): String {
        val query = "appProperties has { key='$KIND' and value='${RemoteKind.ROOT.tag}' } and mimeType='$FOLDER_TYPE' and trashed=false"
        val found =
            send({
                it.url(
                    url("$api/files") {
                        addQueryParameter("q", query)
                        addQueryParameter("fields", "files($FILE_FIELDS)")
                        addQueryParameter("spaces", "drive")
                        addQueryParameter("pageSize", "100")
                    },
                ).get()
            }) { response -> files(parse(response)) }
        // A search may lag behind what was just created: the folder this device used last is asked for by its id when the search
        // does not show it. Without that, a second pass a moment after the first could create a second folder.
        val candidates = if (known == null || found.any { it.id == known }) found else found + listOfNotNull(folderById(known))
        // Two devices linked at the same moment may each have created a folder: both then use the older one.
        candidates.minWithOrNull(compareBy<RemoteFile> { it.createdTime.orEmpty() }.thenBy { it.id })?.let { return it.id }

        val metadata =
            buildJsonObject {
                put("name", FOLDER_NAME)
                put("mimeType", FOLDER_TYPE)
                putJsonObject("appProperties") { put(KIND, RemoteKind.ROOT.tag) }
            }
        return send({ it.url(url("$api/files") { addQueryParameter("fields", "id") }).post(metadata.toString().toRequestBody(JSON)) }) { response ->
            parse(response).text("id") ?: throw RemoteException(RemoteFailure.FAILED, "Drive created a folder without an id")
        }
    }

    /** The app's folder of that id, or null when it is gone, in the bin, or not the app's folder at all. */
    private suspend fun folderById(id: String): RemoteFile? =
        try {
            send({ it.url(url("$api/files/$id") { addQueryParameter("fields", "$FILE_FIELDS,trashed,mimeType") }).get() }) { response ->
                val json = parse(response)
                val trashed = (json["trashed"] as? JsonPrimitive)?.content == "true"
                file(json)?.takeIf { !trashed && it.kind == RemoteKind.ROOT && json.text("mimeType") == FOLDER_TYPE }
            }
        } catch (e: RemoteException) {
            if (e.failure != RemoteFailure.NOT_FOUND) throw e
            null
        }

    override suspend fun list(folderId: String): List<RemoteFile> {
        val all = ArrayList<RemoteFile>()
        var page: String? = null
        do {
            val token = page
            val json =
                send({
                    it.url(
                        url("$api/files") {
                            addQueryParameter("q", "'${folderId.replace("'", "\\'")}' in parents and trashed=false")
                            addQueryParameter("fields", "nextPageToken,files($FILE_FIELDS)")
                            addQueryParameter("spaces", "drive")
                            addQueryParameter("pageSize", "1000")
                            if (token != null) addQueryParameter("pageToken", token)
                        },
                    ).get()
                }) { response -> parse(response) }
            all += files(json)
            page = json.text("nextPageToken")
        } while (page != null)
        return all
    }

    override suspend fun read(file: RemoteFile): ByteArray =
        send({ it.url(media(file)).get() }) { response ->
            val body = response.body.source()
            // A state or a settings file is a few kilobytes: anything much bigger is not one.
            if (body.request(MAX_SMALL_BYTES + 1)) throw RemoteException(RemoteFailure.FAILED, "The file is too big to be a state file")
            body.readByteArray()
        }

    override suspend fun download(file: RemoteFile, target: File) {
        target.parentFile?.mkdirs()
        try {
            val received =
                send({ it.url(media(file)).get() }) { response ->
                    val source = response.body.byteStream()
                    val digest = MessageDigest.getInstance("MD5")
                    var length = 0L
                    val out =
                        try {
                            target.outputStream()
                        } catch (e: IOException) {
                            throw LocalStorageException(e)
                        }
                    out.use { sink ->
                        val buffer = ByteArray(BUFFER)
                        while (true) {
                            val n = source.read(buffer)
                            if (n < 0) break
                            digest.update(buffer, 0, n)
                            length += n
                            try {
                                sink.write(buffer, 0, n)
                            } catch (e: IOException) {
                                throw LocalStorageException(e)
                            }
                        }
                    }
                    length to digest.digest().joinToString("") { "%02x".format(it) }
                }
            // An archive that stops cleanly between two of its files still opens: only its size and its fingerprint, as the
            // listing gave them, tell that something is missing.
            val whole = (file.size == null || file.size == received.first) && (file.md5 == null || file.md5.equals(received.second, ignoreCase = true))
            if (!whole) throw RemoteException(RemoteFailure.FAILED, "The book received is not the one the folder holds")
        } catch (t: Throwable) {
            target.delete()
            throw t
        }
    }

    override suspend fun create(folderId: String, name: String, kind: RemoteKind, document: String?, bytes: ByteArray, seal: String?): RemoteFile {
        val metadata =
            buildJsonObject {
                put("name", name)
                put("mimeType", "application/json")
                putJsonArray("parents") { add(JsonPrimitive(folderId)) }
                putJsonObject("appProperties") {
                    put(KIND, kind.tag)
                    if (document != null) put(DOCUMENT, document)
                    if (seal != null) put(SEAL, seal)
                }
            }
        return send({
            it.url(url("$uploads/files") { uploadOf("multipart") }).post(multipart(metadata, bytes))
        }) { response -> file(parse(response)) ?: throw RemoteException(RemoteFailure.FAILED, "Drive created a file without an id") }
    }

    override suspend fun update(file: RemoteFile, bytes: ByteArray, deleted: Boolean?): RemoteFile {
        // Null: the mark is not named, and Drive leaves it as it is. False: a mark set to null is removed by Drive.
        val metadata =
            buildJsonObject {
                if (deleted != null) putJsonObject("appProperties") { put(DELETED, if (deleted) JsonPrimitive("1") else JsonNull) }
            }
        return send({
            it.url(url("$uploads/files/${file.id}") { uploadOf("multipart") }).patch(multipart(metadata, bytes))
        }) { response -> file(parse(response)) ?: file }
    }

    override suspend fun trash(file: RemoteFile) {
        try {
            send({ it.url(url("$api/files/${file.id}") { addQueryParameter("fields", "id") }).patch("""{"trashed":true}""".toRequestBody(JSON)) }) { }
        } catch (e: RemoteException) {
            // Already gone: that is what was wanted.
            if (e.failure != RemoteFailure.NOT_FOUND) throw e
        }
    }

    // ---- A book: sent in one piece, and carried on from where it stopped when the network drops -------------------------------

    override suspend fun upload(folderId: String, name: String, document: String, archive: File, kind: RemoteKind, replace: RemoteFile?): RemoteFile {
        val total = archive.length()
        var restarts = 0
        while (true) {
            val session = openSession(folderId, name, document, total, kind, replace)
            val sent = sendTo(session, archive, total)
            if (sent != null) return sent
            // The service forgot the session (it keeps one for a week at most): once more, from the start.
            if (++restarts > 1) throw RemoteException(RemoteFailure.FAILED, "The upload session was lost twice")
        }
    }

    private suspend fun openSession(folderId: String, name: String, document: String, total: Long, kind: RemoteKind, replace: RemoteFile?): String {
        // A file that is replaced keeps its place and its marks: only its name follows the title of the document.
        val metadata =
            buildJsonObject {
                put("name", name)
                if (replace == null) {
                    put("mimeType", ZIP_TYPE)
                    putJsonArray("parents") { add(JsonPrimitive(folderId)) }
                    putJsonObject("appProperties") {
                        put(KIND, kind.tag)
                        put(DOCUMENT, document)
                    }
                }
            }
        return send({
            val target = if (replace == null) "$uploads/files" else "$uploads/files/${replace.id}"
            val body = metadata.toString().toRequestBody(JSON)
            it.url(url(target) { uploadOf("resumable") })
                .header("X-Upload-Content-Type", ZIP_TYPE)
                .header("X-Upload-Content-Length", total.toString())
                .let { request -> if (replace == null) request.post(body) else request.patch(body) }
        }) { response -> response.header("Location") ?: throw RemoteException(RemoteFailure.FAILED, "Drive opened no upload session") }
    }

    /**
     * The file once it is whole on the other side, or null when the session is gone.
     *
     * The whole book is sent in one request. When that request fails, Drive is asked how many bytes it holds and the rest is sent
     * from there, as many times as it takes while bytes keep arriving: only [MAX_TRIES] failures in a row, with nothing gained in
     * between, give the book up. The session lives for this call only: a book that was given up starts again from its first byte
     * at the next synchronisation.
     */
    private suspend fun sendTo(session: String, archive: File, total: Long): RemoteFile? {
        var offset = 0L
        var failures = 0
        var asking = false
        while (true) {
            val request =
                Request.Builder().url(session).header("Authorization", "Bearer ${tokens.token(false)}").apply {
                    if (asking) {
                        // "How much do you have?": an empty body and the total alone.
                        header("Content-Range", "bytes */$total").put(ByteArray(0).toRequestBody(null))
                    } else {
                        if (offset > 0) header("Content-Range", "bytes $offset-${total - 1}/$total")
                        put(FilePart(archive, offset, total - offset))
                    }
                }.build()
            val reply =
                try {
                    uploader.call(request) { Reply(it.code, it.header("Range"), it.body.string()) }
                } catch (_: IOException) {
                    null
                }
            // "Slow down" comes as a 403 with its reason in the body: a failure to wait out, like the service stumbling.
            val slowDown = reply != null && reply.code == 403 && reasonOf(reply.body) in RATE_REASONS
            when {
                reply != null && reply.code in 200..299 -> return file(parse(reply.body)) ?: throw RemoteException(RemoteFailure.FAILED, "Drive stored a book without an id")
                reply != null && reply.code == RESUME_INCOMPLETE -> {
                    // "bytes=0-1048575": what it holds. No such line: nothing yet.
                    val held = (reply.range?.substringAfterLast('-')?.trim()?.toLongOrNull()?.plus(1) ?: 0L).coerceIn(0, total)
                    if (held > offset) {
                        // Bytes arrived since the last answer: the network works, and the failures in a row start from none.
                        failures = 0
                    } else if (!asking || held >= total) {
                        // "Not finished" in answer to a piece that brought nothing, or with every byte held: a failure like another.
                        if (++failures > MAX_TRIES) {
                            throw RemoteException(if (held >= total) RemoteFailure.FAILED else RemoteFailure.OFFLINE, "Drive never confirmed the book")
                        }
                        pause(failures)
                    }
                    offset = held
                    // With every byte held and no "done" yet, it is asked again; otherwise the rest is sent.
                    asking = held >= total
                }
                // The service forgot the session (it keeps one for a week at most) or says it is gone.
                reply != null && (reply.code == 404 || reply.code == 410) -> return null
                reply != null && reply.code !in TRANSIENT && reply.code != 401 && !slowDown -> throw failureOf(reply.code, reply.body)
                else -> {
                    // The connection dropped, or the service stumbled: wait, then ask where it stopped and carry on from there.
                    if (++failures > MAX_TRIES) throw RemoteException(RemoteFailure.OFFLINE, "The book could not be sent")
                    pause(failures)
                    if (reply?.code == 401) tokens.token(true)
                    asking = true
                }
            }
        }
    }

    private class Reply(val code: Int, val range: String?, val body: String)

    /** Part of a file as the body of a request: [length] bytes from [offset]. */
    private class FilePart(private val file: File, private val offset: Long, private val length: Long) : RequestBody() {
        override fun contentType(): MediaType = ZIP_TYPE.toMediaType()

        override fun contentLength(): Long = length

        override fun writeTo(sink: BufferedSink) {
            RandomAccessFile(file, "r").use { raw ->
                raw.seek(offset)
                java.nio.channels.Channels.newInputStream(raw.channel).source().use { sink.write(it, length) }
            }
        }
    }

    // ---- Requests ------------------------------------------------------------------------------------------------------------

    private sealed interface Outcome<out T> {
        class Done<T>(val value: T) : Outcome<T>

        data object Unauthorized : Outcome<Nothing>

        data object TryAgain : Outcome<Nothing>
    }

    /**
     * One request with the account's token. A refused token is renewed once; what the service asks to try again (too many requests,
     * a failure on its side) is tried again a few times; a network that cannot be reached is [RemoteFailure.OFFLINE].
     */
    private suspend fun <T> send(build: (Request.Builder) -> Request.Builder, read: (Response) -> T): T {
        var renewed = false
        var tries = 0
        while (true) {
            val request = build(Request.Builder()).header("Authorization", "Bearer ${tokens.token(renewed)}").build()
            val outcome: Outcome<T> =
                try {
                    http.call(request) { response ->
                        when {
                            response.isSuccessful -> Outcome.Done(read(response))
                            response.code == 401 -> Outcome.Unauthorized
                            else -> {
                                val body = response.body.string()
                                if (response.code in TRANSIENT || (response.code == 403 && reasonOf(body) in RATE_REASONS)) Outcome.TryAgain else throw failureOf(response.code, body)
                            }
                        }
                    }
                } catch (e: RemoteException) {
                    throw e
                } catch (e: LocalStorageException) {
                    throw e
                } catch (e: IOException) {
                    throw RemoteException(RemoteFailure.OFFLINE, "Google Drive could not be reached", e)
                }
            when (outcome) {
                is Outcome.Done -> return outcome.value
                Outcome.Unauthorized -> {
                    if (renewed) throw RemoteException(RemoteFailure.AUTH, "Google refused the authorisation")
                    renewed = true
                }
                Outcome.TryAgain -> {
                    if (++tries > MAX_TRIES) throw RemoteException(RemoteFailure.OFFLINE, "Google Drive keeps asking to try again later")
                    pause(tries)
                }
            }
        }
    }

    private fun failureOf(code: Int, body: String): RemoteException {
        val reason = reasonOf(body)
        val failure =
            when {
                code == 404 -> RemoteFailure.NOT_FOUND
                code == 403 && reason in QUOTA_REASONS -> RemoteFailure.QUOTA
                code == 403 && reason in DISABLED_REASONS -> RemoteFailure.NOT_ENABLED
                else -> RemoteFailure.FAILED
            }
        return RemoteException(failure, "Google Drive answered $code${reason?.let { " ($it)" }.orEmpty()}")
    }

    /** The first `reason` of an error answer: `{"error":{"errors":[{"reason":"storageQuotaExceeded"}]}}`. */
    private fun reasonOf(body: String): String? =
        try {
            val error = (SyncJson.parseToJsonElement(body) as? JsonObject)?.get("error") as? JsonObject
            ((error?.get("errors") as? JsonArray)?.firstOrNull() as? JsonObject).text("reason") ?: error.text("status")
        } catch (_: Exception) {
            null
        }

    private fun parse(response: Response): JsonObject = parse(response.body.string())

    private fun parse(body: String): JsonObject =
        try {
            SyncJson.parseToJsonElement(body) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: throw RemoteException(RemoteFailure.FAILED, "Google Drive answered something that is not JSON")

    private fun files(json: JsonObject): List<RemoteFile> = (json["files"] as? JsonArray).orEmpty().mapNotNull { file(it as? JsonObject) }

    private fun file(json: JsonObject?): RemoteFile? {
        val id = json.text("id") ?: return null
        val marks = json?.get("appProperties") as? JsonObject
        return RemoteFile(
            id = id,
            name = json.text("name").orEmpty(),
            kind = RemoteKind.of(marks.text(KIND)),
            document = marks.text(DOCUMENT),
            deleted = marks.text(DELETED) == "1",
            md5 = json.text("md5Checksum"),
            size = json.text("size")?.toLongOrNull(),
            createdTime = json.text("createdTime"),
            seal = marks.text(SEAL),
        )
    }

    private fun JsonObject?.text(key: String): String? = (this?.get(key) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content

    private fun url(base: String, with: HttpUrl.Builder.() -> Unit): HttpUrl = base.toHttpUrl().newBuilder().apply(with).build()

    private fun HttpUrl.Builder.uploadOf(type: String) {
        addQueryParameter("uploadType", type)
        addQueryParameter("fields", FILE_FIELDS)
    }

    private fun media(file: RemoteFile): HttpUrl = url("$api/files/${file.id}") { addQueryParameter("alt", "media") }

    /** The description of the file, then its content, as the Drive API takes them in one request. */
    private fun multipart(metadata: JsonElement, bytes: ByteArray): RequestBody =
        MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(metadata.toString().toRequestBody(JSON))
            .addPart(bytes.toRequestBody(JSON))
            .build()

    private companion object {
        const val FOLDER_NAME = "Lectio"
        const val FOLDER_TYPE = "application/vnd.google-apps.folder"
        const val ZIP_TYPE = "application/zip"
        const val FILE_FIELDS = "id,name,appProperties,md5Checksum,size,createdTime"

        /** The marks. Drive allows 124 bytes for a mark's name and value together: a document id is 36. */
        const val KIND = "lectioKind"
        const val DOCUMENT = "lectioDoc"
        const val DELETED = "lectioDeleted"

        /** What opens the secrets file: 43 characters, well under what a mark may hold. */
        const val SEAL = "lectioSeal"

        const val MAX_SMALL_BYTES = 8L * 1024 * 1024
        const val BUFFER = 64 * 1024
        const val MAX_TRIES = 4
        const val RESUME_INCOMPLETE = 308
        val JSON = "application/json; charset=UTF-8".toMediaType()
        val TRANSIENT = setOf(408, 429, 500, 502, 503, 504)
        val RATE_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded")
        val QUOTA_REASONS = setOf("storageQuotaExceeded", "quotaExceeded")
        val DISABLED_REASONS = setOf("accessNotConfigured", "SERVICE_DISABLED")
    }
}
