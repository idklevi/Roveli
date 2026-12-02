package org.koitharu.kotatsu.backups.data

import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.UUID

/** Durable record of a restore in progress. It does not itself mutate library state. */
internal class RestoreJournal(private val directory: File) {
	enum class Phase { STAGING, FILES_INSTALLED, METADATA_APPLYING, METADATA_COMMITTED, CLEANUP }

	data class Entry(
		val destination: String, val sha256: String,
		val previousPath: String? = null, val previousSha256: String? = null,
		val stagedPath: String? = null, val incomingSize: Long = -1,
		val originalSha256: String? = null, val originalSize: Long? = null,
		val disposition: String = "NEW", val installationStarted: Boolean = false,
	)
	data class State(val id: String, val phase: Phase, val files: List<Entry>)

	private val journal = File(directory, "restore-journal.json")
	private val atomic = AtomicFile(journal)
	private val lock = File(directory, "restore-journal.lock")

	fun begin(files: List<Entry>): State = locked {
		check(read() == null) { "A restore already requires recovery" }
		State(UUID.randomUUID().toString(), Phase.STAGING, files).also(::write)
	}

	fun advance(state: State, phase: Phase): State = locked {
		val current = requireNotNull(read()) { "Restore journal is missing" }
		check(current.id == state.id) { "Restore operation changed" }
		check(phase.ordinal in current.phase.ordinal..current.phase.ordinal + 1) { "Invalid restore phase transition" }
		current.copy(phase = phase).also(::write)
	}

	fun recordFiles(state: State, files: List<Entry>): State = locked {
		val current = requireNotNull(read())
		check(current.id == state.id && current.phase == Phase.STAGING && current.files.isEmpty())
		current.copy(files = files).also(::write)
	}

	fun markInstallationStarted(state: State, target: String): State = locked {
		val current = requireNotNull(read())
		check(current.id == state.id && current.phase == Phase.STAGING)
		check(current.files.any { it.destination == target && it.disposition == "NEW" })
		current.copy(files = current.files.map { if (it.destination == target) it.copy(installationStarted = true) else it }).also(::write)
	}

	fun read(): State? {
		val bytes = try { atomic.openRead().use { it.readBytes() } } catch (_: java.io.FileNotFoundException) { return null }
		val json = JSONObject(bytes.toString(Charsets.UTF_8))
		require(json.getInt("formatVersion") == 1) { "Unsupported restore journal" }
		val files = json.getJSONArray("files")
		return State(
			json.getString("id"),
			Phase.valueOf(json.getString("phase")),
			List(files.length()) { index ->
				val file = files.getJSONObject(index)
				Entry(
					file.getString("destination"), file.getString("sha256"),
					if (file.isNull("previousPath")) null else file.getString("previousPath"),
					if (file.isNull("previousSha256")) null else file.getString("previousSha256"),
					if (file.isNull("stagedPath")) null else file.getString("stagedPath"),
					file.optLong("incomingSize", -1),
					if (file.isNull("originalSha256")) null else file.getString("originalSha256"),
					if (file.isNull("originalSize")) null else file.getLong("originalSize"),
					file.optString("disposition", "NEW"), file.optBoolean("installationStarted", false),
				)
			},
		)
	}

	fun clear(state: State) = locked {
		check(read()?.id == state.id) { "Restore operation changed" }
		atomic.delete()
	}

	private fun write(state: State) {
		val json = JSONObject()
			.put("formatVersion", 1)
			.put("id", state.id)
			.put("phase", state.phase.name)
			.put("files", JSONArray().also { files ->
				state.files.forEach { files.put(JSONObject()
					.put("destination", it.destination).put("sha256", it.sha256)
					.put("previousPath", it.previousPath).put("previousSha256", it.previousSha256)
					.put("stagedPath", it.stagedPath).put("incomingSize", it.incomingSize)
					.put("originalSha256", it.originalSha256).put("originalSize", it.originalSize)
					.put("disposition", it.disposition).put("installationStarted", it.installationStarted)) }
			})
		val output = atomic.startWrite()
		try {
			output.write(json.toString().toByteArray(Charsets.UTF_8))
			atomic.finishWrite(output)
		} catch (error: Throwable) {
			atomic.failWrite(output)
			throw error
		}
	}

	private inline fun <T> locked(block: () -> T): T {
		check(directory.isDirectory || directory.mkdirs()) { "Cannot create restore journal directory" }
		RandomAccessFile(lock, "rw").use { file ->
			file.channel.lock().use { return block() }
		}
	}
}
