package io.github.benidrissa.lectio.feed

import java.time.Instant
import java.time.ZoneId

/**
 * The number of the local day a moment belongs to: the epoch day, with the day starting at [Thresholds.DAY_ROLLOVER_HOUR]
 * (04:00), so that the small hours still belong to the evening before.
 */
object DayClock {
    fun dayOf(at: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(at).atZone(zone).toLocalDateTime()
            .minusHours(Thresholds.DAY_ROLLOVER_HOUR.toLong())
            .toLocalDate().toEpochDay()

    /** The hour of the local clock, 0 to 23 (no rollover: this is the hour the person sees). */
    fun hourOf(at: Long, zone: ZoneId): Int = Instant.ofEpochMilli(at).atZone(zone).hour

    /**
     * Whether a day is a double day: about one day in [Thresholds.DOUBLE_DAY_ONE_DAY_IN], the same for everyone and for ever.
     * The day number is mixed non-linearly before the modulo. A plain linear mix (day x a + b, modulo 7) lands on the same
     * weekday for ever, so the "surprise" double day would always have been, say, a Thursday. The two xor-shifts and the
     * odd multiplier below scatter the days; they are constants of the mix, not rules of the game, and must never change
     * (changing them would move every double day, past and future).
     */
    fun isDoubleDay(day: Long): Boolean {
        var h = day * Thresholds.DOUBLE_DAY_MIX + Thresholds.DOUBLE_DAY_SALT
        h = h xor (h ushr MIX_SHIFT_FIRST)
        h *= MIX_MULTIPLIER
        h = h xor (h ushr MIX_SHIFT_SECOND)
        return Math.floorMod(h, Thresholds.DOUBLE_DAY_ONE_DAY_IN.toLong()) == 0L
    }

    // Constants of the mix of isDoubleDay (a well-known 64-bit finalizer shape); not rules of the game.
    private const val MIX_SHIFT_FIRST: Int = 29
    private const val MIX_SHIFT_SECOND: Int = 32
    private const val MIX_MULTIPLIER: Long = -0x40a7b892e31b1a47L
}
