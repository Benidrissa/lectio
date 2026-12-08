package io.github.benidrissa.lectio.feed.service

import io.github.benidrissa.lectio.feed.DayClock
import io.github.benidrissa.lectio.feed.FeedHistory
import io.github.benidrissa.lectio.feed.Pace
import io.github.benidrissa.lectio.feed.RunAdvice
import io.github.benidrissa.lectio.model.FeedEventStore
import io.github.benidrissa.lectio.model.FeedItem
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.ZoneId

/** Tells how to adapt the rest of a run to the person, from what their log says. */
fun interface PaceSource {
    /**
     * [rest] are the cards of the run after the one on screen, none of them shown yet, in their order (it may be empty: the
     * advice then only says whether a talk with the tutor is worth proposing); [skipsInARow] the cards passed just now;
     * [atRunStart] is true when the run has just been shown and nothing of it was answered or passed.
     */
    suspend fun advice(now: Long, rest: List<FeedItem>, skipsInARow: Int, atRunStart: Boolean): RunAdvice
}

/**
 * The adaptation of a run, read from the log of the feed. It writes nothing and keeps nothing: the habits of the person are
 * read again from their log at every call, so a reset of the game forgets them with the rest. The work runs on [dispatcher].
 *
 * At the start of a run only the start of a session is looked at (what the past says of it); a run asked for in the middle of a
 * session (« Encore cinq ») is left as the planner made it.
 */
class PaceAdvisor(
    private val store: FeedEventStore,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) : PaceSource {
    override suspend fun advice(now: Long, rest: List<FeedItem>, skipsInARow: Int, atRunStart: Boolean): RunAdvice =
        withContext(dispatcher) {
            val zone = zone()
            val prefs = PrefsJson.decode(store.kvGet(QuestBoardReader.PREFS))
            val counted = FeedHistory.counted(store.all(), prefs, DayClock.dayOf(now, zone))
            val (past, session) = Pace.split(counted, now)
            val profile = Pace.profile(past, now, zone)
            when {
                !atRunStart -> {
                    val reading = Pace.read(profile, session, skipsInARow)
                    // A talk is proposed about an answer, never about a card that was passed.
                    val talk = if (skipsInARow == 0) Pace.talkAbout(reading, session, counted) else null
                    Pace.advise(reading, rest).copy(talk = talk)
                }
                session.isEmpty() -> Pace.advise(Pace.readStart(profile), rest, atStart = true)
                else -> RunAdvice.NONE
            }
        }
}
