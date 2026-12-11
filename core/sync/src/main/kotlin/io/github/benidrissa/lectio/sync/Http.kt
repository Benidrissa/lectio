package io.github.benidrissa.lectio.sync

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sends [request] and gives the answer to [read], which runs on one of the HTTP client's own threads and may take its time
 * (it reads the body, and for a book writes it to the disk). The answer is closed when [read] returns.
 *
 * Cancelling the coroutine cancels the request at once, wherever it is: a pass that is stopped (the person disconnects, the
 * system ends the background job) does not wait for a read to time out. A blocking call would only notice at the next byte, and
 * a network that has gone silent sends none.
 */
internal suspend fun <T> Call.Factory.call(request: Request, read: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // After a cancellation the coroutine has already been told: this is then a no-op.
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result =
                        try {
                            response.use(read)
                        } catch (t: Throwable) {
                            continuation.resumeWithException(t)
                            return
                        }
                    continuation.resume(result)
                }
            },
        )
    }
