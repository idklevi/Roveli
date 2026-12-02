package org.koitharu.kotatsu.backups.data

import android.util.AtomicFile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.novels.NovelSeriesDatabase
import java.io.File

/** Logical SQLite recovery state. EPUB files and preferences use their own stages. */
internal class RestoreNovelSeriesStage(
    private val database: NovelSeriesDatabase,
    directory: File,
    private val operationId: String,
) {
    private val state = AtomicFile(File(directory, "$operationId-novel-series.json"))
    private val json = Json { encodeDefaults = true }

    fun prepare(records: List<NovelSeriesDatabase.BackupRecord>) {
        check(!state.baseFile.exists()) { "Novel-series stage already prepared" }
        val plan = database.prepareRecovery(operationId, records)
        val output = state.startWrite()
        try {
            output.write(json.encodeToString(plan).toByteArray(Charsets.UTF_8))
            state.finishWrite(output)
        } catch (error: Throwable) {
            state.failWrite(output)
            throw error
        }
    }

    fun apply() = database.applyRecovery(read())
    fun rollback() = database.rollbackRecovery(read())
    fun verifyApplied() {
        val plan = read()
        val current = database.backup()
        check(plan.series.all { series -> current.any { it.name == series.name && it.book == null && it.cover == series.cover } })
        check(plan.metadata.all { record -> current.any { it.book == record.book && it.title == record.title } })
        check(plan.membership.all { record -> current.any { it.book == record.book && it.title == null && it.name == record.name && it.position == record.position } })
    }
    fun cleanup() = state.delete()

    private fun read(): NovelSeriesDatabase.RecoveryPlan = state.openRead().use {
        json.decodeFromString<NovelSeriesDatabase.RecoveryPlan>(it.readBytes().toString(Charsets.UTF_8))
    }.also { check(it.operationId == operationId) { "Wrong novel restore operation" } }
}
