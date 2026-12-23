package app.gumpaper.app.backup

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.system.Os
import android.util.Log
import app.gumpaper.store.backup.BackupException
import app.gumpaper.store.backup.BackupFile
import app.gumpaper.store.backup.BackupStopped
import app.gumpaper.store.backup.Hashes
import app.gumpaper.store.backup.Problem
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/** Files the owner picked on Android's own screens, wherever those are kept: on the tablet, in Google Drive or elsewhere. */
internal class BackupPlace(private val context: Context) {
    private val resolver get() = context.contentResolver

    /** Asks Android to keep [file] open to GumPaper after a restart; false when it may not be written later. */
    fun keep(file: Uri): Boolean = file.scheme != ContentResolver.SCHEME_CONTENT ||
        runCatching { resolver.takePersistableUriPermission(file, BOTH) }.onFailure { Log.w("GumPaper", "the backup file is not ours to keep", it) }.isSuccess

    fun letGo(file: Uri) { runCatching { resolver.releasePersistableUriPermission(file, BOTH) } }

    /** What the owner calls [file], and that it is in Google Drive when it is. */
    fun name(file: Uri): String {
        val name = column(file, OpenableColumns.DISPLAY_NAME) { it.getString(0) } ?: file.lastPathSegment ?: "a file"
        return "“$name”" + if (inDrive(file)) " in Google Drive" else ""
    }

    fun inDrive(file: Uri) = file.authority.orEmpty().startsWith(DRIVE)

    fun size(file: Uri): Long? = column(file, OpenableColumns.SIZE) { it.getLong(0) }?.takeIf { it > 0 }

    /** Whether [file] is still there and may be written. */
    fun reaches(file: Uri): Boolean {
        if (file.scheme != ContentResolver.SCHEME_CONTENT) return file.path?.let { java.io.File(it).parentFile?.isDirectory } == true
        if (resolver.persistedUriPermissions.none { it.uri == file && it.isWritePermission }) return false
        // A place that is only slow or offline is not a file that is gone.
        return try { resolver.query(file, null, null, null, null)?.use { it.moveToFirst() } ?: true } catch (e: SecurityException) { false } catch (e: IllegalArgumentException) { false } catch (e: Exception) { true }
    }

    fun open(file: Uri): InputStream = resolver.openInputStream(file) ?: throw IOException("nothing to read")

    /** Writes [made] over whatever [file] held, then reads it back to see that all of it is there (BACKUP-05). */
    fun write(made: BackupFile.Made, file: Uri, pause: () -> Unit, progress: (Long, Long) -> Unit) {
        val all = made.file.length()
        try {
            openToWrite(file).use { fd ->
                val out = FileOutputStream(fd.fileDescriptor)
                BackupFile.copy(made.file, out, pause) { progress(it, all) }
                // Some places leave the end of a longer old file in place; and a pipe has no length or disk.
                runCatching { Os.ftruncate(fd.fileDescriptor, all) }
                runCatching { fd.fileDescriptor.sync() }
                fd.checkError()
            }
        } catch (e: BackupStopped) { throw e } catch (e: SecurityException) { throw BackupException(Problem.GONE, "the file may not be written", e) } catch (e: Exception) { throw BackupException(Problem.PLACE, "the file was not written", e) }
        // A place on the network may need a moment before it shows what it was just given.
        for (wait in longArrayOf(0, 1_000, 4_000)) {
            Thread.sleep(wait)
            val there = try { Hashes.of(open(file), pause) } catch (e: BackupStopped) { throw e } catch (e: Exception) { Log.w("GumPaper", "the backup can't be read back yet", e); null }
            if (there == made.sha) return
        }
        throw BackupException(Problem.PLACE, "the file does not read back as it was written")
    }

    /** Not every place knows every way of asking to write a file afresh: Google Drive refuses the usual one. */
    private fun openToWrite(file: Uri): ParcelFileDescriptor {
        var why: Exception? = null
        for (mode in listOf("rwt", "wt", "w")) try { resolver.openFileDescriptor(file, mode)?.let { return it } } catch (e: SecurityException) { throw e } catch (e: Exception) { why = e }
        throw IOException("cannot open the file to write", why)
    }

    fun delete(file: Uri) { if (file.scheme == ContentResolver.SCHEME_CONTENT) runCatching { DocumentsContract.deleteDocument(resolver, file) } else file.path?.let { java.io.File(it).delete() } }

    private fun <T> column(file: Uri, name: String, get: (android.database.Cursor) -> T?): T? =
        runCatching { resolver.query(file, arrayOf(name), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) get(it) else null } }.getOrNull()

    private companion object {
        const val BOTH = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        const val DRIVE = "com.google.android.apps.docs"
    }
}
