package io.github.benidrissa.lectio.app.reminders

import android.content.Context
import android.content.SharedPreferences
import io.github.benidrissa.lectio.feed.NudgeHistory
import io.github.benidrissa.lectio.feed.NudgeKind
import io.github.benidrissa.lectio.feed.NudgeRecord

/**
 * What the app remembers about its reminders, in a file of its own: the reminders shown, the moments the reader had the app open, the
 * day of "Pas ce soir", what was attempted (kind and day, shown or not), which shown reminders were already counted as ignored or
 * not, and the two answers the Flux screen collects (the offer of a reminder put off, the question about fewer reminders still to
 * ask). Everything dated older than a month is forgotten. A value that cannot be read (damaged, of another type) reads as empty: it never
 * throws.
 */
internal class NudgeMemory(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    /** The reminders shown in the last month. */
    fun shown(now: Long): List<NudgeRecord> =
        entries(KEY_SHOWN, now, 2) { NudgeRecord(kind(it[0]) ?: return@entries null, it[1].toLongOrNull() ?: return@entries null) }

    fun recordShown(kind: NudgeKind, at: Long) {
        append(KEY_SHOWN, "${kind.name},$at", shown(at).map { "${it.kind.name},${it.shownAt}" })
    }

    /** The moments the reader had the app open (coming or leaving) in the last month, oldest first, at most [MAX_OPENS]. */
    fun opens(now: Long): List<Long> = longs(KEY_OPENS, now).sorted().takeLast(MAX_OPENS)

    fun recordOpen(at: Long) {
        put(KEY_OPENS, (opens(at) + at).takeLast(MAX_OPENS).joinToString(SEP))
    }

    /** The day (as the planner counts days) of "Pas ce soir", or null. */
    var skippedDay: Long?
        get() = text(KEY_SKIPPED)?.toLongOrNull()
        set(value) = put(KEY_SKIPPED, value?.toString())

    /** What was attempted in the last month: a reminder of this kind for this day, whether it showed or stayed silent. */
    fun attempted(now: Long): Set<Pair<NudgeKind, Long>> =
        entries(KEY_ATTEMPTED, now, 3) {
            Triple(kind(it[0]) ?: return@entries null, it[1].toLongOrNull() ?: return@entries null, it[2].toLongOrNull() ?: return@entries null)
        }.map { it.first to it.second }.toSet()

    fun recordAttempt(kind: NudgeKind, day: Long, now: Long) {
        val kept = entries(KEY_ATTEMPTED, now, 3) { it }.map { it.joinToString(",") }
        append(KEY_ATTEMPTED, "${kind.name},$day,$now", kept)
    }

    /**
     * Forgets the attempts of this sort for [day]: a reminder that could not read its data did not really have its try (the
     * job is asked to come back, twice at most).
     */
    fun forgetAttempt(kind: NudgeKind, day: Long, now: Long) {
        val kept = entries(KEY_ATTEMPTED, now, 3) { it }.filterNot { it[0] == kind.name && it[1].toLongOrNull() == day }
        put(KEY_ATTEMPTED, kept.joinToString(SEP) { it.joinToString(",") })
    }

    /** The moments (of the reminders shown) whose fate was already counted in the ignored reminders. */
    fun counted(now: Long): Set<Long> = longs(KEY_COUNTED, now).toSet()

    fun markCounted(shownAt: Collection<Long>, now: Long) {
        put(KEY_COUNTED, (counted(now) + shownAt).sorted().joinToString(SEP))
    }

    /** The moment the reader answered "Pas maintenant" to the offer of a reminder, or null. */
    var offerLaterAt: Long?
        get() = text(KEY_OFFER_LATER)?.toLongOrNull()
        set(value) = put(KEY_OFFER_LATER, value?.toString())

    /** True from the moment three reminders in a row were ignored until the reader has been asked whether there should be fewer. */
    var fewerPending: Boolean
        get() = text(KEY_FEWER) == "1"
        set(value) = put(KEY_FEWER, if (value) "1" else null)

    /**
     * "Plus de rappels" was tapped and the mode is not known to be none yet. Written at once, before the preference: while it is
     * set nothing is planned or shown, whatever the stored mode says, and the preference is written again.
     */
    var stopRequested: Boolean
        get() = text(KEY_STOP) == "1"
        set(value) = put(KEY_STOP, if (value) "1" else null)

    /** What the planner is given. [NudgeHistory.lastOpenAt] is null when the app was never seen open. */
    fun history(now: Long): NudgeHistory = NudgeHistory(shown = shown(now), lastOpenAt = opens(now).lastOrNull(), skippedDay = skippedDay)

    // ---- storage: every value is a string, read leniently ----

    private fun text(key: String): String? = try { prefs.getString(key, null) } catch (_: ClassCastException) { null }

    /** Written at once (the callers are off the main thread): a reminder attempted must not be forgotten by a process that dies. */
    private fun put(key: String, value: String?) {
        prefs.edit().apply { if (value.isNullOrEmpty()) remove(key) else putString(key, value) }.commit()
    }

    private fun append(key: String, entry: String, kept: List<String>) = put(key, (kept + entry).joinToString(SEP))

    /** The entries of [key] with [fields] comma-separated fields, the last of which is the moment they were made. */
    private fun <T> entries(key: String, now: Long, fields: Int, parse: (List<String>) -> T?): List<T> {
        val limit = now - MONTH_MS
        return text(key).orEmpty().split(SEP).mapNotNull { raw ->
            val parts = raw.split(",")
            if (parts.size != fields) return@mapNotNull null
            // The moment is the last field of an entry.
            val moment = parts[fields - 1].toLongOrNull() ?: return@mapNotNull null
            if (moment < limit) null else parse(parts)
        }
    }

    private fun longs(key: String, now: Long): List<Long> =
        text(key).orEmpty().split(SEP).mapNotNull { it.toLongOrNull() }.filter { it >= now - MONTH_MS }

    private fun kind(name: String): NudgeKind? = NudgeKind.values().firstOrNull { it.name == name }

    companion object {
        const val FILE = "lectio_nudges"
        const val MONTH_MS = 30L * 24 * 60 * 60 * 1000
        private const val MAX_OPENS = 200
        private const val SEP = ";"
        private const val KEY_SHOWN = "shown"
        private const val KEY_OPENS = "opens"
        private const val KEY_SKIPPED = "skipped_day"
        private const val KEY_ATTEMPTED = "attempted"
        private const val KEY_COUNTED = "counted"
        private const val KEY_OFFER_LATER = "offer_later_at"
        private const val KEY_FEWER = "fewer_pending"
        private const val KEY_STOP = "stop_requested"
    }
}
