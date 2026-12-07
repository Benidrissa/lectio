package io.github.benidrissa.lectio.speech.embedded

import io.github.benidrissa.lectio.speech.catalog.ModelPackage
import io.github.benidrissa.lectio.speech.catalog.VoiceCatalogue
import java.io.File

/**
 * The models on the phone: `filesDir/voices/<package id>/`. A package is there once its `.ready` marker exists, which is written
 * last and moved into place by one rename: a half-unpacked model never looks installed.
 *
 * Partial downloads wait in `.downloads/` (so that they can be resumed) and unpacking happens in `.staging/`.
 */
internal class ModelStore(val root: File) {
    fun dir(packageId: String): File = File(root, packageId)

    fun isReady(packageId: String): Boolean = File(dir(packageId), READY_MARKER).isFile

    fun readyPackages(): Set<String> = VoiceCatalogue.packages.filter { isReady(it.id) }.map { it.id }.toSet()

    fun partialFile(pack: ModelPackage): File = File(File(root, DOWNLOADS), pack.id + ".part")

    fun partialBytes(pack: ModelPackage): Long = partialFile(pack).let { if (it.isFile) it.length() else 0L }

    fun stagingDir(packageId: String): File = File(File(root, STAGING), packageId)

    /** Removes the files of an installed model. */
    fun delete(packageId: String) {
        dir(packageId).deleteRecursively()
    }

    /** Forgets a download in progress: its partial archive and its staging directory. */
    fun discard(pack: ModelPackage) {
        partialFile(pack).delete()
        stagingDir(pack.id).deleteRecursively()
    }

    /** Clears what a crash left in staging. Partial downloads are kept: they are resumable. */
    fun cleanLeftovers() {
        File(root, STAGING).deleteRecursively()
    }

    companion object {
        const val READY_MARKER = ".ready"
        const val DOWNLOADS = ".downloads"
        const val STAGING = ".staging"
    }
}
