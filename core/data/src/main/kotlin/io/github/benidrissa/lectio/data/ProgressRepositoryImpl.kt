package io.github.benidrissa.lectio.data

import io.github.benidrissa.lectio.data.db.LectioDatabase
import io.github.benidrissa.lectio.model.ProgressRepository
import io.github.benidrissa.lectio.model.ProgressSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.util.TimeZone

/**
 * The figures of the progress screen, recomputed whenever the sessions, reviews, cards, recalls or documents change, and once a
 * minute so that "cards due" follows the clock. Days are the phone's calendar days, in the time zone of the moment.
 */
internal class ProgressRepositoryImpl(
    database: LectioDatabase,
    private val clock: Clock,
    private val zone: () -> TimeZone,
    private val tickMillis: Long = 60_000,
) : ProgressRepository {
    private val dao = database.progress()

    override fun observe(): Flow<ProgressSummary> {
        val counts = combine(dao.observeDocumentCounts(), dao.observeSessionAggregate(), dao.observeLooseRecalls()) { documents, sessions, recalls ->
            Triple(documents, sessions, recalls)
        }
        val days = combine(dao.observeSessionStarts(), dao.observeReviewTimes()) { sessionStarts, reviewTimes -> sessionStarts + reviewTimes }
        val reviews = combine(dao.observeReviewAggregate(), dao.observeCardDueDates(), ticker(), days) { aggregate, dueDates, _, times ->
            Triple(aggregate, dueDates, times)
        }
        return combine(counts, reviews) { (documents, sessions, recalls), (reviewAggregate, dueDates, times) ->
            val now = clock()
            val timeZone = zone()
            val activeDays = times.map { dayNumber(it, timeZone) }.distinct().sorted()
            val today = dayNumber(now, timeZone)
            ProgressSummary(
                documentsTotal = documents.total,
                documentsFinished = documents.finished,
                sessionsTotal = sessions.total,
                sessionsRated = sessions.rated,
                sessionsUseful = sessions.useful,
                quizCorrect = sessions.quizCorrect,
                quizTotal = sessions.quizTotal,
                recallFound = sessions.recallFound + recalls.found,
                recallTotal = sessions.recallTotal + recalls.total,
                reviewsDone = reviewAggregate.done,
                reviewsRemembered = reviewAggregate.remembered,
                cardsTotal = dueDates.size,
                cardsDue = dueDates.count { it <= now },
                minutesActive = ((sessions.activeSeconds + 30) / 60).toInt(),
                activeDays = activeDays,
                activeDaysThisWeek = activeDays.count { it in (today - 6)..today },
            )
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }

    private fun ticker(): Flow<Unit> =
        flow {
            while (true) {
                emit(Unit)
                delay(tickMillis)
            }
        }

    private fun dayNumber(time: Long, timeZone: TimeZone): Long = Math.floorDiv(time + timeZone.getOffset(time), DAY_MILLIS)

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
    }
}
