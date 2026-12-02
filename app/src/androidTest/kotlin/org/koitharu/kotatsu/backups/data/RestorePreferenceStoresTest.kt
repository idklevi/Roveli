package org.koitharu.kotatsu.backups.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.novels.NovelBackupRecord
import org.koitharu.kotatsu.filter.data.PersistableFilter
import org.koitharu.kotatsu.parsers.model.MangaListFilter
import org.koitharu.kotatsu.core.model.MangaSource
import java.io.File
import java.security.MessageDigest

@RunWith(AndroidJUnit4::class)
class RestorePreferenceStoresTest {
	@Test fun savedFilterFactoryRejectsHashCollisions() {
		val source = MangaSource("MANGADEX")
		val first = PersistableFilter("Aa", source, MangaListFilter(query = "first"))
		val second = PersistableFilter("BB", source, MangaListFilter(query = "second"))
		assertEquals(first.id, second.id)
		try {
			RestorePreferenceStores.savedFilters(listOf(first, second))
			throw AssertionError("Duplicate saved filter ID was accepted")
		} catch (_: IllegalArgumentException) { }
		val stores = RestorePreferenceStores.savedFilters(listOf(first))
		assertEquals(source.name, stores.single().name)
		assertTrue(stores.single().values.containsKey("__pf_${first.id}"))
	}
	@Test fun rejectsUnsupportedStore() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val root = File(context.cacheDir, "restore-unsupported-preference-test").also { it.deleteRecursively() }
		try {
			try {
				RestorePreferenceStores(context, root, "unsupported").prepare(listOf(
					RestorePreferenceStores.Store("arbitrary-app-preferences", mapOf("key" to "value")),
				))
				throw AssertionError("Unsupported store was accepted")
			} catch (_: IllegalArgumentException) { }
			assertFalse(root.exists())
		} finally { root.deleteRecursively() }
	}

	@Test fun interruptedPreparationRemovesSnapshotsWithoutWritingPreferences() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val root = File(context.cacheDir, "restore-interrupted-preparation-test").also { it.deleteRecursively() }
		val name = "restore-test-interrupted-source"
		val prefs = context.getSharedPreferences(name, 0)
		val hash = MessageDigest.getInstance("SHA-256").digest(name.toByteArray()).joinToString("") { "%02x".format(it) }
		try {
			prefs.edit().clear().putString("key", "original").commit()
			val stageDirectory = File(root, hash).also { it.mkdirs() }
			RestorePreferencesStage(stageDirectory, "interrupted").prepare(prefs, mapOf("key" to "incoming"))
			File(root, "preference-preparing.json").writeText("""{"formatVersion":1,"operationId":"interrupted","stores":["$name"]}""")
			RestorePreferenceStores(context, root, "interrupted", setOf(name)).cleanupInterruptedPreparation()
			assertEquals("original", prefs.getString("key", null))
			assertFalse(File(stageDirectory, "interrupted-preferences.json").exists())
		} finally {
			prefs.edit().clear().commit()
			root.deleteRecursively()
		}
	}

	@Test fun actualStoreMappingsRollbackWithoutTouchingAppPreferences() {
		val base = InstrumentationRegistry.getInstrumentation().targetContext
		val isolated = object : ContextWrapper(base) {
			override fun getPackageName() = "restore_test_isolated"
			override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
				base.getSharedPreferences("restore-isolated-$name", mode)
		}
		val root = File(base.cacheDir, "restore-mapped-preference-test").also { it.deleteRecursively() }
		val default = isolated.getSharedPreferences("restore_test_isolated_preferences", Context.MODE_PRIVATE)
		val grid = isolated.getSharedPreferences("tap_grid", Context.MODE_PRIVATE)
		val dismissed = isolated.getSharedPreferences("discover_dismissed", Context.MODE_PRIVATE)
		val withdrawn = isolated.getSharedPreferences("discover_dismissed_withdrawn", Context.MODE_PRIVATE)
		try {
			default.edit().clear().putString("unrelated", "keep").commit()
			grid.edit().clear().commit()
			dismissed.edit().clear().commit()
			withdrawn.edit().clear().commit()
			val adapter = RestorePreferenceStores(isolated, root, "mapped")
			adapter.prepare(listOf(
				RestorePreferenceStores.appSettings(mapOf("test_theme" to "dark")),
				RestorePreferenceStores.tapGrid(mapOf("test_tap" to 2)),
				*RestorePreferenceStores.dismissed(mapOf("title" to "seen"), mapOf("title" to "withdrawn")).toTypedArray(),
			))
			adapter.apply()
			assertEquals("dark", default.getString("test_theme", null))
			assertEquals(2, grid.getInt("test_tap", 0))
			assertEquals("seen", dismissed.getString("title", null))
			assertEquals("withdrawn", withdrawn.getString("title", null))
			adapter.rollback()
			assertFalse(default.contains("test_theme"))
			assertFalse(grid.contains("test_tap"))
			assertFalse(dismissed.contains("title"))
			assertFalse(withdrawn.contains("title"))
			assertEquals("keep", default.getString("unrelated", null))
			adapter.cleanup()
		} finally {
			listOf(default, grid, dismissed, withdrawn).forEach { it.edit().clear().commit() }
			root.deleteRecursively()
		}
	}
	@Test fun multipleStoresRollbackAfterRecreation() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val root = File(context.cacheDir, "restore-preference-stores-test").also { it.deleteRecursively() }
		val first = context.getSharedPreferences("restore-test-source-a", 0)
		val second = context.getSharedPreferences("restore-test-source-b", 0)
		first.edit().clear().putString("__pf_1", "old").putString("unrelated", "keep").commit()
		second.edit().clear().commit()
		try {
			val sources = setOf("restore-test-source-a", "restore-test-source-b")
			val adapter = RestorePreferenceStores(context, root, "operation", sources)
			adapter.prepare(listOf(
				RestorePreferenceStores.Store("restore-test-source-a", mapOf("new" to 5)),
				RestorePreferenceStores.Store("restore-test-source-b", mapOf("new" to true)),
			))
			adapter.apply()
			assertEquals(5, first.getInt("new", 0))
			assertTrue(second.getBoolean("new", false))
			RestorePreferenceStores(context, root, "operation", sources).rollback()
			assertFalse(first.contains("new"))
			assertFalse(second.contains("new"))
			assertEquals("old", first.getString("__pf_1", null))
			assertEquals("keep", first.getString("unrelated", null))
			adapter.cleanup()
		} finally {
			first.edit().clear().commit()
			second.edit().clear().commit()
			root.deleteRecursively()
		}
	}

	@Test fun epubPreferenceEncodingKeepsTypesAndAnchors() {
		val id = "a".repeat(64)
		val store = RestorePreferenceStores.novelReading(listOf(NovelBackupRecord(
			book = id,
			preferences = mapOf("chapter" to "i:3", "anchor" to "s:epubcfi(/6/2)", "bookmark" to "b:true", "position" to "f:0.5"),
		)))
		assertEquals("novel-reading", store.name)
		assertEquals(3, store.values["$id.chapter"])
		assertEquals("epubcfi(/6/2)", store.values["$id.anchor"])
		assertEquals(true, store.values["$id.bookmark"])
		assertEquals(0.5f, store.values["$id.position"])
	}

	@Test fun failureInSecondStoreStillRollsBackFirst() {
		val context = InstrumentationRegistry.getInstrumentation().targetContext
		val root = File(context.cacheDir, "restore-preference-failure-test").also { it.deleteRecursively() }
		val firstName = "restore-test-first"
		val secondName = "restore-test-second"
		val first = context.getSharedPreferences(firstName, 0)
		val second = context.getSharedPreferences(secondName, 0)
		first.edit().clear().putInt("value", 1).commit()
		second.edit().clear().commit()
		try {
			val adapter = RestorePreferenceStores(context, root, "operation", setOf(firstName, secondName))
			adapter.prepare(listOf(
				RestorePreferenceStores.Store(firstName, mapOf("value" to 2)),
				RestorePreferenceStores.Store(secondName, mapOf("value" to 3)),
			))
			val hash = MessageDigest.getInstance("SHA-256").digest(secondName.toByteArray()).joinToString("") { "%02x".format(it) }
			File(root, "$hash/operation-preferences.json").delete()
			try { adapter.apply(); throw AssertionError("Missing snapshot was ignored") } catch (_: java.io.FileNotFoundException) { }
			assertEquals(2, first.getInt("value", 0))
			try { adapter.rollback() } catch (_: java.io.FileNotFoundException) { }
			assertEquals(1, first.getInt("value", 0))
			assertFalse(second.contains("value"))
			try { adapter.cleanup(); throw AssertionError("Unresolved snapshot was deleted") } catch (_: IllegalStateException) { }
			assertTrue(File(root, "preference-stores.json").exists())
		} finally {
			first.edit().clear().commit()
			second.edit().clear().commit()
			root.deleteRecursively()
		}
	}
}
