package org.koitharu.kotatsu.backups.data

import android.util.AtomicFile
import androidx.room.withTransaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.koitharu.kotatsu.backups.data.model.HiddenImageBackup
import org.koitharu.kotatsu.reader.data.erase.HiddenImagesDatabase
import java.io.File

/** Separate Room store. A coordinator must block reader mutations while this stage is active. */
internal class RestoreHiddenImagesStage(
    private val database: HiddenImagesDatabase,
    directory: File,
    private val operationId: String,
) {
    @Serializable
    private data class Snapshot(val operationId: String, val incoming: List<HiddenImageBackup>, val absent: List<Int>)

    private val state = AtomicFile(File(directory, "$operationId-hidden-images.json"))
    private val json = Json { encodeDefaults = true }

    suspend fun prepare(incoming: List<HiddenImageBackup>) {
        check(!state.baseFile.exists()) { "Hidden-images stage already prepared" }
        incoming.forEach(::validate)
        require(incoming.map { Triple(it.hashHorizontal, it.hashVertical, it.pageId) }.distinct().size == incoming.size) {
            "Duplicate hidden-image identity"
        }
        val dao = database.getDao()
        val absent = database.withTransaction {
            incoming.indices.filter { index ->
                val record = incoming[index]
                val existing = dao.findSame(record.hashHorizontal, record.hashVertical, record.pageId)
                check(existing.size <= 1) { "Ambiguous hidden-image identity" }
                if (existing.isNotEmpty()) {
                    val old = HiddenImageBackup(existing.single())
                    check(json.encodeToString(old) == json.encodeToString(record)) { "Conflicting hidden-image rule" }
                    false
                } else true
            }
        }
        write(Snapshot(operationId, incoming, absent))
    }

    suspend fun apply() {
        val snapshot = read()
        val dao = database.getDao()
        database.withTransaction {
            snapshot.absent.forEach { index ->
                val record = snapshot.incoming[index]
                val found = dao.findSame(record.hashHorizontal, record.hashVertical, record.pageId)
                if (found.isEmpty()) dao.insert(record.toEntity())
                else check(found.size == 1 && json.encodeToString(HiddenImageBackup(found.single())) == json.encodeToString(record)) {
                    "Conflicting hidden-image rule during apply"
                }
            }
        }
    }

    suspend fun rollback() {
        val snapshot = read()
        val dao = database.getDao()
        database.withTransaction {
            snapshot.absent.forEach { index ->
                val record = snapshot.incoming[index]
                val found = dao.findSame(record.hashHorizontal, record.hashVertical, record.pageId)
                check(found.size <= 1 && found.all { json.encodeToString(HiddenImageBackup(it)) == json.encodeToString(record) }) {
                    "Hidden-image rule changed after restore"
                }
                if (found.isNotEmpty()) dao.deleteSame(record.hashHorizontal, record.hashVertical, record.pageId)
            }
        }
    }

    suspend fun verifyApplied() {
        val snapshot = read()
        val dao = database.getDao()
        database.withTransaction {
            snapshot.incoming.forEach { record ->
                check(dao.findSame(record.hashHorizontal, record.hashVertical, record.pageId).size == 1) {
                    "Hidden-image rule missing"
                }
            }
        }
    }

    fun cleanup() = state.delete()

    private fun validate(record: HiddenImageBackup) {
        require(record.aspect.isFinite() && record.aspect > 0f)
        require(record.xStart.isFinite() && record.xEnd.isFinite() && record.xStart <= record.xEnd)
        require(record.yStart == null || record.yStart.isFinite())
        require(record.padTop == null || record.padTop.isFinite())
        require(record.padBottom == null || record.padBottom.isFinite())
        record.toEntity() // Validate Base64 before persisting recovery state.
    }

    private fun read(): Snapshot = state.openRead().use { json.decodeFromString<Snapshot>(it.readBytes().toString(Charsets.UTF_8)) }
        .also { check(it.operationId == operationId) { "Wrong hidden-images restore operation" } }

    private fun write(snapshot: Snapshot) {
        val output = state.startWrite()
        try {
            output.write(json.encodeToString(snapshot).toByteArray(Charsets.UTF_8))
            state.finishWrite(output)
        } catch (error: Throwable) {
            state.failWrite(output)
            throw error
        }
    }
}
