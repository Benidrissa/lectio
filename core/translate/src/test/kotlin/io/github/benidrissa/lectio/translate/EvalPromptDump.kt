package io.github.benidrissa.lectio.translate

import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * Writes the exact requests the engine would send to the cloud for each passage of the evaluation set, so that a model can be run on
 * them by hand or by a script. Runs only when LECTIO_EVAL_DIR names a directory that holds `evalset.json`:
 * `LECTIO_EVAL_DIR=/path ./gw :core:translate:test --tests '*EvalPromptDump'`.
 * Writes `<dir>/requests/<passage>.system.txt`, `.user.txt` and `index.json`.
 */
class EvalPromptDump {
    @Test
    fun `the requests of the evaluation set are written to files`() {
        val dir = System.getenv("LECTIO_EVAL_DIR")?.takeIf { it.isNotBlank() }?.let(::File)
        assumeTrue("LECTIO_EVAL_DIR is not set", dir != null)
        requireNotNull(dir)
        assumeTrue("no evalset.json in $dir", File(dir, "evalset.json").isFile)
        val index = EvalKit.dump(dir)
        println("EvalPromptDump: ${index.size} requests written to ${File(dir, "requests")}")
    }
}
