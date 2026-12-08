package io.github.benidrissa.lectio.app.reminders

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.benidrissa.lectio.app.LectioApplication
import kotlinx.coroutines.CancellationException

/**
 * The moment of a reminder: asks the planner again, and shows it if it is still true. Ends in success, except when Flux could not
 * be read: the job is then asked to come back, [MAX_RETRIES] times at most, and after that the day's try is used.
 */
class NudgeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LectioApplication ?: return Result.success()
        val planned = WorkNudgeJobs.nudgeOf(inputData) ?: return Result.success()
        return try {
            val outcome = app.nudges.fire(planned, mayRetry = mayRetry(runAttemptCount))
            if (outcome == NudgeFireOutcome.NO_DATA && mayRetry(runAttemptCount)) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A reminder that did not show is not worth a retry.
            Result.success()
        }
    }
}

internal const val MAX_RETRIES = 2

/** Whether a job that is on its [attempt]th run (0 for the first) may ask to come back. */
internal fun mayRetry(attempt: Int): Boolean = attempt < MAX_RETRIES

/**
 * The daily planning of the reminders, for a phone that is left alone. It only plans one-time jobs; it never cancels a job that is
 * running, which is why it cannot cancel itself.
 */
class NudgePlanWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LectioApplication ?: return Result.success()
        try {
            app.nudges.plan()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Tomorrow's run will do.
        }
        return Result.success()
    }
}
