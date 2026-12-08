package io.github.benidrissa.lectio.translate

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Runs the real answers of a model through the production code (parser, checks, typography, decision to repair). Runs only when
 * LECTIO_EVAL_DIR is set: it reads every `<dir>/replies/<variant>/<passage>.txt` and writes `<dir>/parsed/<variant>/<passage>.json`
 * with the translated sentences of each block, the flags, the result of each check and the repair request that would be sent.
 */
class EvalReplyCheck {
    @Test
    fun `the answers of a model are read as the engine would read them`() {
        val dir = System.getenv("LECTIO_EVAL_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        assumeTrue("LECTIO_EVAL_DIR is not set", dir != null)
        requireNotNull(dir)
        assumeTrue("no evalset.json in $dir", File(dir, "evalset.json").isFile)
        assumeTrue("no replies in $dir/replies", File(dir, "replies").isDirectory)
        val count = EvalKit.check(dir)
        println("EvalReplyCheck: $count answers read, written under ${File(dir, "parsed")}")
    }
}
