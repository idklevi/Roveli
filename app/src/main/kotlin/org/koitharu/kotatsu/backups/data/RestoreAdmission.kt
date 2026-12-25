package org.koitharu.kotatsu.backups.data

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException

/** Serializes the two production restore entry points across app and backup-agent processes. */
internal object RestoreAdmission {
    suspend fun <T> withLock(context: Context, block: suspend () -> T): T {
        val directory = File(context.filesDir, "restore-recovery")
        check(directory.isDirectory || directory.mkdirs()) { "Cannot create restore recovery directory" }
        RandomAccessFile(File(directory, "restore-admission.lock"), "rw").use { file ->
            val lock = try { file.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
            check(lock != null) { "Another restore is active" }
            lock.use {
                check(RestoreJournal(directory).read() == null) { "An unfinished restore requires recovery" }
                return block()
            }
        }
    }
}
