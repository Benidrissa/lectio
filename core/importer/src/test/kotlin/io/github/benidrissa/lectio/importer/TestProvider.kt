package io.github.benidrissa.lectio.importer

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

/** A document provider like the system picker's: a name, a size and a file descriptor per path, and permissions that can be taken back. */
class TestProvider : ContentProvider() {
    class Entry(val file: File, val name: String?, val mime: String?, val reportSize: Boolean = true)

    override fun onCreate(): Boolean = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        checkAllowed(uri)
        val entry = entries[uri.path] ?: return null
        val cursor = MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
        cursor.addRow(arrayOf<Any?>(entry.name, if (entry.reportSize) entry.file.length() else null))
        return cursor
    }

    override fun getType(uri: Uri): String? = entries[uri.path]?.mime

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        checkAllowed(uri)
        val entry = entries[uri.path] ?: throw FileNotFoundException(uri.toString())
        return ParcelFileDescriptor.open(entry.file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    private fun checkAllowed(uri: Uri) {
        if (uri.path in denied) throw SecurityException("The permission for ${uri.path} was taken back")
    }

    companion object {
        val entries = ConcurrentHashMap<String, Entry>()
        val denied: MutableSet<String> = ConcurrentHashMap.newKeySet()

        fun reset() {
            entries.clear()
            denied.clear()
        }
    }
}
