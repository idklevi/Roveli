package org.koitharu.kotatsu.backups.data

import android.content.Context
import android.content.SharedPreferences
import android.preference.PreferenceManager
import android.util.AtomicFile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.novels.NovelBackupRecord
import java.io.File
import java.security.MessageDigest

/** Coordinates typed snapshots across preference files for one restore UUID. Not production wired. */
internal class RestorePreferenceStores(
	private val context: Context,
	private val operationRoot: File,
	private val operationId: String,
	private val trustedSourceNames: Set<String> = emptySet(),
) {
	data class Store(val name: String, val values: Map<String, *>)

	private val manifest = AtomicFile(File(operationRoot, "preference-stores.json"))
	private val preparation = AtomicFile(File(operationRoot, "preference-preparing.json"))
	private val recoveryError = AtomicFile(File(operationRoot, "preference-recovery-error"))

	fun prepare(stores: List<Store>) {
		check(!manifest.baseFile.exists() && !preparation.baseFile.exists()) { "Preference stores already prepared" }
		require(stores.map { it.name }.distinct().size == stores.size) { "Duplicate preference store" }
		stores.forEach { validateName(it.name) }
		check(operationRoot.isDirectory || operationRoot.mkdirs())
		writeNames(preparation, stores.map { it.name })
		try {
			stores.forEach { store ->
				val prefs = preferences(store.name)
				if (store.name == "novel-reading" || store.name.startsWith("discover_dismissed") || store.values.keys.any { it.startsWith("__pf_") }) {
					val current = prefs.all
					check(store.values.none { (key, value) -> current.containsKey(key) && current[key] != value }) { "Conflicting stored reading data" }
				}
				stage(store.name).prepare(prefs, store.values)
			}
			writeNames(manifest, stores.map { it.name })
			preparation.delete()
		} catch (error: Throwable) {
			stores.forEach { stage(it.name).cleanup() }
			preparation.delete()
			throw error
		}
	}

	/** No live values change before the manifest is durable. */
	fun cleanupInterruptedPreparation() {
		check(!manifest.baseFile.exists()) { "Prepared restore requires rollback or completion" }
		if (!preparation.baseFile.exists()) return
		readNames(preparation).forEach { stage(it).cleanup() }
		preparation.delete()
	}

	fun apply() {
		readManifest().forEach { name -> stage(name).apply(preferences(name)) }
	}

	fun rollback() {
		var firstError: Throwable? = null
		readManifest().asReversed().forEach { name ->
			try { stage(name).rollback(preferences(name)) }
			catch (error: Throwable) {
				if (firstError == null) firstError = error else firstError.addSuppressed(error)
			}
		}
		firstError?.let {
			val output = recoveryError.startWrite()
			try { output.write(1); recoveryError.finishWrite(output) }
			catch (error: Throwable) { recoveryError.failWrite(output); it.addSuppressed(error) }
			throw it
		}
		recoveryError.delete()
	}

	fun cleanup() {
		check(!recoveryError.baseFile.exists()) { "Unresolved preference rollback" }
		if (!manifest.baseFile.exists()) return
		readManifest().forEach { name -> stage(name).cleanup() }
		manifest.delete()
	}

	private fun preferences(name: String): SharedPreferences =
		if (name == DEFAULT) PreferenceManager.getDefaultSharedPreferences(context)
		else context.getSharedPreferences(name, Context.MODE_PRIVATE)

	private fun stage(name: String): RestorePreferencesStage =
		RestorePreferencesStage(File(operationRoot, digest(name)).apply { check(isDirectory || mkdirs()) }, operationId)

	private fun digest(name: String): String = MessageDigest.getInstance("SHA-256")
		.digest(name.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

	private fun validateName(name: String) {
		require(name.isNotBlank() && name.length <= 128 && '/' !in name && '\\' !in name && !name.contains(".."))
		require(listOf("identity", "community", "credential", "secret", "token").none { it in name.lowercase() })
		require(name in setOf(DEFAULT, "tap_grid", "novel-reading", "discover_dismissed", "discover_dismissed_withdrawn") || name in trustedSourceNames) { "Unsupported preference store" }
	}

	private fun writeNames(file: AtomicFile, names: List<String>) {
		val output = file.startWrite()
		try {
			output.write(JSONObject().put("formatVersion", 1).put("operationId", operationId)
				.put("stores", JSONArray(names)).toString().toByteArray(Charsets.UTF_8))
			file.finishWrite(output)
		} catch (error: Throwable) {
			file.failWrite(output)
			throw error
		}
	}

	private fun readManifest(): List<String> = readNames(manifest)

	private fun readNames(file: AtomicFile): List<String> {
		val json = file.openRead().use { JSONObject(it.readBytes().toString(Charsets.UTF_8)) }
		require(json.getInt("formatVersion") == 1 && json.getString("operationId") == operationId)
		val stores = json.getJSONArray("stores")
		return List(stores.length()) { stores.getString(it).also(::validateName) }
	}

	companion object {
		const val DEFAULT = "@default"
		fun appSettings(values: Map<String, *>) = Store(DEFAULT, values)
		fun tapGrid(values: Map<String, *>) = Store("tap_grid", values)
		fun novelReading(values: Map<String, *>) = Store("novel-reading", values)
		fun novelReading(records: List<NovelBackupRecord>): Store {
			val values = LinkedHashMap<String, Any>()
			for (record in records) {
				val book = record.book ?: continue
				require(book.matches(Regex("[0-9a-f]{64}"))) { "Invalid EPUB identity" }
				for ((key, encoded) in record.preferences.orEmpty()) {
					require(key.isNotBlank() && key.length <= 128) { "Invalid EPUB preference key" }
					val value: Any = when (encoded.take(2)) {
						"b:" -> encoded.substring(2).let { require(it == "true" || it == "false"); it.toBoolean() }
						"i:" -> requireNotNull(encoded.substring(2).toIntOrNull())
						"l:" -> requireNotNull(encoded.substring(2).toLongOrNull())
						"f:" -> requireNotNull(encoded.substring(2).toFloatOrNull()).also { require(it.isFinite()) }
						"s:" -> encoded.substring(2)
						else -> throw IllegalArgumentException("Invalid EPUB preference encoding")
					}
					val fullKey = "$book.$key"
					check(values.putIfAbsent(fullKey, value) == null) { "Duplicate EPUB preference" }
				}
			}
			return Store("novel-reading", values)
		}
		fun dismissed(entries: Map<String, String>, withdrawals: Map<String, String>) = listOf(
			Store("discover_dismissed", entries), Store("discover_dismissed_withdrawn", withdrawals),
		)
		fun savedFilters(filters: List<PersistableFilter>): List<Store> = filters.groupBy { it.source.name.replace(File.separatorChar, '$') }
			.map { (name, records) ->
				require(records.map { it.id }.distinct().size == records.size) { "Duplicate saved filter" }
				Store(name, records.associate { "__pf_${it.id}" to Json.encodeToString(it) })
			}
	}
}
