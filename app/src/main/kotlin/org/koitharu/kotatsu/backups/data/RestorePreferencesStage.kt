package org.koitharu.kotatsu.backups.data

import android.content.SharedPreferences
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Typed, operation-scoped SharedPreferences snapshot. No live writes occur during prepare. */
internal class RestorePreferencesStage(directory: File, operationId: String) {
	private val snapshot = AtomicFile(File(directory, "$operationId-preferences.json"))

	fun prepare(prefs: SharedPreferences, incoming: Map<String, *>): Map<String, Any> {
		check(!snapshot.baseFile.exists() && !File(snapshot.baseFile.path + ".bak").exists()) { "Preference snapshot already exists" }
		val accepted = incoming.mapValues { (key, value) ->
			require(!isSensitive(key)) { "Credential settings cannot be restored here" }
			require(value != null) { "Null preference value is unsupported" }
			encode(value)
		}
		val originals = JSONObject()
		val current = prefs.all
		for (key in accepted.keys) {
			originals.put(key, if (current.containsKey(key)) encode(requireNotNull(current[key])) else JSONObject().put("type", "absent"))
		}
		write(JSONObject().put("formatVersion", 1).put("originals", originals).put("incoming", JSONObject(accepted)))
		return accepted
	}

	fun apply(prefs: SharedPreferences) {
		val values = read().getJSONObject("incoming")
		edit(prefs, values)
	}

	fun rollback(prefs: SharedPreferences) {
		val values = read().getJSONObject("originals")
		edit(prefs, values)
	}

	fun cleanup() = snapshot.delete()

	private fun edit(prefs: SharedPreferences, values: JSONObject) {
		val editor = prefs.edit()
		for (key in values.keys()) {
			val item = values.getJSONObject(key)
			when (item.getString("type")) {
				"absent" -> editor.remove(key)
				"string" -> editor.putString(key, item.getString("value"))
				"int" -> editor.putInt(key, item.getInt("value"))
				"long" -> editor.putLong(key, item.getLong("value"))
				"float" -> editor.putFloat(key, item.getDouble("value").toFloat())
				"boolean" -> editor.putBoolean(key, item.getBoolean("value"))
				"strings" -> editor.putStringSet(key, item.getJSONArray("value").let { array -> (0 until array.length()).map(array::getString).toSet() })
				else -> error("Unsupported preference type")
			}
		}
		check(editor.commit()) { "Cannot write restored preferences" }
	}

	private fun read(): JSONObject = snapshot.openRead().use { input -> JSONObject(input.readBytes().toString(Charsets.UTF_8)) }

	private fun write(json: JSONObject) {
		val output = snapshot.startWrite()
		try {
			output.write(json.toString().toByteArray(Charsets.UTF_8))
			snapshot.finishWrite(output)
		} catch (error: Throwable) {
			snapshot.failWrite(output)
			throw error
		}
	}

	private fun encode(value: Any): JSONObject = when (value) {
		is String -> JSONObject().put("type", "string").put("value", value)
		is Int -> JSONObject().put("type", "int").put("value", value)
		is Long -> JSONObject().put("type", "long").put("value", value)
		is Float -> JSONObject().put("type", "float").put("value", value.toDouble())
		is Boolean -> JSONObject().put("type", "boolean").put("value", value)
		is Set<*> -> {
			require(value.all { it is String })
			JSONObject().put("type", "strings").put("value", JSONArray(value.toList()))
		}
		else -> throw IllegalArgumentException("Unsupported preference type")
	}

	private fun isSensitive(key: String): Boolean = listOf("token", "secret", "password", "authorization", "cookie", "credential").any { it in key.lowercase() }
}
