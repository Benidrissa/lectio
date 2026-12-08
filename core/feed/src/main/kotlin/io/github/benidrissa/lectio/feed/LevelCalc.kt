package io.github.benidrissa.lectio.feed

/** The level of the reader, from their anchor points. Level n starts at 15 x n x (n + 1) / 2 points; there is no upper cap. */
object LevelCalc {
    /** The anchor points at which level [n] starts. */
    private fun threshold(n: Int): Long = Thresholds.LEVEL_UNIT.toLong() * n * (n + 1) / 2

    /** The highest level whose threshold is reached; 0 below the first threshold (and for negative values). */
    fun level(ap: Int): Int {
        var n = 0
        while (threshold(n + 1) <= ap) n++
        return n
    }

    /** The names of the levels below [Thresholds.LEVEL_MAX], indexed by the level: 0 is the start, 1 the first threshold. */
    private val names: List<String> = listOf("Départ", "Éveil", "Rappel", "Solidité", "Ancrage", "Maîtrise", "Érudition")

    /** The name of every level from [Thresholds.LEVEL_MAX] up. */
    private const val TOP_NAME: String = "Mémoire d'acier"

    /** The French name of a level; a level under 0 is read as 0, and every level from [Thresholds.LEVEL_MAX] up has the last name. */
    fun name(level: Int): String =
        if (level >= Thresholds.LEVEL_MAX) TOP_NAME else names[level.coerceIn(0, names.lastIndex)]

    /** The anchor points still missing to reach the next level. */
    fun toNext(ap: Int): Int = (threshold(level(ap) + 1) - ap).toInt()
}
