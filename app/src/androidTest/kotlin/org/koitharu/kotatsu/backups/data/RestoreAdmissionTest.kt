package org.koitharu.kotatsu.backups.data

import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class RestoreAdmissionTest {
    @Test fun secondRestoreAndUnresolvedJournalAreRejected() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(base.cacheDir, "restore-admission-test").also { it.deleteRecursively(); it.mkdirs() }
        val context = object : ContextWrapper(base) { override fun getFilesDir(): File = root }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        try {
            val first = async(Dispatchers.IO) {
                RestoreAdmission.withLock(context) {
                    entered.countDown()
                    check(release.await(10, TimeUnit.SECONDS))
                }
            }
            check(entered.await(10, TimeUnit.SECONDS))
            try {
                RestoreAdmission.withLock(context) { error("Second restore entered") }
                throw AssertionError("Second restore was accepted")
            } catch (error: IllegalStateException) {
                assertEquals("Another restore is active", error.message)
            }
            release.countDown()
            first.await()
            val journal = RestoreJournal(File(root, "restore-recovery"))
            val pending = journal.begin(emptyList())
            try {
                RestoreAdmission.withLock(context) { error("Pending recovery was bypassed") }
                throw AssertionError("Unresolved restore was accepted")
            } catch (error: IllegalStateException) {
                assertEquals("An unfinished restore requires recovery", error.message)
            }
            journal.clear(pending)
            RestoreAdmission.withLock(context) { }
        } finally {
            release.countDown()
            root.deleteRecursively()
        }
    }
}
