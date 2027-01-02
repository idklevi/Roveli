package org.koitharu.kotatsu.novels

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.TestDriver
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import androidx.hilt.work.HiltWorkerFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.core.db.MangaDatabase
import org.koitharu.kotatsu.core.nav.ReaderIntent
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.util.ext.toMimeTypeOrNull
import org.koitharu.kotatsu.history.data.HistoryRepository
import org.koitharu.kotatsu.stats.data.StatsRepository
import org.koitharu.kotatsu.stats.data.ReadingPaceRepository
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionPolicy
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionSettings
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionWorker
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionClock
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionScheduler
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionText
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionSnoozeReceiver
import org.koitharu.kotatsu.readingcompanion.CompanionKind
import org.koitharu.kotatsu.readingcompanion.CompanionTemplates
import org.koitharu.kotatsu.readingcompanion.CompanionTone
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementRepository
import org.koitharu.kotatsu.readingcompanion.ReadingAchievementEntity
import org.koitharu.kotatsu.readingcompanion.ReadingCompanionSettingsFragment
import org.koitharu.kotatsu.stats.domain.StatsPeriod
import org.koitharu.kotatsu.stats.domain.DashboardContentType
import org.koitharu.kotatsu.stats.domain.ReadingDashboardCalculator
import org.koitharu.kotatsu.local.data.LocalMangaRepository
import org.koitharu.kotatsu.local.data.index.LocalMangaIndex
import org.koitharu.kotatsu.local.data.input.LocalMangaParser
import org.koitharu.kotatsu.local.data.output.LocalMangaDirOutput
import org.koitharu.kotatsu.local.data.importer.SingleMangaImporter
import org.koitharu.kotatsu.bookmarks.domain.BookmarksRepository
import kotlinx.coroutines.flow.first
import org.koitharu.kotatsu.stats.ui.StatsActivity
import org.koitharu.kotatsu.settings.SettingsActivity
import org.koitharu.kotatsu.stats.ui.sheet.MangaStatsSheet
import org.koitharu.kotatsu.reader.ui.ReaderActivity
import org.koitharu.kotatsu.core.nav.router
import java.io.File
import java.time.LocalDate
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.koitharu.kotatsu.SampleData
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class EpubStatisticsIntegrationTest {

	@get:Rule val hiltRule = HiltAndroidRule(this)
	@get:Rule val emulatorStateRule = org.koitharu.kotatsu.EmulatorTestState.rule
	@Inject lateinit var novels: NovelLibraryRepository
	@Inject lateinit var database: MangaDatabase
	@Inject lateinit var statistics: StatsRepository
	@Inject lateinit var history: HistoryRepository
	@Inject lateinit var settings: AppSettings
	@Inject lateinit var localManga: LocalMangaRepository
	@Inject lateinit var localMangaIndex: LocalMangaIndex
	@Inject lateinit var localMangaImporter: SingleMangaImporter
	@Inject lateinit var bookmarks: BookmarksRepository
	@Inject lateinit var readingPace: ReadingPaceRepository
	@Inject lateinit var achievements: ReadingAchievementRepository
	@Inject lateinit var workerFactory: HiltWorkerFactory

	private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
	private val testDriver: TestDriver? get() = sharedTestDriver

	private fun ensureWorkManagerInitialized() {
		synchronized(EpubStatisticsIntegrationTest::class.java) {
			if (sharedTestDriver == null) {
				WorkManagerTestInitHelper.initializeTestWorkManager(
					context,
					Configuration.Builder().setWorkerFactory(workerFactory).build(),
				)
				sharedTestDriver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(context))
			}
		}
	}

	private fun grantNotificationPermissionForCurrentUser() {
		val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
		val currentUser = automation.executeShellCommand("am get-current-user")
			.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText().trim() }
		automation.executeShellCommand(
			"pm grant --user $currentUser ${context.packageName} android.permission.POST_NOTIFICATIONS",
		).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
		assertEquals("Notification permission granted in the active emulator profile",
			android.content.pm.PackageManager.PERMISSION_GRANTED,
			context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS))
		assertTrue("App-wide notifications enabled in the active emulator profile",
			NotificationManagerCompat.from(context).areNotificationsEnabled())
	}

	companion object {
		@Volatile private var sharedTestDriver: TestDriver? = null
	}

	@Test fun periodicSchedulerCreatesOneWorkerUpdatesAndCancelsIt(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val manager = WorkManager.getInstance(context)
		val settings = ReadingCompanionSettings(context)
		val oldPreferences = PreferenceManager.getDefaultSharedPreferences(context).all.toMap()
		val previousEnabled = settings.enabled
		try {
			manager.cancelUniqueWork(ReadingCompanionWorker.WORK_NAME).result.get(10, TimeUnit.SECONDS)
			settings.enabled = true
			settings.enabledDays = setOf(LocalDate.now().dayOfWeek, LocalDate.now().plusDays(1).dayOfWeek)
			settings.reminderTime = LocalTime.now().plusHours(3)
			ReadingCompanionScheduler.reschedule(context)
			val first = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
			assertEquals("Enabling settings schedules one unique periodic worker", 1, first.count { it.state == WorkInfo.State.ENQUEUED })
			settings.reminderTime = LocalTime.now().plusHours(4)
			ReadingCompanionScheduler.reschedule(context)
			ReadingCompanionScheduler.reschedule(context)
			val updated = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
			assertEquals("Changing reminder time and repeated startup keep one unique schedule", 1,
				updated.count { it.state == WorkInfo.State.ENQUEUED })
			settings.enabledDays = setOf(LocalDate.now().plusDays(1).dayOfWeek)
			ReadingCompanionScheduler.reschedule(context)
			assertEquals("Changing reminder days keeps one unique periodic request", 1,
				manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS).count { !it.state.isFinished })
			ReadingCompanionSnoozeReceiver().onReceive(context, Intent())
			assertEquals("Snooze receiver enqueues one bounded unique request", 1,
				manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).get(10, TimeUnit.SECONDS).count { it.state == WorkInfo.State.ENQUEUED })
			settings.enabled = false
			ReadingCompanionScheduler.reschedule(context)
			assertTrue(manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS).none { it.state == WorkInfo.State.ENQUEUED })
			assertTrue(manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).get(10, TimeUnit.SECONDS).none { it.state == WorkInfo.State.ENQUEUED })
		} finally {
			PreferenceManager.getDefaultSharedPreferences(context).edit().clear().also { edit -> oldPreferences.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} } }.commit()
			if (previousEnabled) ReadingCompanionScheduler.reschedule(context)
			else manager.cancelUniqueWork(ReadingCompanionWorker.WORK_NAME).result.get(10, TimeUnit.SECONDS)
		}
	}

	@Test fun readingCompanionSettingsCreateViewBeforeLoadingGoalProgress(): Unit = runBlocking {
		hiltRule.inject()
		clearNotificationShadeForScreenshot()
		val scenario: ActivityScenario<SettingsActivity> = ActivityScenario.launch(Intent(context, SettingsActivity::class.java))
		scenario.use {
			it.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar collapse")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			SystemClock.sleep(700L)
			it.onActivity { activity ->
				activity.openFragment(ReadingCompanionSettingsFragment::class.java, null, true)
				activity.supportFragmentManager.executePendingTransactions()
				val fragment = activity.supportFragmentManager.findFragmentById(org.koitharu.kotatsu.R.id.container)
					as? ReadingCompanionSettingsFragment
				assertTrue("Reading Companion settings fragment is visible", fragment?.view != null)
				assertTrue("Existing companion controls are present", fragment?.preferenceScreen
					?.findPreference<androidx.preference.Preference>("reading_companion_enabled") != null)
				val expectedKeys = listOf(
					"reading_companion_continue_enabled", "reading_companion_near_completion_enabled",
					"reading_companion_backlog_enabled", "reading_companion_goal_enabled",
					"reading_companion_inactivity_enabled", "reading_companion_milestones_enabled",
					"reading_companion_completion_enabled", "reading_companion_series_continuation_enabled",
					"reading_companion_daily_goal_achievement_enabled", "reading_companion_weekly_goal_achievement_enabled",
					"reading_companion_monthly_goal_achievement_enabled", "reading_companion_streaks_enabled",
					"reading_companion_weekly_recap_enabled", "reading_companion_show_title",
					"reading_companion_show_cover", "reading_companion_hide_lock_screen", "reading_companion_explicit",
				)
				expectedKeys.forEach { key ->
					assertTrue("Native settings control is present: $key",
						fragment?.preferenceScreen?.findPreference<androidx.preference.Preference>(key) != null)
				}
			}
			SystemClock.sleep(700L)
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar collapse")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			SystemClock.sleep(500L)
			it.onActivity { activity ->
				val fragment = activity.supportFragmentManager.findFragmentById(org.koitharu.kotatsu.R.id.container)
					as? ReadingCompanionSettingsFragment
				assertTrue("Reading Companion fragment remains visible", fragment?.isVisible == true && fragment.view?.isShown == true)
				assertTrue("Settings activity has window focus", activity.hasWindowFocus())
				val firstSetting = checkNotNull(fragment?.preferenceScreen
					?.findPreference<androidx.preference.Preference>("reading_companion_enabled"))
				assertEquals(context.getString(org.koitharu.kotatsu.R.string.reading_companion_enable), firstSetting.title)
			}
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
				"screencap -p /sdcard/roveli-reading-companion-settings-2063.png",
			).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
		}
	}

	@Test fun readingCompanionSettingsPersistAndRescheduleProductionWorkers(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		grantNotificationPermissionForCurrentUser()
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val oldPreferences = preferences.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val companionSettings = ReadingCompanionSettings(context)
		val manager = WorkManager.getInstance(context)
		assertTrue("Notification permission must be pre-granted by the emulator",
			androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
		var scenario: ActivityScenario<SettingsActivity>? = null
		try {
			preferences.edit().putBoolean("reading_companion_enabled", false)
				.putBoolean("reading_companion_weekly_recap_enabled", false).commit()
			ReadingCompanionScheduler.reschedule(context)
			companionSettings.enabledDays = DayOfWeek.entries.toSet()
			companionSettings.reminderTime = LocalTime.now().plusMinutes(10)
			companionSettings.weeklyRecapDay = DayOfWeek.SUNDAY
			companionSettings.weeklyRecapTime = LocalTime.of(20, 0)
			val activeScenario = ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java))
			scenario = activeScenario
			activeScenario.onActivity { activity ->
				activity.openFragment(ReadingCompanionSettingsFragment::class.java, null, true)
				activity.supportFragmentManager.executePendingTransactions()
				val fragment = checkNotNull(activity.supportFragmentManager.findFragmentById(org.koitharu.kotatsu.R.id.container)
					as? ReadingCompanionSettingsFragment)
				checkNotNull(fragment.preferenceScreen.findPreference<androidx.preference.SwitchPreferenceCompat>("reading_companion_enabled")).performClick()
				checkNotNull(fragment.preferenceScreen.findPreference<androidx.preference.SwitchPreferenceCompat>("reading_companion_weekly_recap_enabled")).performClick()
			}
			assertTrue("Native enable control persists companion setting", companionSettings.enabled)
			assertTrue("Native recap control persists recap setting", companionSettings.weeklyRecapEnabled)
			val dailyDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
			var daily = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
			while (daily.none { !it.state.isFinished } && SystemClock.elapsedRealtime() < dailyDeadline) {
				SystemClock.sleep(100L)
				daily = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME).get(10, TimeUnit.SECONDS)
			}
			assertTrue("Enabling from native settings schedules the production daily worker", daily.any { !it.state.isFinished })
			val recapDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
			var recap = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME).get(10, TimeUnit.SECONDS)
			while (recap.none { !it.state.isFinished } && SystemClock.elapsedRealtime() < recapDeadline) {
				SystemClock.sleep(100L)
				recap = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME).get(10, TimeUnit.SECONDS)
			}
			assertTrue("Enabling weekly recap from native settings schedules its production worker", recap.any { !it.state.isFinished })
			activeScenario.recreate()
			SystemClock.sleep(300L)
			activeScenario.onActivity { activity ->
				val fragment = activity.supportFragmentManager.findFragmentById(org.koitharu.kotatsu.R.id.container)
					as? ReadingCompanionSettingsFragment
				assertTrue("Companion preference reloads enabled from persistent settings",
					fragment?.preferenceScreen?.findPreference<androidx.preference.SwitchPreferenceCompat>("reading_companion_enabled")?.isChecked == true)
				assertTrue("Recap preference reloads enabled from persistent settings",
					fragment?.preferenceScreen?.findPreference<androidx.preference.SwitchPreferenceCompat>("reading_companion_weekly_recap_enabled")?.isChecked == true)
				checkNotNull(fragment?.preferenceScreen?.findPreference<androidx.preference.SwitchPreferenceCompat>("reading_companion_enabled")).performClick()
			}
			assertFalse("Native disable control persists companion setting", companionSettings.enabled)
			val cancelDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
			var dailyActive = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME)
				.get(10, TimeUnit.SECONDS).any { !it.state.isFinished }
			var recapActive = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME)
				.get(10, TimeUnit.SECONDS).any { !it.state.isFinished }
			while ((dailyActive || recapActive) && SystemClock.elapsedRealtime() < cancelDeadline) {
				SystemClock.sleep(100L)
				dailyActive = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME)
					.get(10, TimeUnit.SECONDS).any { !it.state.isFinished }
				recapActive = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.RECAP_WORK_NAME)
					.get(10, TimeUnit.SECONDS).any { !it.state.isFinished }
			}
			assertFalse("Disabling cancels the daily worker", dailyActive)
			assertFalse("Disabling cancels the weekly recap worker", recapActive)
		} finally {
			scenario?.close()
			fun restore(prefs: android.content.SharedPreferences, values: Map<String, *>) {
				val editor = prefs.edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore(delivery, oldDelivery)
			restore(preferences, oldPreferences)
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun productionWeeklyRecapDeliversOnConfiguredScheduleAndDeduplicatesPeriod(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		grantNotificationPermissionForCurrentUser()
		clearNotificationShadeForScreenshot()
		assertTrue("Weekly recap integration requires notification permission pre-granted on emulator",
			context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val settings = ReadingCompanionSettings(context)
		val manager = WorkManager.getInstance(context)
		val ids = mutableListOf<java.util.UUID>()
		val zone = ZoneId.systemDefault()
		val recapAt = java.time.ZonedDateTime.now(zone).plusYears(1)
			.with(DayOfWeek.MONDAY).withHour(12).withMinute(0).withSecond(0).withNano(0)
		val now = recapAt.toInstant().toEpochMilli()
		val recapFixture = File(context.cacheDir, "recap comparison ${System.nanoTime()}.epub")
		val recapBookId = novels.importEpubBook(Uri.fromFile(recapFixture.apply { writeEpub(this, "Recap comparison fixture") }))
		val recapManga = novels.mangaForBookId(recapBookId)
		try {
			ReadingCompanionClock.setForTest(now)
			settings.enabled = true
			settings.enabledDays = emptySet()
			settings.weeklyRecapEnabled = true
			settings.weeklyRecapDay = DayOfWeek.MONDAY
			settings.weeklyRecapTime = LocalTime.of(11, 59)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			delivery.edit().remove("lastWeeklyRecapPeriod").commit()
			settings.lastNotifiedAt = 0L
			settings.maxPerDay = 5
			settings.minimumIntervalHours = 1
			defaults.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, false).commit()
			val week = LocalDate.ofInstant(Instant.ofEpochMilli(now), zone).with(DayOfWeek.MONDAY)
			val expectedPeriod = "${week}_${week.plusDays(6)}"
			delivery.edit().putInt("count_$week", 0).commit()

			suspend fun runProductionWorker(): WorkInfo {
				val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
				ids += request.id
				manager.enqueue(request).result.get(10, TimeUnit.SECONDS)
				val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
				var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
					SystemClock.sleep(50L)
					info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				}
				return info
			}

			assertEquals(WorkInfo.State.SUCCEEDED, runProductionWorker().state)
			val notification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
				?: throw AssertionError("Due recap was not delivered by production worker")
			assertEquals(ReadingCompanionWorker.CHANNEL_RECAP, notification.notification.channelId)
			assertTrue("Recap uses native recap heading", notification.notification.extras
				.getCharSequence(android.app.Notification.EXTRA_TITLE).toString().contains("week", ignoreCase = true))
			assertTrue("Recap body summarizes the configured week", notification.notification.extras
				.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString().contains("This week so far"))
			assertTrue("No-activity recap explains the missing comparison", notification.notification.extras
				.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString().contains("No previous-week comparison available"))
			assertEquals("Delivered recap period persists for deduplication", expectedPeriod, settings.lastWeeklyRecapPeriod)
			val recapTitle = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString()
			val recapBody = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar expand-notifications")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			awaitNotificationShadeText(listOf(recapTitle, "This week so far"))
			SystemClock.sleep(500L)
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
				"screencap -p /sdcard/roveli-weekly-recap-2063.png",
			).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar collapse")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			settings.lastNotifiedAt = 0L
			val previousWeekStart = week.minusWeeks(1).atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
			novels.recordHistory(novels.store.open(recapBookId), 0, 0f, recordedAt = previousWeekStart, restore = true)
			database.getStatsDao().addDuration(recapManga.id, previousWeekStart, TimeUnit.MINUTES.toMillis(60))
			delivery.edit().putString("lastWeeklyRecapPeriod", "").commit()
			assertEquals(WorkInfo.State.SUCCEEDED, runProductionWorker().state)
			val comparison = NotificationManagerCompat.from(context).activeNotifications
				.single { it.tag == "reading-companion" && it.id == 2056 }.notification
				.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Production recap compares zero current-week minutes with the previous week: $comparison",
				comparison.contains("-100% versus last week"))
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			settings.lastNotifiedAt = 0L
			assertEquals(WorkInfo.State.SUCCEEDED, runProductionWorker().state)
			assertTrue("The same recap period is not delivered twice", NotificationManagerCompat.from(context).activeNotifications
				.none { it.tag == "reading-companion" && it.id == 2056 })
		} finally {
			ReadingCompanionClock.setForTest(null)
			ids.forEach { manager.cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(recapManga.id))
			novels.permanentlyDeleteRecord(recapManga)
			novels.store.delete(recapBookId)
			recapFixture.delete()
			fun restore(prefs: android.content.SharedPreferences, values: Map<String, *>) {
				val editor = prefs.edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore(delivery, oldDelivery)
			restore(defaults, oldDefaults)
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun productionWorkerDeliversMilestoneCompletionWeeklyMonthlyAndStreakEvents(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		grantNotificationPermissionForCurrentUser()
		clearNotificationShadeForScreenshot()
		assertTrue("Achievement integration requires notification permission pre-granted on emulator",
			context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val settings = ReadingCompanionSettings(context)
		val manager = WorkManager.getInstance(context)
		val ids = mutableListOf<java.util.UUID>()
		val now = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(4)
		val zone = ZoneId.systemDefault()
		val localNow = Instant.ofEpochMilli(now).atZone(zone)
		val date = localNow.toLocalDate()
		val types = listOf(
			Triple("PROGRESS", "reading_companion_milestones_enabled", "The Glass Archive" to "50%"),
			Triple("BOOK_COMPLETED", "reading_companion_completion_enabled", "The Glass Archive" to "finished"),
			Triple("DAILY_GOAL", "reading_companion_daily_goal_achievement_enabled", "daily" to "goal"),
			Triple("WEEKLY_GOAL", "reading_companion_weekly_goal_achievement_enabled", "weekly reading goal" to "reached"),
			Triple("MONTHLY_GOAL", "reading_companion_monthly_goal_achievement_enabled", "monthly book goal" to "reached"),
			Triple("STREAK", "reading_companion_streaks_enabled", "7" to "days"),
		)
		val fixtureIds = types.indices.map { "companion-integration:${System.nanoTime()}:$it" }.toMutableList()
		try {
			ReadingCompanionClock.setForTest(now)
			defaults.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, false).commit()
			settings.enabled = true
			settings.enabledDays = setOf(date.dayOfWeek)
			settings.reminderTime = localNow.toLocalTime().minusMinutes(1)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.maxPerDay = 5
			settings.minimumIntervalHours = 1
			settings.continueEnabled = false
			settings.nearCompletionEnabled = false
			settings.backlogEnabled = false
			settings.goalEnabled = false
			settings.inactivityEnabled = false
			settings.seriesContinuationEnabled = false
			settings.dailyGoalAchievementEnabled = false
			settings.weeklyGoalAchievementEnabled = false
			settings.monthlyGoalAchievementEnabled = false
			settings.streaksEnabled = false
			settings.milestonesEnabled = false
			settings.completionEnabled = false
			settings.weeklyRecapEnabled = false
			settings.showTitle = true
			val dao = database.getReadingAchievementDao()
			fixtureIds.forEachIndexed { index, eventId ->
				dao.insertIfNew(ReadingAchievementEntity(
					eventId = eventId,
					type = types[index].first,
					titleId = null,
					title = "The Glass Archive",
					contentType = "EPUB",
					periodKey = date.toString(),
					progressPercent = if (types[index].first == "STREAK") 7 else 50,
					createdAt = now,
					expiresAt = now + TimeUnit.DAYS.toMillis(2),
				))
			}
			for (index in types.indices) {
				val (type, preferenceKey, expectation) = types[index]
				settings.milestonesEnabled = preferenceKey == "reading_companion_milestones_enabled"
				settings.completionEnabled = preferenceKey == "reading_companion_completion_enabled"
				settings.dailyGoalAchievementEnabled = preferenceKey == "reading_companion_daily_goal_achievement_enabled"
				settings.weeklyGoalAchievementEnabled = preferenceKey == "reading_companion_weekly_goal_achievement_enabled"
				settings.monthlyGoalAchievementEnabled = preferenceKey == "reading_companion_monthly_goal_achievement_enabled"
				settings.streaksEnabled = preferenceKey == "reading_companion_streaks_enabled"
				settings.lastNotifiedAt = 0L
				delivery.edit().putInt("count_$date", 0).commit()
				NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
				val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
				ids += request.id
				manager.enqueue(request).result.get(10, TimeUnit.SECONDS)
				val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
				var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
					SystemClock.sleep(50L)
					info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				}
				assertEquals("Production $type worker completes", WorkInfo.State.SUCCEEDED, info.state)
				val notification = NotificationManagerCompat.from(context).activeNotifications
					.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
					?: throw AssertionError("Production worker did not deliver $type")
				assertEquals("$type uses the achievement notification channel", ReadingCompanionWorker.CHANNEL_ACHIEVEMENTS, notification.notification.channelId)
				val body = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
				assertTrue("$type uses its production body: $body", body.contains(expectation.first, ignoreCase = true) && body.contains(expectation.second, ignoreCase = true))
				assertEquals("$type is durably marked delivered", ReadingAchievementEntity.DELIVERED,
					dao.find(fixtureIds[index])?.deliveryState)
				InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar expand-notifications")
					.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
				awaitNotificationShadeText(listOf(
					notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(), body,
				))
				SystemClock.sleep(300L)
				InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
					"screencap -p /sdcard/roveli-achievement-${type.lowercase()}-2063.png",
				).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
				InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar collapse")
					.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			}
			val expiredEventId = "companion-integration:${System.nanoTime()}:expired"
			fixtureIds += expiredEventId
			dao.insertIfNew(ReadingAchievementEntity(
				eventId = expiredEventId,
				type = "PROGRESS",
				titleId = null,
				title = "Expired disposable title",
				contentType = "EPUB",
				periodKey = date.toString(),
				progressPercent = 50,
				createdAt = now - TimeUnit.DAYS.toMillis(4),
				expiresAt = now - 1,
			))
			settings.streaksEnabled = false
			settings.milestonesEnabled = true
			settings.lastNotifiedAt = 0L
			delivery.edit().putInt("count_$date", 0).commit()
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			val expiryRequest = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			ids += expiryRequest.id
			manager.enqueue(expiryRequest).result.get(10, TimeUnit.SECONDS)
			val expiryDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
			var expiryInfo = checkNotNull(manager.getWorkInfoById(expiryRequest.id).get(10, TimeUnit.SECONDS))
			while (!expiryInfo.state.isFinished && SystemClock.elapsedRealtime() < expiryDeadline) {
				SystemClock.sleep(50L)
				expiryInfo = checkNotNull(manager.getWorkInfoById(expiryRequest.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals("Worker handles only a stale event without failure", WorkInfo.State.SUCCEEDED, expiryInfo.state)
			assertTrue("Expired achievement is excluded from production notification delivery", NotificationManagerCompat.from(context).activeNotifications
				.none { it.tag == "reading-companion" && it.id == 2056 })
			assertEquals("Expired event remains pending for history without being surfaced", ReadingAchievementEntity.PENDING,
				dao.find(expiredEventId)?.deliveryState)
		} finally {
			ReadingCompanionClock.setForTest(null)
			fixtureIds.forEach { database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE event_id = ?", arrayOf(it)) }
			ids.forEach { manager.cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			fun restore(prefs: android.content.SharedPreferences, values: Map<String, *>) {
				val editor = prefs.edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore(delivery, oldDelivery)
			restore(defaults, oldDefaults)
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun workerSuppressionLeavesCountersAndTemplateHistoryUntouched(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val manager = WorkManager.getInstance(context)
		val settings = ReadingCompanionSettings(context)
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val zone = ZoneId.systemDefault()
		val today = LocalDate.now(zone)
		val countKey = "count_$today"
		val workerIds = mutableListOf<java.util.UUID>()
		fun restorePreferences(name: String, previous: Map<String, *>) {
			val editor = context.getSharedPreferences(name, 0).edit().clear()
			previous.forEach { (key, value) -> when (value) {
				is String -> editor.putString(key, value)
				is Int -> editor.putInt(key, value)
				is Long -> editor.putLong(key, value)
				is Float -> editor.putFloat(key, value)
				is Boolean -> editor.putBoolean(key, value)
				is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			editor.commit()
		}
		suspend fun runOneShot(): WorkInfo {
			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerIds += request.id
			manager.enqueue(request).result.get(10, TimeUnit.SECONDS)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(20)
			var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(50)
				info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			}
			return info
		}
		fun assertSuppressedState(count: Int, templates: List<String>) {
			assertEquals(count, delivery.getInt(countKey, 0))
			assertEquals(templates, settings.recentTemplates)
		}
		try {
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			settings.enabled = false
			settings.reminderTime = LocalTime.now(zone).minusMinutes(1)
			settings.enabledDays = setOf(today.dayOfWeek)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.maxPerDay = 2
			settings.minimumIntervalHours = 1
			settings.continueEnabled = true
			settings.backlogEnabled = true
			settings.goalEnabled = false
			settings.inactivityEnabled = false
			settings.recentTemplates = listOf("preserved template")
			delivery.edit().putLong("lastNotifiedAt", 0L).putInt(countKey, 0).commit()
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))

			settings.enabled = true
			settings.reminderTime = LocalTime.now(zone).plusHours(1)
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))

			settings.reminderTime = LocalTime.now(zone).minusMinutes(1)
			settings.quietStart = LocalTime.now(zone).minusMinutes(1)
			settings.quietEnd = LocalTime.now(zone).plusMinutes(1)
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))

			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.enabledDays = setOf(today.plusDays(1).dayOfWeek)
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))

			settings.enabledDays = setOf(today.dayOfWeek)
			delivery.edit().putLong("lastNotifiedAt", System.currentTimeMillis()).commit()
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))

			delivery.edit().putLong("lastNotifiedAt", 0L).putInt(countKey, settings.maxPerDay).commit()
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(2, listOf("preserved template"))

			delivery.edit().putInt(countKey, 0).commit()
			settings.continueEnabled = false
			settings.backlogEnabled = false
			settings.goalEnabled = false
			settings.inactivityEnabled = false
			assertEquals(WorkInfo.State.SUCCEEDED, runOneShot().state)
			assertSuppressedState(0, listOf("preserved template"))
		} finally {
			workerIds.forEach { manager.cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			restorePreferences("reading-companion-delivery", oldDelivery)
			defaults.edit().clear().commit()
			restorePreferences("${context.packageName}_preferences", oldDefaults)
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun workerSuppressesDeliveryWhenNotificationPermissionIsDenied(): Unit = runBlocking {
		assumeFalse("Run with POST_NOTIFICATIONS denied before instrumentation starts",
			android.os.Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val settings = ReadingCompanionSettings(context)
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val today = LocalDate.now()
		val countKey = "count_$today"
		val oldTemplates = settings.recentTemplates
		val oldCount = delivery.getInt(countKey, 0)
		val oldLastNotifiedAt = delivery.getLong("lastNotifiedAt", 0L)
		val workManager = WorkManager.getInstance(context)
		var workerId: java.util.UUID? = null
		try {
			settings.enabled = true
			settings.reminderTime = LocalTime.now().minusMinutes(1)
			settings.enabledDays = setOf(today.dayOfWeek)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.minimumIntervalHours = 0
			settings.continueEnabled = true
			settings.recentTemplates = listOf("permission-preserved")
			delivery.edit().putInt(countKey, 0).putLong("lastNotifiedAt", 0L).commit()
			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerId = request.id
			workManager.enqueue(request).result.get(10, TimeUnit.SECONDS)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(20)
			var info = checkNotNull(workManager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(50L)
				info = checkNotNull(workManager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals(WorkInfo.State.SUCCEEDED, info.state)
			assertEquals(0, delivery.getInt(countKey, 0))
			assertEquals(listOf("permission-preserved"), settings.recentTemplates)
			assertEquals(0L, delivery.getLong("lastNotifiedAt", 0L))
			assertTrue(NotificationManagerCompat.from(context).activeNotifications.none { it.tag == "reading-companion" })
		} finally {
			workerId?.let { workManager.cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			settings.recentTemplates = oldTemplates
			delivery.edit().putInt(countKey, oldCount).putLong("lastNotifiedAt", oldLastNotifiedAt).commit()
			defaults.edit().clear().commit()
			oldDefaults.forEach { (key, value) -> when (value) {
				is String -> defaults.edit().putString(key, value).apply(); is Int -> defaults.edit().putInt(key, value).apply()
				is Long -> defaults.edit().putLong(key, value).apply(); is Float -> defaults.edit().putFloat(key, value).apply()
				is Boolean -> defaults.edit().putBoolean(key, value).apply(); is Set<*> -> defaults.edit().putStringSet(key, value.filterIsInstance<String>().toSet()).apply()
			} }
			delivery.edit().clear().commit()
			oldDelivery.forEach { (key, value) -> when (value) {
				is String -> delivery.edit().putString(key, value).apply(); is Int -> delivery.edit().putInt(key, value).apply()
				is Long -> delivery.edit().putLong(key, value).apply(); is Float -> delivery.edit().putFloat(key, value).apply()
				is Boolean -> delivery.edit().putBoolean(key, value).apply(); is Set<*> -> delivery.edit().putStringSet(key, value.filterIsInstance<String>().toSet()).apply()
			} }
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun notificationTextUsesNaturalLocalizedDurationAndPreservesUnicodeTitle() {
		val title = "Golden Son — café & ‘the TBR’"
		val body = ReadingCompanionText.continueReading(context, .6f, title,
			org.koitharu.kotatsu.readingcompanion.PaceEstimate(120_000L, 1))
		assertEquals("You’re 60% through $title. About 2 minutes of reading remain. At your usual pace, you could finish within a day.", body)
	}

	@Test fun productionWorkerPublishesChapterScopedLocalComicEstimate(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		clearNotificationShadeForScreenshot()
		val fixture = File(context.cacheDir, "Roveli disposable comic ${System.nanoTime()}.cbz")
		val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaultPreferences = defaultPreferences.all.toMap()
		val deliveryPreferences = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDeliveryPreferences = deliveryPreferences.all.toMap()
		val pacePreferences = context.getSharedPreferences("reading-pace-measurements", 0)
		val oldPacePreferences = pacePreferences.all.toMap()
		val companionSettings = ReadingCompanionSettings(context)
		var manga: org.koitharu.kotatsu.parsers.model.Manga? = null
		var localFile: File? = null
		val workerId = mutableListOf<java.util.UUID>()
		var allPaceSamples = emptyList<Long>()
		try {
			grantNotificationPermissionForCurrentUser()
			defaultPreferences.edit()
				.putBoolean(AppSettings.KEY_STATS_ENABLED, true)
				.putBoolean(AppSettings.KEY_INCOGNITO_MODE, false)
				.commit()
			defaultPreferences.edit()
				.putBoolean(AppSettings.KEY_READER_DOUBLE_PAGES, false)
				.putBoolean(AppSettings.KEY_READER_MODE_DETECT, false)
				.putString(AppSettings.KEY_READER_MODE, org.koitharu.kotatsu.core.prefs.ReaderMode.STANDARD.name)
				.commit()
			writeComic(fixture, pageCount = 7)
			val imported = localMangaImporter.import(Uri.fromFile(fixture))
			manga = localManga.getDetails(imported.manga)
			localFile = File(Uri.parse(manga!!.url).path!!)
			val comic = manga!!
			val chapter = checkNotNull(comic.chapters?.singleOrNull()) { "Fixture should parse as one chapter" }
			history.addOrUpdate(comic, chapter.id, page = 0, scroll = 0, percent = 0f, force = true, notifyTracking = false)
			ActivityScenario.launch<ReaderActivity>(ReaderIntent.Builder(context).manga(comic).build().intent).use { scenario ->
				SystemClock.sleep(6_000L)
				for (page in 1..6) {
					scenario.onActivity { activity ->
						val managerField = ReaderActivity::class.java.getDeclaredField("readerManager").apply { isAccessible = true }
						val manager = managerField.get(activity) as org.koitharu.kotatsu.reader.ui.ReaderManager
						checkNotNull(manager.currentReader).switchPageTo(page, false)
					}
					var actualPage = -1
					val pageDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
					while (actualPage != page && SystemClock.elapsedRealtime() < pageDeadline) {
						scenario.onActivity { actualPage = awaitMangaReaderState(it).page }
						if (actualPage != page) SystemClock.sleep(100L)
					}
					assertEquals("Actual reader navigates to comic page $page", page, actualPage)
					// StatsCollector samples only forward transitions held for at least two seconds.
					// Start that interval after the UI confirms the page change, then wait for its
					// asynchronous repository write rather than assuming it completed during a fixed delay.
					SystemClock.sleep(10_000L)
					val sampleDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(15)
					while (readingPace.mangaMillisPerPage(comic.id).size < page &&
						SystemClock.elapsedRealtime() < sampleDeadline) {
						SystemClock.sleep(100L)
					}
				}
				val measuredSamples = readingPace.mangaMillisPerPage(comic.id)
				assertTrue("Real reader page transitions create measured pace samples: $measuredSamples", measuredSamples.size >= 3)
				scenario.onActivity { it.switchPageTo(5) }
				SystemClock.sleep(250L)
				scenario.onActivity { it.switchPageTo(6) }
				SystemClock.sleep(500L)
				assertEquals("Backward and rapid page movement do not add pace", measuredSamples, readingPace.mangaMillisPerPage(comic.id))
				// The worker should use only timings produced by these real reader transitions.
				allPaceSamples = measuredSamples
				assertNotNull("Production estimate accepts real forward page timings: $allPaceSamples",
					ReadingCompanionPolicy.robustMean(allPaceSamples, 1_000L, 300_000L))
				scenario.onActivity { defaultPreferences.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, false).commit() }
			}
			database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(comic.id))
			assertEquals("Reader publishes the fixture's actual page count", 7, readingPace.knownChapterPageCount(comic.id, chapter.id))
			val testNow = java.time.ZonedDateTime.now(ZoneId.systemDefault())
				.plusDays(30).withHour(12).withMinute(0).withSecond(0).withNano(0).toInstant().toEpochMilli()
			history.addOrUpdate(
				comic, chapter.id, page = 5, scroll = 0, percent = .7f, force = true,
				recordedAt = testNow + TimeUnit.MINUTES.toMillis(1), notifyTracking = false,
			)
			// Earlier versions of this instrumentation fixture left soft-deleted test sessions
			// behind. Remove only rows whose disposable fixture titles are explicitly identifiable.
			database.openHelper.writableDatabase.execSQL(
				"DELETE FROM stats WHERE manga_id IN (SELECT manga_id FROM manga WHERE title LIKE 'Statistics reader flow %' OR title LIKE 'Measured EPUB reader flow %')",
			)

			ReadingCompanionClock.setForTest(testNow)
			val zone = ZoneId.systemDefault()
			val testLocalNow = java.time.Instant.ofEpochMilli(testNow).atZone(zone)
			val testDayStart = testLocalNow.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
			val testSessions = database.getStatsDao().findDashboardSessions(testDayStart, testNow + TimeUnit.MINUTES.toMillis(2), emptySet())
			assertTrue("Disposable comic delivery window has no unrelated recent reading sessions: $testSessions", testSessions.none {
				it.startedAt + it.duration >= testNow - TimeUnit.HOURS.toMillis(1)
			})
			val testDay = testLocalNow.toLocalDate()
			companionSettings.enabled = true
			companionSettings.enabledDays = setOf(testDay.dayOfWeek)
			companionSettings.reminderTime = testLocalNow.toLocalTime().plusMinutes(1)
			companionSettings.quietStart = LocalTime.MIDNIGHT
			companionSettings.quietEnd = LocalTime.MIDNIGHT
			companionSettings.dailyGoalMinutes = 0
			companionSettings.weeklyGoalMinutes = 0
			companionSettings.monthlyBookGoal = 0
			companionSettings.inactivityEnabled = false
			companionSettings.continueEnabled = true
			companionSettings.nearCompletionEnabled = false
			companionSettings.backlogEnabled = false
			companionSettings.goalEnabled = false
			companionSettings.milestonesEnabled = false
			companionSettings.completionEnabled = false
			companionSettings.seriesContinuationEnabled = false
			companionSettings.dailyGoalAchievementEnabled = false
			companionSettings.weeklyGoalAchievementEnabled = false
			companionSettings.monthlyGoalAchievementEnabled = false
			companionSettings.streaksEnabled = false
			companionSettings.weeklyRecapEnabled = false
			companionSettings.showTitle = true
			companionSettings.maxPerDay = 2
			companionSettings.minimumIntervalHours = 1
			companionSettings.snoozeMinutes = 30
			companionSettings.lastNotifiedAt = 0L
			deliveryPreferences.edit().putInt("count_$testDay", 0).commit()

			ReadingCompanionScheduler.reschedule(context)
			val manager = WorkManager.getInstance(context)
			val periodic = manager.getWorkInfosForUniqueWork(ReadingCompanionWorker.WORK_NAME)
				.get(10, TimeUnit.SECONDS).single { !it.state.isFinished }
			assertEquals("Settings schedule the production periodic reminder", WorkInfo.State.ENQUEUED,
				checkNotNull(manager.getWorkInfoById(periodic.id).get(10, TimeUnit.SECONDS)).state)
			ReadingCompanionClock.setForTest(testNow + TimeUnit.MINUTES.toMillis(2))
			// Keep the production schedule assertion separate from the production worker execution.
			// WorkManager's TestDriver does not reliably trigger periodic requests after other test
			// classes have advanced its virtual clock, while a one-time request executes the same
			// worker and policy without changing the scheduled periodic work.
			val deliveryRequest = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerId += deliveryRequest.id
			manager.enqueue(deliveryRequest).result.get(10, TimeUnit.SECONDS)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(60)
			var periodicInfo = checkNotNull(manager.getWorkInfoById(periodic.id).get(10, TimeUnit.SECONDS))
			var deliveryInfo = checkNotNull(manager.getWorkInfoById(deliveryRequest.id).get(10, TimeUnit.SECONDS))
			var observedNotification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			while ((observedNotification == null || !deliveryInfo.state.isFinished) && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(100L)
				periodicInfo = checkNotNull(manager.getWorkInfoById(periodic.id).get(10, TimeUnit.SECONDS))
				deliveryInfo = checkNotNull(manager.getWorkInfoById(deliveryRequest.id).get(10, TimeUnit.SECONDS))
				observedNotification = NotificationManagerCompat.from(context).activeNotifications
					.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			}
			assertEquals("Scheduler-created periodic work remains scheduled after controlled execution", WorkInfo.State.ENQUEUED, periodicInfo.state)
			assertEquals("Production worker runs through an immediate WorkManager request", WorkInfo.State.SUCCEEDED, deliveryInfo.state)
			val notification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
				?: throw AssertionError("Scheduler-created periodic worker did not publish the comic estimate; work=$periodicInfo, permission=${androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS)}, enabled=${NotificationManagerCompat.from(context).areNotificationsEnabled()}, clock=${ReadingCompanionClock.nowMillis()}, settingsEnabled=${companionSettings.enabled}, lastNotifiedAt=${companionSettings.lastNotifiedAt}")
			val body = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Production worker shows the comic title '${comic.title}': $body", body.contains(comic.title))
			assertTrue("Production worker uses chapter page count: $body", body.contains("Chapter progress: page 6 of 7."))
			assertTrue("Estimate is scoped to remaining chapter pages: $body", body.contains("1 page remains in this chapter."))
			assertTrue("Estimate uses measured chapter pace: $body; samples=$allPaceSamples",
				body.contains("About 1 minute of reading remains."))
			assertTrue("Unknown whole-title length is not fabricated: $body", !body.contains("finish within a day") && !body.contains("finish in approximately"))
			InstrumentationRegistry.getInstrumentation().uiAutomation
				.executeShellCommand("cmd statusbar expand-notifications")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			val visibleNotificationText = notification.notification.extras
				.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
			awaitNotificationShadeText(listOf(
				notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
				visibleNotificationText,
			))
			SystemClock.sleep(800L)
			InstrumentationRegistry.getInstrumentation().uiAutomation
				.executeShellCommand("input tap 965 1225")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			SystemClock.sleep(500L)
			InstrumentationRegistry.getInstrumentation().uiAutomation
				.executeShellCommand("screencap -p /sdcard/reading-companion-measured-manga-notification.png")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			val snoozeAction = notification.notification.actions.first {
				it.title == context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_snooze)
			}.actionIntent
			snoozeAction.send()
			var snoozeInfos = manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK)
				.get(10, TimeUnit.SECONDS)
			val firstSnoozeDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(5)
			while (snoozeInfos.none { !it.state.isFinished } && SystemClock.elapsedRealtime() < firstSnoozeDeadline) {
				SystemClock.sleep(100L)
				snoozeInfos = manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).get(10, TimeUnit.SECONDS)
			}
			val firstSnoozedInfo = snoozeInfos.single { !it.state.isFinished }
			snoozeAction.send()
			val replacementDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(5)
			while (snoozeInfos.none { !it.state.isFinished && it.id != firstSnoozedInfo.id } &&
				SystemClock.elapsedRealtime() < replacementDeadline) {
				SystemClock.sleep(100L)
				snoozeInfos = manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).get(10, TimeUnit.SECONDS)
			}
			assertTrue("Snooze action schedules one active bounded request: $snoozeInfos", snoozeInfos.any { !it.state.isFinished })
			var snoozedInfo = snoozeInfos.single { !it.state.isFinished }
			assertEquals("Repeated Snooze taps leave one pending request", 1,
				manager.getWorkInfosForUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).get(10, TimeUnit.SECONDS)
					.count { !it.state.isFinished })
			val dismissDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(5)
			var originalReminderActive = NotificationManagerCompat.from(context).activeNotifications.any {
				it.tag == "reading-companion" && it.id == 2056
			}
			while (originalReminderActive && SystemClock.elapsedRealtime() < dismissDeadline) {
				SystemClock.sleep(50L)
				originalReminderActive = NotificationManagerCompat.from(context).activeNotifications.any {
					it.tag == "reading-companion" && it.id == 2056
				}
			}
			assertEquals("Snooze dismisses the original reminder", false, originalReminderActive)
			// The production receiver enforces a 30-minute minimum snooze; keep this test bounded
			// and verify durable enqueue/deduplication rather than bypassing that delay.
			assertEquals("Snooze respects the 30-minute request and one-hour minimum interval", WorkInfo.State.ENQUEUED, snoozedInfo.state)
			val currentProgressAtSnooze = .65f
			history.addOrUpdate(comic, chapter.id, page = 4, scroll = 0, percent = currentProgressAtSnooze, force = true, notifyTracking = false)
			deliveryPreferences.edit().putLong("lastNotifiedAt", System.currentTimeMillis() - TimeUnit.HOURS.toMillis(2)).commit()
			checkNotNull(testDriver).setInitialDelayMet(snoozedInfo.id)
			val snoozeDeliveryDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(60)
			var redelivered = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			while (redelivered == null && SystemClock.elapsedRealtime() < snoozeDeliveryDeadline) {
				SystemClock.sleep(100L)
				redelivered = NotificationManagerCompat.from(context).activeNotifications
					.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			}
			assertEquals("Eligible snooze request executes the production worker", WorkInfo.State.SUCCEEDED,
				checkNotNull(manager.getWorkInfoById(snoozedInfo.id).get(10, TimeUnit.SECONDS)).state)
			val redeliveredBody = redelivered?.notification?.extras?.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Actual snooze worker reevaluates current chapter progress: $redeliveredBody", redeliveredBody.contains("Chapter progress: page 5 of 7."))
			assertTrue("Snooze worker publishes through the production notification path: $redeliveredBody", redeliveredBody.contains(comic.title))
			history.addOrUpdate(comic, chapter.id, page = 5, scroll = 0, percent = .7f, force = true, notifyTracking = false)
			awaitPendingIntentActivity(notification.notification.contentIntent, ReaderActivity::class.java)
			ActivityScenario.launch<ReaderActivity>(ReaderIntent.Builder(context).manga(comic).build().intent).use { scenario ->
				val resumedState = awaitMangaReaderState(scenario, chapter.id, 5)
				assertEquals("Manga reader restores the saved chapter and page", chapter.id to 5,
					resumedState.chapterId to resumedState.page)
			}
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerId.forEach { WorkManager.getInstance(context).cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			WorkManager.getInstance(context).cancelUniqueWork(ReadingCompanionWorker.WORK_NAME).result.get(10, TimeUnit.SECONDS)
			WorkManager.getInstance(context).cancelUniqueWork(ReadingCompanionSnoozeReceiver.SNOOZE_WORK).result.get(10, TimeUnit.SECONDS)
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			manga?.let {
				history.delete(it)
				localManga.delete(it)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(it.id))
			}
			localFile?.delete()
			fixture.delete()
			fun restorePreferences(name: String, previous: Map<String, *>) {
				val editor = context.getSharedPreferences(name, 0).edit().clear()
				previous.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value)
					is Int -> editor.putInt(key, value)
					is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value)
					is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restorePreferences("reading-companion-delivery", oldDeliveryPreferences)
			restorePreferences("reading-pace-measurements", oldPacePreferences)
			defaultPreferences.edit().clear().also { editor -> oldDefaultPreferences.forEach { (key, value) -> when (value) {
				is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
				is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
				is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
			} } }.commit()
			if (companionSettings.enabled) ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun parsedEpubContentAndRecordedReaderProgressProduceMeasuredPace(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Measured EPUB reader flow ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val previousStatsEnabled = preferences.contains(AppSettings.KEY_STATS_ENABLED) to settings.isStatsEnabled
		val novelPreferences = context.getSharedPreferences("novel-reading", 0)
		val previousNovelPrefs = novelPreferences.all.toMap()
		val pacePreferences = context.getSharedPreferences("reading-pace-measurements", 0)
		val previousPacePrefs = pacePreferences.all.toMap()
		var book: NovelStore.LocalBook? = null
		try {
			preferences.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			writeEpub(fixture, title, wordCount = 300)
			novels.importEpub(Uri.fromFile(fixture))
			book = novels.store.list().single { it.book.title == title }
			assertEquals(300L, novels.store.readableWordCounts(book).single())
			val mangaId = novels.mangaForBookId(book.id).id
			val startedAt = System.currentTimeMillis()
			for (step in 0..2) {
				val from = step / 5f
				novels.recordReadingSession(book, 0, from + .2f, startedAt + step * 60_000L, 60_000L, 0, from, true)
			}
			assertTrue("Real reader progress must persist before its stats sessions", database.getHistoryDao().find(mangaId) != null)
			val milestones = database.getReadingAchievementDao().findInPeriod(startedAt - 1, startedAt + 5 * 60_000L)
				.filter { it.titleId == mangaId && it.type == "PROGRESS" }.mapNotNull { it.progressPercent }.toSet()
			assertEquals(setOf(25, 50), milestones)
			achievements.recordEpubProgress(mangaId, title, .4f, .6f, startedAt + 3 * 60_000L)
			assertEquals("Repeated progress updates must retain one stable threshold event", 1,
				database.getReadingAchievementDao().findInPeriod(startedAt - 1, startedAt + 5 * 60_000L).count { it.eventId == "title:$mangaId:progress:50" })
			novels.recordReadingSession(book, 0, .8f, startedAt + 4 * 60_000L, 60_000L, 0, .6f, false)
			novels.recordReadingSession(book, 0, .95f, startedAt + 5 * 60_000L, 60_000L, 0, .8f, false)
			assertEquals("Real progress emits all crossed whole-title milestones", setOf(25, 50, 75, 90),
				database.getReadingAchievementDao().findInPeriod(startedAt - 1, startedAt + 7 * 60_000L)
					.filter { it.titleId == mangaId && it.type == "PROGRESS" }.mapNotNull { it.progressPercent }.toSet())
			novels.recordReadingSession(book, 0, 1f, startedAt + 6 * 60_000L, 60_000L, 0, .95f, false)
			assertEquals("Actual end-of-book reader progress emits one completion", 1,
				database.getReadingAchievementDao().findInPeriod(startedAt - 1, startedAt + 8 * 60_000L).count { it.eventId == "title:$mangaId:completed" })
			assertEquals(listOf(60L, 60L, 60L), readingPace.epubWordsPerMinute(mangaId))
			val estimate = ReadingCompanionPolicy.estimateEpub(
				novels.store.remainingReadableWords(book, 0, .6f), readingPace.epubWordsPerMinute(mangaId), 30 * 60_000L,
			)
			assertTrue(kotlin.math.abs(120_000L - checkNotNull(estimate.remainingMillis)) <= 3_000L)
			assertTrue(ReadingCompanionPolicy.continueReadingBody(.6f, title, estimate).contains("of reading remain"))
		} finally {
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
				runCatching { history.delete(manga) }
				novels.store.delete(it.id)
			}
			fixture.delete()
			preferences.edit().apply {
				if (previousStatsEnabled.first) putBoolean(AppSettings.KEY_STATS_ENABLED, previousStatsEnabled.second)
				else remove(AppSettings.KEY_STATS_ENABLED)
			}.commit()
			fun restorePreferences(name: String, previous: Map<String, *>) {
				val edit = context.getSharedPreferences(name, 0).edit().clear()
				previous.forEach { (key, value) -> when (value) {
					is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
					is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
					is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				edit.commit()
			}
			restorePreferences("novel-reading", previousNovelPrefs)
			restorePreferences("reading-pace-measurements", previousPacePrefs)
		}
	}

	@Test fun productionWorkerDeliversPersistentDailyGoalAchievement(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val title = "Achievement worker fixture ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val settings = ReadingCompanionSettings(context)
		val zone = ZoneId.systemDefault()
		val now = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(2)
		ReadingCompanionClock.setForTest(now)
		var book: NovelStore.LocalBook? = null
		var achievementDay: LocalDate? = null
		var workerId: java.util.UUID? = null
		try {
			settings.dailyGoalMinutes = 1
			settings.weeklyGoalMinutes = 0
			settings.monthlyBookGoal = 0
			settings.streakMinimumMinutes = 1
			settings.goalContentScope = org.koitharu.kotatsu.readingcompanion.AchievementContentScope.EPUB
			grantNotificationPermissionForCurrentUser()
			defaults.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			writeEpub(fixture, title, wordCount = 300)
			novels.importEpub(Uri.fromFile(fixture))
			book = novels.store.list().single { it.book.title == title }
			val mangaId = novels.mangaForBookId(book.id).id
			val startedAt = now - TimeUnit.HOURS.toMillis(2)
			achievementDay = Instant.ofEpochMilli(startedAt + TimeUnit.MINUTES.toMillis(3)).atZone(zone).toLocalDate()
			database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE event_id = ?", arrayOf("daily:$achievementDay"))
			novels.recordReadingSession(book, 0, .2f, startedAt, TimeUnit.MINUTES.toMillis(3), 0, 0f, false)
			val event = checkNotNull(database.getReadingAchievementDao().find("daily:$achievementDay"))
			assertEquals("Daily goal event must come from a recorded EPUB session", "DAILY_GOAL", event.type)

			// Move the worker clock beyond any unrelated emulator reading sessions so this
			// integration test proves achievement delivery without depending on test order.
			val workerNow = now + TimeUnit.DAYS.toMillis(2)
			ReadingCompanionClock.setForTest(workerNow)
			val workerDay = Instant.ofEpochMilli(workerNow).atZone(zone).toLocalDate()
			settings.enabled = true
			settings.reminderTime = Instant.ofEpochMilli(workerNow).atZone(zone).toLocalTime().minusMinutes(1)
			settings.enabledDays = setOf(workerDay.dayOfWeek)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.dailyGoalMinutes = 1
			settings.weeklyGoalMinutes = 0
			settings.monthlyBookGoal = 0
			settings.streakMinimumMinutes = 1
			settings.goalContentScope = org.koitharu.kotatsu.readingcompanion.AchievementContentScope.EPUB
			settings.maxPerDay = 2
			settings.minimumIntervalHours = 1
			settings.continueEnabled = false
			settings.backlogEnabled = false
			settings.goalEnabled = false
			settings.inactivityEnabled = false
			settings.milestonesEnabled = false
			settings.completionEnabled = false
			settings.dailyGoalAchievementEnabled = true
			settings.weeklyGoalAchievementEnabled = false
			settings.monthlyGoalAchievementEnabled = false
			settings.streaksEnabled = false
			settings.showTitle = true
			settings.lastNotifiedAt = 0L
			delivery.edit().putInt("count_$workerDay", 0).commit()
			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerId = request.id
			WorkManager.getInstance(context).enqueue(request).result.get(10, TimeUnit.SECONDS)
			val manager = WorkManager.getInstance(context)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
			var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(100L)
				info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals(WorkInfo.State.SUCCEEDED, info.state)
			val notificationDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(5)
			var deliveredNotification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			while (deliveredNotification == null && SystemClock.elapsedRealtime() < notificationDeadline) {
				SystemClock.sleep(50L)
				deliveredNotification = NotificationManagerCompat.from(context).activeNotifications
					.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
			}
			val notification = deliveredNotification ?: throw AssertionError("Production worker finished without publishing its daily goal notification")
			assertEquals(ReadingCompanionWorker.CHANNEL_ACHIEVEMENTS, notification.notification.channelId)
		val notificationTitle = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString()
		val notificationBody = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
		assertTrue("Daily goal body uses event copy: $notificationBody", notificationBody.contains("goal reached", ignoreCase = true))
		assertTrue("Title and body are distinct: $notificationTitle / $notificationBody", notificationTitle != notificationBody)
		assertTrue("Title is meaningful, not the raw event type: $notificationTitle", !notificationTitle.equals("daily goal", ignoreCase = true))
			assertEquals("Delivered event remains durably recorded", ReadingAchievementEntity.DELIVERED,
				database.getReadingAchievementDao().find(event.eventId)?.deliveryState)
			assertTrue("Generic lock-screen text hides title", !notification.notification.publicVersion.extras
				.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString().contains(title))
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("cmd statusbar expand-notifications")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			awaitNotificationShadeText(listOf(notificationTitle, notificationBody))
			SystemClock.sleep(800L)
			InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand("screencap -p /sdcard/roveli-achievement-daily.png")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerId?.let { WorkManager.getInstance(context).cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
				achievementDay?.let { date -> database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE event_id = ?", arrayOf("daily:$date")) }
				novels.permanentlyDeleteRecord(manga)
				novels.store.delete(it.id)
			}
			fixture.delete()
			fun restore(name: String, values: Map<String, *>) {
				val edit = context.getSharedPreferences(name, 0).edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
					is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
					is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				edit.commit()
			}
			restore("reading-companion-delivery", oldDelivery)
			defaults.edit().clear().commit()
			restore("${context.packageName}_preferences", oldDefaults)
		}
	}

	@Test fun achievementOverviewKeepsContentScopeAndCalendarTotalsConsistent(): Unit = runBlocking {
		hiltRule.inject()
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val oldPreferences = preferences.all.toMap()
		val settings = ReadingCompanionSettings(context)
		val zone = ZoneId.systemDefault()
		// Keep this aggregate fixture on a disposable historical day. Live reader tests may write
		// small session durations to the current day while this class is running.
		val today = LocalDate.now(zone).minusDays(400)
		val dayStart = today.atTime(10, 0).atZone(zone).toInstant().toEpochMilli()
		val fixture = File(context.cacheDir, "overview completion ${System.nanoTime()}.epub")
		val disposableTitle = "Overview completion fixture ${System.nanoTime()}"
		val epub = novels.importEpubBook(Uri.fromFile(fixture.apply {
			writeEpub(this, disposableTitle)
		}))
		val manga = novels.mangaForBookId(epub)
		val title = disposableTitle
		val mangaId = title.hashCode().toLong()
		val completedManga = SampleData.mangaDetails.copy(
			id = mangaId, title = "Disposable completed comic",
			chapters = SampleData.mangaDetails.chapters!!.map { it.copy(id = it.id + mangaId) },
		)
		val dao = database.getReadingAchievementDao()
		val eventPrefix = "overview-fixture:${System.nanoTime()}"
		val completionRows = listOf(
			ReadingAchievementEntity("$eventPrefix:epub", "BOOK_COMPLETED", manga.id, title, "EPUB", null, 100, dayStart, dayStart + TimeUnit.DAYS.toMillis(1)),
			ReadingAchievementEntity("$eventPrefix:manga", "BOOK_COMPLETED", mangaId, "Disposable comic", "MANGA", null, 100, dayStart, dayStart + TimeUnit.DAYS.toMillis(1)),
		)
		val stats = database.getStatsDao()
		try {
			completionRows.forEach { dao.insertIfNew(it) }
			val completedEpub = novels.asManga(novels.store.open(epub), true)
			history.addOrUpdate(completedEpub, checkNotNull(completedEpub.chapters?.first()).id,
				page = 0, scroll = 0, percent = 1f, force = true, notifyTracking = false, recordedAt = dayStart)
			history.addOrUpdate(completedManga, checkNotNull(completedManga.chapters?.first()).id, page = 0,
				scroll = 0, percent = 1f, force = true, notifyTracking = false, recordedAt = dayStart)
			stats.addDuration(manga.id, dayStart, TimeUnit.MINUTES.toMillis(12))
			stats.addDuration(mangaId, dayStart, TimeUnit.MINUTES.toMillis(7))
			settings.dailyGoalMinutes = 5
			settings.weeklyGoalMinutes = 10
			settings.monthlyBookGoal = 1
			settings.streakMinimumMinutes = 5
			val overviewNow = dayStart + TimeUnit.MINUTES.toMillis(20)
			val overview = achievements.overview(overviewNow)
			assertEquals("All scope combines EPUB and manga session duration", TimeUnit.MINUTES.toMillis(19), overview.todayMillis)
			assertEquals("All scope includes both completed content types", 2, overview.monthCompletions)
			assertTrue("Recorded daily reading contributes to the current streak", overview.currentStreak >= 1)
			settings.goalContentScope = org.koitharu.kotatsu.readingcompanion.AchievementContentScope.EPUB
			val epubOverview = achievements.overview(overviewNow)
			assertEquals(TimeUnit.MINUTES.toMillis(12), epubOverview.todayMillis)
			assertEquals(1, epubOverview.monthCompletions)
			assertEquals(1, epubOverview.currentStreak)
			settings.goalContentScope = org.koitharu.kotatsu.readingcompanion.AchievementContentScope.MANGA
			val mangaOverview = achievements.overview(overviewNow)
			assertEquals(TimeUnit.MINUTES.toMillis(7), mangaOverview.todayMillis)
			assertEquals(1, mangaOverview.monthCompletions)
			assertEquals(1, mangaOverview.currentStreak)
		} finally {
			database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id IN (?, ?)", arrayOf(manga.id, mangaId))
			completionRows.forEach { database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE event_id = ?", arrayOf(it.eventId)) }
			runCatching { history.delete(completedManga) }
			runCatching { history.delete(manga) }
			novels.permanentlyDeleteRecord(manga)
			novels.store.delete(epub)
			fixture.delete()
			fun restore(name: String, values: Map<String, *>) {
				val editor = context.getSharedPreferences(name, 0).edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore("${context.packageName}_preferences", oldPreferences)
		}
	}

	@Test fun productionWorkerExcludesMissingEpubFromOfflineBacklog(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val companionSettings = ReadingCompanionSettings(context)
		val now = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(2)
		ReadingCompanionClock.setForTest(now)
		val workerLocalNow = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
		val onlineFixture = File(context.cacheDir, "Available backlog ${System.nanoTime()}.epub")
		val missingFixture = File(context.cacheDir, "Missing backlog ${System.nanoTime()}.epub")
		val corruptFixture = File(context.cacheDir, "Corrupt backlog ${System.nanoTime()}.epub")
		val unreadableFixture = File(context.cacheDir, "Unreadable backlog ${System.nanoTime()}.epub")
		val availableComicFixture = File(context.cacheDir, "Available backlog ${System.nanoTime()}.cbz")
		val missingComicFixture = File(context.cacheDir, "Missing backlog ${System.nanoTime()}.cbz")
		val corruptComicFixture = File(context.cacheDir, "Corrupt backlog ${System.nanoTime()}.cbz")
		val downloadedRoot = File(context.cacheDir, "Downloaded backlog ${System.nanoTime()}")
		val externalFolder = File(context.getExternalFilesDir(null), "Roveli external backlog ${System.nanoTime()}")
		val downloadedPage = File(context.cacheDir, "Downloaded backlog page ${System.nanoTime()}.png")
		val books = mutableListOf<NovelStore.LocalBook>()
		val mangas = mutableListOf<org.koitharu.kotatsu.parsers.model.Manga>()
		val comics = mutableListOf<org.koitharu.kotatsu.parsers.model.Manga>()
		var downloadedManga: org.koitharu.kotatsu.parsers.model.Manga? = null
		var workerId: java.util.UUID? = null
		try {
			grantNotificationPermissionForCurrentUser()
			writeEpub(onlineFixture, "Available offline title")
			writeEpub(missingFixture, "Missing offline title")
			writeEpub(corruptFixture, "Corrupt offline title")
			writeEpub(unreadableFixture, "Unreadable offline title")
			for (fixture in listOf(onlineFixture, missingFixture, corruptFixture, unreadableFixture)) {
				val id = novels.importEpubBook(Uri.fromFile(fixture))
				val book = novels.store.open(id)
				books += book
				val manga = novels.mangaForBookId(id)
				mangas += manga
				novels.recordHistory(book, 0, 0f, recordedAt = now - TimeUnit.HOURS.toMillis(2), restore = true)
			}
			assertTrue("Both titles retain history before offline filtering", mangas.all { database.getHistoryDao().find(it.id) != null })
			// Only the real application listens for imports and indexes them.
			localMangaIndex.update()
			assertTrue("Online fixture EPUB resolves through the live local index", localIndexAvailable(mangas[0].id))
			novels.store.file(books[1].id).delete()
			assertTrue("Missing EPUB retains its reading record", database.getHistoryDao().find(mangas[1].id) != null)
			novels.store.file(books[2].id).writeText("not a valid EPUB archive")
			assertTrue("Corrupt EPUB retains its reading record", database.getHistoryDao().find(mangas[2].id) != null)
			val unreadableEpub = novels.store.file(books[3].id)
			assertTrue("Fixture can remove read access for the app UID", unreadableEpub.setReadable(false, false))
			assertFalse("Unreadable fixture is unreadable to the app process", unreadableEpub.canRead())
			assertTrue("Unreadable EPUB retains its reading record", database.getHistoryDao().find(mangas[3].id) != null)
			for (fixture in listOf(availableComicFixture, missingComicFixture, corruptComicFixture)) {
				writeComic(fixture, pageCount = 2)
				val imported = localMangaImporter.import(Uri.fromFile(fixture))
				localMangaIndex.put(imported)
				val comic = localManga.getDetails(imported.manga)
				comics += comic
				val chapter = checkNotNull(comic.chapters?.single())
				history.addOrUpdate(comic, chapter.id, page = 0, scroll = 0, percent = 0f, force = true, notifyTracking = false)
			}
			assertTrue("Both comic titles retain history before offline filtering", comics.all { database.getHistoryDao().find(it.id) != null })
			assertTrue("Available imported comic resolves through the live local index", localIndexAvailable(comics[0].id))
			val missingComicPath = File(Uri.parse(comics[1].url).path!!)
			assertTrue("Missing comic archive is removed", missingComicPath.delete())
			assertTrue("Missing comic retains its reading record", database.getHistoryDao().find(comics[1].id) != null)
			File(Uri.parse(comics[2].url).path!!).writeText("not a valid comic archive")
			assertTrue("Corrupt comic retains its reading record", database.getHistoryDao().find(comics[2].id) != null)

			val remote = SampleData.mangaDetails
			val chapter = checkNotNull(remote.chapters?.first()).copy(
				id = System.nanoTime(), source = remote.source, url = "https://offline-fixture.example/chapter",
			)
			downloadedManga = remote.copy(
				id = System.nanoTime(), title = "Downloaded chapter backlog fixture",
				url = "https://offline-fixture.example/title", publicUrl = "https://offline-fixture.example/title",
				chapters = listOf(chapter),
			)
			val page = android.graphics.Bitmap.createBitmap(24, 24, android.graphics.Bitmap.Config.ARGB_8888)
			try {
				downloadedPage.outputStream().use { page.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
			} finally {
				page.recycle()
			}
			val downloadedOutputRoot = File(downloadedRoot, "Downloaded chapter")
			check(downloadedOutputRoot.mkdirs())
			val downloadedOutput = LocalMangaDirOutput(downloadedOutputRoot, downloadedManga!!)
			downloadedOutput.addPage(IndexedValue(0, chapter), downloadedPage, 0, "image/png".toMimeTypeOrNull())
			downloadedOutput.flushChapter(chapter)
			downloadedOutput.finish()
			localMangaIndex.put(LocalMangaParser(downloadedOutput.rootFile).getManga(withDetails = false))
			history.addOrUpdate(downloadedManga!!, chapter.id, page = 0, scroll = 0, percent = 0f, force = true, notifyTracking = false)
			assertTrue("Downloaded remote chapter resolves through the local index", localIndexAvailable(downloadedManga!!.id))
			val externalArchive = File(externalFolder, "external-comic.cbz")
			check(externalArchive.parentFile!!.mkdirs())
			writeComic(externalArchive, pageCount = 2)
			val externalImport = localMangaImporter.import(Uri.fromFile(externalArchive))
			localMangaIndex.put(externalImport)
			val externalComic = localManga.getDetails(externalImport.manga)
			val externalChapter = checkNotNull(externalComic.chapters?.single())
			comics += externalComic
			history.addOrUpdate(externalComic, externalChapter.id, page = 0, scroll = 0, percent = 0f, force = true, notifyTracking = false)
			assertTrue("External app-shared comic directory resolves through the local index", localIndexAvailable(externalComic.id))

			companionSettings.enabled = true
			companionSettings.enabledDays = setOf(workerLocalNow.dayOfWeek)
			companionSettings.reminderTime = workerLocalNow.toLocalTime().minusMinutes(1)
			companionSettings.quietStart = LocalTime.MIDNIGHT
			companionSettings.quietEnd = LocalTime.MIDNIGHT
			companionSettings.maxPerDay = 2
			companionSettings.minimumIntervalHours = 1
			companionSettings.backlogEnabled = true
			companionSettings.enabledContentTypes = setOf("EPUB", "MANGA")
			companionSettings.backlogCategoryIds = emptySet()
			companionSettings.continueEnabled = false
			companionSettings.nearCompletionEnabled = false
			companionSettings.goalEnabled = false
			companionSettings.inactivityEnabled = false
			companionSettings.milestonesEnabled = false
			companionSettings.completionEnabled = false
			companionSettings.dailyGoalAchievementEnabled = false
			companionSettings.weeklyGoalAchievementEnabled = false
			companionSettings.monthlyGoalAchievementEnabled = false
			companionSettings.streaksEnabled = false
			companionSettings.seriesContinuationEnabled = false
			companionSettings.weeklyRecapEnabled = false
			companionSettings.lastNotifiedAt = 0L
			delivery.edit().putInt("count_${workerLocalNow.toLocalDate()}", 0).commit()
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerId = request.id
			val manager = WorkManager.getInstance(context)
			manager.enqueue(request).result.get(10, TimeUnit.SECONDS)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
			var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(50L)
				info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals(WorkInfo.State.SUCCEEDED, info.state)
			val notification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
				?: throw AssertionError("Worker did not publish the available backlog reminder")
			val body = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Readable EPUB, imported comic, downloaded chapter and external-folder comic contribute; missing and corrupt files do not: $body", body.contains("4 unread"))
			assertTrue("Missing title remains in history after worker", database.getHistoryDao().find(mangas[1].id) != null)
			assertTrue("Corrupt title remains in history after worker", database.getHistoryDao().find(mangas[2].id) != null)
			assertTrue("Missing comic remains in history after worker", database.getHistoryDao().find(comics[1].id) != null)
			assertTrue("Corrupt comic remains in history after worker", database.getHistoryDao().find(comics[2].id) != null)
			assertTrue("Unreadable EPUB remains in history after worker", database.getHistoryDao().find(mangas[3].id) != null)
			assertTrue("Downloaded title remains in history after worker", database.getHistoryDao().find(downloadedManga!!.id) != null)
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerId?.let { WorkManager.getInstance(context).cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			books.getOrNull(3)?.let { novels.store.file(it.id).setReadable(true, true) }
			books.zip(mangas).forEach { (book, manga) ->
				novels.store.delete(book.id)
				novels.permanentlyDeleteRecord(manga)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
			}
			comics.forEach { comic ->
				runCatching { history.delete(comic) }
				runCatching { localManga.delete(comic) }
				runCatching { localMangaIndex.delete(comic.id) }
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(comic.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(comic.id))
			}
			downloadedManga?.let { manga ->
				runCatching { history.delete(manga) }
				runCatching { localMangaIndex.delete(manga.id) }
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
			}
			onlineFixture.delete()
			missingFixture.delete()
			corruptFixture.delete()
			unreadableFixture.delete()
			availableComicFixture.delete()
			missingComicFixture.delete()
			corruptComicFixture.delete()
			downloadedRoot.deleteRecursively()
			externalFolder.deleteRecursively()
			downloadedPage.delete()
			fun restore(name: String, values: Map<String, *>) {
				val edit = context.getSharedPreferences(name, 0).edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> edit.putString(key, value); is Int -> edit.putInt(key, value); is Long -> edit.putLong(key, value)
					is Float -> edit.putFloat(key, value); is Boolean -> edit.putBoolean(key, value)
					is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				edit.commit()
			}
			restore("reading-companion-delivery", oldDelivery)
			defaults.edit().clear().commit()
			restore("${context.packageName}_preferences", oldDefaults)
		}
	}

	@Test fun productionWorkerDeliversNearCompletionInactivityAndOfflineBacklog(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val title = "Reminder category fixture ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val companionSettings = ReadingCompanionSettings(context)
		val manager = WorkManager.getInstance(context)
		val workerIds = mutableListOf<java.util.UUID>()
		val now = System.currentTimeMillis()
		val dayKey = "count_${LocalDate.now()}"
		var book: NovelStore.LocalBook? = null
		try {
			grantNotificationPermissionForCurrentUser()
			ReadingCompanionClock.setForTest(now)
			writeEpub(fixture, title)
			val importedId = novels.importEpubBook(Uri.fromFile(fixture))
			val importedBook = novels.store.open(importedId)
			book = importedBook
			val importedManga = novels.mangaForBookId(importedId)
			localMangaIndex.put(org.koitharu.kotatsu.local.domain.model.LocalManga(importedManga, novels.store.file(importedId)))
			novels.recordHistory(importedBook, 0, .95f, recordedAt = now, restore = true)
			assertTrue("Offline EPUB fixture remains present in the production local index", localIndexAvailable(importedManga.id))
			companionSettings.enabled = true
			companionSettings.enabledDays = setOf(LocalDate.now().dayOfWeek)
			companionSettings.reminderTime = LocalTime.MIDNIGHT
			companionSettings.quietStart = LocalTime.MIDNIGHT
			companionSettings.quietEnd = LocalTime.MIDNIGHT
			companionSettings.maxPerDay = 5
			companionSettings.minimumIntervalHours = 1
			companionSettings.lastNotifiedAt = 0L
			companionSettings.showTitle = true
			companionSettings.showCover = true
			companionSettings.continueEnabled = false
			companionSettings.nearCompletionEnabled = true
			companionSettings.backlogEnabled = false
			companionSettings.goalEnabled = false
			companionSettings.inactivityEnabled = false
			companionSettings.milestonesEnabled = false
			companionSettings.completionEnabled = false
			companionSettings.seriesContinuationEnabled = false
			companionSettings.dailyGoalAchievementEnabled = false
			companionSettings.weeklyGoalAchievementEnabled = false
			companionSettings.monthlyGoalAchievementEnabled = false
			companionSettings.streaksEnabled = false
			companionSettings.weeklyRecapEnabled = false
			companionSettings.enabledContentTypes = setOf("EPUB")
			companionSettings.backlogCategoryIds = emptySet()
			defaults.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, false).commit()

			suspend fun deliver(): android.app.Notification {
				NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
				val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
				workerIds += request.id
				manager.enqueue(request).result.get(10, TimeUnit.SECONDS)
				val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
				var info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
					SystemClock.sleep(50L)
					info = checkNotNull(manager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				}
				assertEquals(WorkInfo.State.SUCCEEDED, info.state)
				return NotificationManagerCompat.from(context).activeNotifications
					.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }?.notification
					?: throw AssertionError("Production worker succeeded without active notification; work=$info, history=${database.getHistoryDao().find(importedManga.id)}, settings={enabled=${companionSettings.enabled}, near=${companionSettings.nearCompletionEnabled}, inactivity=${companionSettings.inactivityEnabled}, backlog=${companionSettings.backlogEnabled}}, notificationPermission=${context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)}")
			}

			var notification = deliver()
			var body = notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertEquals(ReadingCompanionWorker.CHANNEL_REMINDERS, notification.channelId)
			assertTrue("Near-completion notification uses actual EPUB title and progress: $body", body.contains(title) && body.contains("95%"))
			assertNull("EPUB without an embedded cover delivers a text-only notification", notification.extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON))
			val instrumentation = InstrumentationRegistry.getInstrumentation()
			fun openAction(actionTitle: Int, activityClass: Class<out android.app.Activity>) {
				val label = context.getString(actionTitle)
				val action = notification.actions.first { it.title.toString() == label }
				val foreground = awaitPendingIntentActivity(action.actionIntent, activityClass)
				assertTrue("$label opens ${activityClass.simpleName}", foreground.contains(activityClass.name))
			}
			openAction(org.koitharu.kotatsu.R.string.reading_companion_action_library,
				org.koitharu.kotatsu.history.ui.HistoryActivity::class.java)
			openAction(org.koitharu.kotatsu.R.string.reading_companion_action_statistics, StatsActivity::class.java)

			companionSettings.nearCompletionEnabled = false
			companionSettings.inactivityEnabled = true
			companionSettings.inactivityDays = 3
			companionSettings.lastNotifiedAt = now - TimeUnit.HOURS.toMillis(2)
			delivery.edit().putInt(dayKey, 0).commit()
			notification = deliver()
			body = notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertEquals(ReadingCompanionWorker.CHANNEL_REMINDERS, notification.channelId)
			assertTrue("Inactivity notification uses production category copy: $body", body.contains("last reading session"))

			companionSettings.inactivityEnabled = false
			companionSettings.backlogEnabled = true
			companionSettings.lastNotifiedAt = now - TimeUnit.HOURS.toMillis(2)
			delivery.edit().putInt(dayKey, 0).commit()
			notification = deliver()
			body = notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertEquals(ReadingCompanionWorker.CHANNEL_REMINDERS, notification.channelId)
			assertTrue("Available offline EPUB contributes to the production backlog body: $body", body.contains("unfinished"))
			assertEquals("Offline reminder keeps the imported record", importedBook.id, novels.store.open(importedBook.id).id)
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerIds.forEach { manager.cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				localMangaIndex.delete(manga.id)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
				runCatching { history.delete(manga) }
				novels.permanentlyDeleteRecord(manga)
				novels.store.delete(it.id)
			}
			fixture.delete()
			fun restore(prefs: android.content.SharedPreferences, values: Map<String, *>) {
				val editor = prefs.edit().clear()
				values.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore(delivery, oldDelivery)
			restore(defaults, oldDefaults)
			ReadingCompanionScheduler.reschedule(context)
		}
	}

	@Test fun productionWorkerOffersNextAvailableSeriesBookAfterRealCompletion(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		clearNotificationShadeForScreenshot()
		val suffix = System.nanoTime()
		val fixtures = listOf(
			File(context.cacheDir, "series-first-$suffix.epub"), File(context.cacheDir, "series-next-$suffix.epub"),
			File(context.cacheDir, "series-later-$suffix.epub"), File(context.cacheDir, "series-unavailable-$suffix.epub"),
		)
		val titles = listOf("The Glass Horizon", "The Glass Archive", "The Glass Meridian", "The Glass Echo")
		val defaults = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaults = defaults.all.toMap()
		val delivery = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDelivery = delivery.all.toMap()
		val oldNovelPreferences = context.getSharedPreferences("novel-reading", 0).all.toMap()
		val oldCommunityPreferences = context.getSharedPreferences("community", 0).all.toMap()
		context.getSharedPreferences("community", 0).edit().putBoolean("onboarded", true).commit()
		// MainActivity shows WelcomeSheet when source setup is pending. Isolate this
		// action-routing test from that unrelated first-run UI and restore its preference.
		defaults.edit().putInt(AppSettings.KEY_SOURCES_VERSION, org.koitharu.kotatsu.BuildConfig.VERSION_CODE).commit()
		val settings = ReadingCompanionSettings(context)
		val items = mutableListOf<NovelStore.LocalBook>()
		var workerId: java.util.UUID? = null
		try {
			defaults.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			fixtures.forEachIndexed { index, file ->
				writeScenarioEpub(file, titles[index], "Companion series $suffix", "glass-$suffix-$index")
				novels.importEpub(Uri.fromFile(file))
				items += novels.store.list().single { it.book.title == titles[index] }
			}
			context.getSharedPreferences("novel-reading", 0).edit()
				.putBoolean("autoScroll", false)
				.putBoolean("pageReader", false)
				.putBoolean("lineGuideEnabled", false)
				.commit()
			val seriesName = "Companion series $suffix"
			val seriesId = novels.series.create(seriesName)
			novels.series.assign(items[0].id, seriesId, 1.0)
			novels.series.assign(items[1].id, seriesId, 1.5)
			novels.series.assign(items[2].id, seriesId, 1.5)
			novels.series.assign(items[3].id, seriesId, 2.0)
			novels.store.file(items[3].id).delete()
			val completedNext = novels.asManga(items[1], true)
			history.addOrUpdate(completedNext, checkNotNull(completedNext.chapters?.first()).id,
				page = 0, scroll = 0, percent = 1f, force = true, notifyTracking = false)
			val ordered = novels.series.synchronize(novels.store.list()).single { it.id == seriesId }.books
			assertEquals("Completed and unavailable volumes remain ordered by fractional volume", listOf(1.0, 1.5, 1.5), ordered.map { it.number })
			val completedManga = novels.mangaForBookId(items[0].id)
			val now = System.currentTimeMillis()
			val workerNow = now + TimeUnit.DAYS.toMillis(2)
			ReadingCompanionClock.setForTest(workerNow)
			val workerLocalNow = java.time.Instant.ofEpochMilli(workerNow).atZone(ZoneId.systemDefault())
			novels.recordReadingSession(items[0], 0, .8f, now - TimeUnit.HOURS.toMillis(3), 60_000L, 0, .7f, false)
			novels.recordReadingSession(items[0], 0, 1f, now - TimeUnit.HOURS.toMillis(2), 60_000L, 0, .8f, false)
			assertEquals("Completion event came from the real EPUB session recording path", 1,
				database.getReadingAchievementDao().findInPeriod(now - TimeUnit.HOURS.toMillis(3), now)
					.count { it.eventId == "title:${completedManga.id}:completed" })
			grantNotificationPermissionForCurrentUser()
			settings.enabled = true
			settings.weeklyRecapEnabled = false
			settings.enabledDays = setOf(workerLocalNow.dayOfWeek)
			settings.reminderTime = workerLocalNow.toLocalTime().minusMinutes(1)
			settings.quietStart = LocalTime.MIDNIGHT
			settings.quietEnd = LocalTime.MIDNIGHT
			settings.lastNotifiedAt = 0L
			settings.maxPerDay = 5
			settings.minimumIntervalHours = 1
			settings.milestonesEnabled = false
			settings.completionEnabled = false
			settings.seriesContinuationEnabled = true
			settings.continueEnabled = false
			settings.backlogEnabled = false
			settings.goalEnabled = false
			settings.inactivityEnabled = false
			settings.nearCompletionEnabled = false
			settings.dailyGoalAchievementEnabled = false
			settings.weeklyGoalAchievementEnabled = false
			settings.monthlyGoalAchievementEnabled = false
			settings.streaksEnabled = false
			settings.showTitle = true
			settings.showCover = true
			settings.hideIdentifyingOnLockScreen = true
			settings.tone = CompanionTone.MINIMAL
			delivery.edit().putInt("count_${workerLocalNow.toLocalDate()}", 0).commit()
			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerId = request.id
			WorkManager.getInstance(context).enqueue(request).result.get(10, TimeUnit.SECONDS)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
			var info = checkNotNull(WorkManager.getInstance(context).getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			while (!info.state.isFinished && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(100L)
				info = checkNotNull(WorkManager.getInstance(context).getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals(WorkInfo.State.SUCCEEDED, info.state)
			val notification = NotificationManagerCompat.from(context).activeNotifications
				.single { it.tag == "reading-companion" && it.id == 2056 }.notification
			assertTrue(notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains(titles[2]))
			assertEquals("Series delivery does not consume the independently enabled completion event", "PENDING",
				database.getReadingAchievementDao().find("title:${completedManga.id}:completed")?.deliveryState)
			assertTrue("Series continuation uses a real bounded local cover", notification.extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON) != null)
			val publicVersion = checkNotNull(notification.publicVersion)
			val publicText = publicVersion.extras.keySet().joinToString(" ") { publicVersion.extras.get(it)?.toString().orEmpty() }
			assertEquals("Privacy-enabled series notification is private", android.app.Notification.VISIBILITY_PRIVATE, notification.visibility)
			assertTrue("Public version hides book and series names", titles.none(publicText::contains) && !publicText.contains("Companion series"))
			assertTrue("Public version omits identifying cover", publicVersion.extras
				.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON) == null)
			assertTrue("Public version has no identifying actions", publicVersion.actions.isNullOrEmpty())
			val coverFile = File(novels.store.storageDirectory(), "${items[2].id}.cover")
			suspend fun deliverAgain(): android.app.Notification {
				database.openHelper.writableDatabase.execSQL(
					"UPDATE reading_achievements SET delivery_state = 'PENDING', delivered_at = NULL WHERE event_id = ?",
					arrayOf("title:${completedManga.id}:series"),
				)
				delivery.edit().putInt("count_${workerLocalNow.toLocalDate()}", 0).putLong("lastNotifiedAt", 0L).commit()
				NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
				val retry = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
				workerId = retry.id
				val workManager = WorkManager.getInstance(context)
				workManager.enqueue(retry).result.get(10, TimeUnit.SECONDS)
				val retryDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(30)
				var retryInfo = checkNotNull(workManager.getWorkInfoById(retry.id).get(10, TimeUnit.SECONDS))
				while (!retryInfo.state.isFinished && SystemClock.elapsedRealtime() < retryDeadline) {
					SystemClock.sleep(100L)
					retryInfo = checkNotNull(workManager.getWorkInfoById(retry.id).get(10, TimeUnit.SECONDS))
				}
				assertEquals(WorkInfo.State.SUCCEEDED, retryInfo.state)
				return NotificationManagerCompat.from(context).activeNotifications
					.single { it.tag == "reading-companion" && it.id == 2056 }.notification
			}
			assertTrue("Fixture has a real local cover before fallback cases", coverFile.isFile && coverFile.length() in 1..512L * 1024L)
			coverFile.writeText("corrupt image fixture")
			assertNull("Corrupt local cover falls back to text notification", deliverAgain().extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON))
			coverFile.delete()
			assertNotNull("Missing cached cover is regenerated from the EPUB cover entry", deliverAgain().extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON))
			coverFile.writeBytes(ByteArray(512 * 1024 + 1))
			assertNotNull("Oversized cached cover is replaced by the bounded EPUB thumbnail", deliverAgain().extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON))
			settings.showCover = false
			assertNull("Disabled cover setting suppresses local cover decoding", deliverAgain().extras.getParcelable<android.graphics.Bitmap>(android.app.Notification.EXTRA_LARGE_ICON))
			settings.hideIdentifyingOnLockScreen = false
			val identifyingNotification = deliverAgain()
			assertEquals("Disabling lock-screen privacy exposes the normal notification", android.app.Notification.VISIBILITY_PUBLIC,
				identifyingNotification.visibility)
			assertTrue("Visible notification keeps its title when privacy is disabled", identifyingNotification.extras
				.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains(titles[2]))
			settings.hideIdentifyingOnLockScreen = true
			val privateNotification = deliverAgain()
			assertEquals("Re-enabling lock-screen privacy restores private visibility", android.app.Notification.VISIBILITY_PRIVATE,
				privateNotification.visibility)
			assertNotNull("Private notification retains its generic public fallback", privateNotification.publicVersion)
			val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
			fun runShell(command: String): String = uiAutomation.executeShellCommand(command)
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			fun captureScreenshot(name: String) {
			var bitmap: android.graphics.Bitmap? = null
				var previous: android.graphics.Bitmap? = null
				val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
				while (bitmap == null && SystemClock.elapsedRealtime() < deadline) {
					val frame = checkNotNull(uiAutomation.takeScreenshot()) { "Display screenshot unavailable: $name" }
					if (previous?.sameAs(frame) == true) bitmap = frame else {
						previous?.recycle()
						previous = frame
						SystemClock.sleep(100L)
					}
				}
				previous?.recycle()
				val stableBitmap = checkNotNull(bitmap) { "Display did not settle before screenshot: $name" }
				try {
					var visibleSamples = 0
					for (y in 0 until stableBitmap.height step 12) {
						for (x in 0 until stableBitmap.width step 12) {
							if (stableBitmap.getPixel(x, y) != android.graphics.Color.BLACK) visibleSamples++
						}
					}
					assertTrue("Screenshot contains visible system UI content: $name ($visibleSamples samples)",
						stableBitmap.width > 0 && stableBitmap.height > 0 && visibleSamples > 25)
					val resolver = context.contentResolver
					resolver.query(
						android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
						arrayOf(android.provider.MediaStore.Downloads._ID),
						"${android.provider.MediaStore.Downloads.DISPLAY_NAME} = ?",
						arrayOf(name),
						null,
					)?.use { cursor ->
						while (cursor.moveToNext()) resolver.delete(
							android.content.ContentUris.withAppendedId(
								android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
								cursor.getLong(0),
							),
							null,
							null,
						)
					}
					val uri = checkNotNull(resolver.insert(
						android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI,
						android.content.ContentValues().apply {
							put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
							put(android.provider.MediaStore.Downloads.MIME_TYPE, "image/png")
							put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
						},
					)) { "Could not create screenshot media row: $name" }
					checkNotNull(resolver.openOutputStream(uri)).use { output ->
						assertTrue("PNG screenshot saved: $name", stableBitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output))
					}
					resolver.update(uri, android.content.ContentValues().apply {
						put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
					}, null, null)
				} finally {
					stableBitmap.recycle()
				}
			}
			runShell("input keyevent 224")
			runShell("wm dismiss-keyguard")
			val awakeDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
			var wakeState = runShell("dumpsys power")
			while (!wakeState.contains("Awake") && SystemClock.elapsedRealtime() < awakeDeadline) {
				SystemClock.sleep(100L)
				wakeState = runShell("dumpsys power")
			}
			assertTrue("Emulator display is awake before screenshot", wakeState.contains("Awake"))
			val keyguardManager = checkNotNull(context.getSystemService(android.app.KeyguardManager::class.java))
			val unlockedDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
			while (keyguardManager.isKeyguardLocked && SystemClock.elapsedRealtime() < unlockedDeadline) {
				SystemClock.sleep(100L)
			}
			assertTrue("Unsecured keyguard dismissed before notification screenshot", !keyguardManager.isKeyguardLocked)
			runShell("cmd statusbar collapse")
			runShell("cmd statusbar expand-notifications")
			val visibleNotificationText = notification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty()
			awaitNotificationShadeText(listOf(
				notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
				visibleNotificationText,
			))
			fun findClearAll(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
				if (node.text?.toString() == "Clear all") return node
				for (index in 0 until node.childCount) {
					findClearAll(node.getChild(index) ?: continue)?.let { return it }
				}
				return null
			}
			// Android can show the button late, or leave it out until the shade is opened again.
			var clearAllNode: android.view.accessibility.AccessibilityNodeInfo? = null
			for (attempt in 0 until 60) {
				clearAllNode = uiAutomation.rootInActiveWindow?.let(::findClearAll)
				if (clearAllNode != null) break
				if (attempt % 20 == 19) {
					runShell("cmd statusbar collapse")
					SystemClock.sleep(500L)
					runShell("cmd statusbar expand-notifications")
				}
				SystemClock.sleep(100L)
			}
			val clearAll = checkNotNull(clearAllNode) { "Expanded notification shade exposes Clear all" }
			assertTrue("Clear unrelated emulator notifications before production screenshot",
				clearAll.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
			val clearDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(5)
			while (NotificationManagerCompat.from(context).activeNotifications.any { it.tag == "reading-companion" && it.id == 2056 } &&
				SystemClock.elapsedRealtime() < clearDeadline) SystemClock.sleep(50L)
			assertTrue("Clear all dismisses the prior fixture notification", NotificationManagerCompat.from(context).activeNotifications
				.none { it.tag == "reading-companion" && it.id == 2056 })
			val screenshotNotification = deliverAgain()
			awaitNotificationShadeText(listOf(
				screenshotNotification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
				screenshotNotification.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString(),
			))
			captureScreenshot("roveli-series-continuation-$suffix.png")
			val currentUser = runShell("am get-current-user").trim()
			val oldLockDisabled = runShell("locksettings get-disabled --user $currentUser").trim()
			assertEquals("The disposable emulator must start without a screen credential", "true", oldLockDisabled)
			val oldPrivateLockContent = runShell("settings get secure lock_screen_allow_private_notifications").trim()
			val oldLockScreenNotifications = runShell("settings get secure lock_screen_show_notifications").trim()
			runShell("settings put secure lock_screen_show_notifications 1")
			runShell("settings put secure lock_screen_allow_private_notifications 0")
			try {
				assertTrue(runShell("locksettings set-pin 2468").contains("Pin set"))
				runShell("input keyevent 223")
				val sleepDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
				while (!runShell("dumpsys power").contains("Asleep") && SystemClock.elapsedRealtime() < sleepDeadline) {
					SystemClock.sleep(100L)
				}
				assertTrue("Emulator entered sleep before waking to its secure keyguard", runShell("dumpsys power").contains("Asleep"))
				runShell("input keyevent 224")
				val keyguardDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
				while ((!keyguardManager.isKeyguardLocked || !keyguardManager.isDeviceLocked) && SystemClock.elapsedRealtime() < keyguardDeadline) {
					SystemClock.sleep(100L)
				}
				assertTrue("Secure keyguard is showing", keyguardManager.isKeyguardLocked)
				val lockedDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
				while (!keyguardManager.isDeviceLocked && SystemClock.elapsedRealtime() < lockedDeadline) {
					SystemClock.sleep(100L)
				}
				assertTrue("Android reports the owner user is locked", keyguardManager.isDeviceLocked)
				assertTrue("Production notification remains active while keyguard is locked", NotificationManagerCompat.from(context).activeNotifications
					.any { it.tag == "reading-companion" && it.id == 2056 })
				runShell("input swipe 540 40 540 1100 400")
				val lockedText = awaitSystemUiText()
				assertTrue("Locked notification UI hides book and series names", titles.none(lockedText::contains))
				assertTrue("Locked notification UI hides series name", !lockedText.contains("Companion series"))
				captureScreenshot("roveli-series-continuation-locked-$suffix.png")
			} finally {
				runShell("locksettings clear --old 2468 --user $currentUser")
				runShell("locksettings set-disabled --user $currentUser $oldLockDisabled")
				runShell("wm dismiss-keyguard")
				if (oldLockScreenNotifications == "null") runShell("settings delete secure lock_screen_show_notifications")
				else runShell("settings put secure lock_screen_show_notifications $oldLockScreenNotifications")
				if (oldPrivateLockContent == "null") runShell("settings delete secure lock_screen_allow_private_notifications")
				else runShell("settings put secure lock_screen_allow_private_notifications $oldPrivateLockContent")
			}
			runShell("wm dismiss-keyguard")
			org.koitharu.kotatsu.EmulatorTestState.wakeAndDismissUnsecuredKeyguard()
			val instrumentation = InstrumentationRegistry.getInstrumentation()
			val nextAction = notification.actions.first {
				it.title == context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_read_next)
			}
			val nextReader = awaitPendingIntentActivity(nextAction.actionIntent, NovelReaderActivity::class.java)
			assertTrue("Read next action opens the EPUB reader", nextReader.contains(NovelReaderActivity::class.java.name))
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", items[2].id)).use { scenario ->
				awaitReader(scenario)
				scenario.onActivity { activity ->
					assertEquals("Read next opens the next available unread volume", items[2].id, activity.intent.getStringExtra("book"))
				}
			}
			val seriesAction = notification.actions.first {
				it.title == context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_view_series)
			}.actionIntent
			val mainActivity = awaitPendingIntentActivity(seriesAction,
				org.koitharu.kotatsu.main.ui.MainActivity::class.java)
			assertTrue("View series action opens Roveli", mainActivity.contains(org.koitharu.kotatsu.main.ui.MainActivity::class.java.name))
			runShell("cmd statusbar collapse")
			val seriesUi = awaitVisibleText(seriesName)
			assertTrue("View series action opens the recommended title's series", seriesUi.contains(seriesName))
			val actionTitles = notification.actions.map { it.title.toString() }
			assertTrue(actionTitles.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_read_next)))
			assertTrue(actionTitles.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_view_series)))
			assertEquals("Series event is durably acknowledged once recommendation is delivered",
				ReadingAchievementEntity.DELIVERED, database.getReadingAchievementDao().find("title:${completedManga.id}:series")?.deliveryState)
			assertEquals("Completion event remains independently pending",
				ReadingAchievementEntity.PENDING, database.getReadingAchievementDao().find("title:${completedManga.id}:completed")?.deliveryState)
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerId?.let { WorkManager.getInstance(context).cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			items.forEach { item ->
				val manga = runCatching { novels.mangaForBookId(item.id) }
					.getOrElse { novels.asManga(item, false) }
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
				runCatching { history.delete(manga) }
				novels.permanentlyDeleteRecord(manga)
				novels.store.delete(item.id)
			}
			fixtures.forEach(File::delete)
			fun restore(name: String, snapshot: Map<String, *>) {
				val editor = context.getSharedPreferences(name, 0).edit().clear()
				snapshot.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restore("reading-companion-delivery", oldDelivery)
			restore("novel-reading", oldNovelPreferences)
			restore("community", oldCommunityPreferences)
			val editor = defaults.edit().clear()
			oldDefaults.forEach { (key, value) -> when (value) {
				is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
				is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
				is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			editor.commit()
		}
	}

	@Test(timeout = 180_000L) fun workManagerDeliveryPublishesMeasuredEpubEstimate(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val title = "Golden Son ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val defaultPreferences = PreferenceManager.getDefaultSharedPreferences(context)
		val oldDefaultPreferences = defaultPreferences.all.toMap()
		val deliveryPreferences = context.getSharedPreferences("reading-companion-delivery", 0)
		val oldDeliveryPreferences = deliveryPreferences.all.toMap()
		val oldNovelPreferences = context.getSharedPreferences("novel-reading", 0).all.toMap()
		val oldPacePreferences = context.getSharedPreferences("reading-pace-measurements", 0).all.toMap()
		val companionSettings = ReadingCompanionSettings(context)
		var book: NovelStore.LocalBook? = null
		val workerIds = mutableListOf<java.util.UUID>()
		try {
			grantNotificationPermissionForCurrentUser()
			assertTrue("POST_NOTIFICATIONS must be granted for delivery verification", context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)
			defaultPreferences.edit()
				.putBoolean(AppSettings.KEY_STATS_ENABLED, true)
				.putBoolean(AppSettings.KEY_INCOGNITO_MODE, false)
				.commit()
			writeEpub(fixture, title, wordCount = 3_000)
			novels.importEpub(Uri.fromFile(fixture))
			book = novels.store.list().single { it.book.title == title }
			val mangaId = novels.mangaForBookId(book.id).id
			context.getSharedPreferences("novel-reading", 0).edit()
				.putBoolean("autoScroll", false)
				.putBoolean("pageReader", false)
				.putBoolean("lineGuideEnabled", false)
				.commit()
		val now = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(2)
		ReadingCompanionClock.setForTest(now)
			val zone = ZoneId.systemDefault()
			var previousStatsPreference: Boolean? = null
			var statsPreferenceWasPresent = false
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitReader(scenario)
				scenario.onActivity { activity ->
					val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
					statsPreferenceWasPresent = prefs.contains(AppSettings.KEY_STATS_ENABLED)
					previousStatsPreference = prefs.getBoolean(AppSettings.KEY_STATS_ENABLED, false)
					prefs.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, false).commit()
					runBlocking {
						for (step in 0..2) {
							val from = step / 5f
							activity.novels.recordReadingSession(book, 0, from + .2f,
								now - TimeUnit.HOURS.toMillis(2) + step * 60_000L, 60_000L, 0, from, measurePace = true)
						}
					}
					val binding = org.koitharu.kotatsu.core.ui.BaseActivity::class.java
						.getDeclaredField("viewBinding").apply { isAccessible = true }.get(activity)
					val webView = binding.javaClass.getDeclaredField("text").apply { isAccessible = true }.get(binding)
				webView.javaClass.getMethod("scrollToFraction", Float::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
					.invoke(webView, .6f, false)
				val visiblePosition = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }.invoke(activity) as Float
				assertEquals("Fixture moves the real reader viewport to the saved location", .6f, visiblePosition, .02f)
				}
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
				scenario.onActivity { activity ->
					assertEquals("Pause persists the visible reader location", .6f, activity.novels.store.resumePosition(book.id, 0), .02f)
					val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
					val edit = prefs.edit()
					if (statsPreferenceWasPresent) edit.putBoolean(AppSettings.KEY_STATS_ENABLED, previousStatsPreference ?: false)
					else edit.remove(AppSettings.KEY_STATS_ENABLED)
					edit.commit()
				}
			}
			assertTrue("Real reader progress must persist before its stats sessions", database.getHistoryDao().find(mangaId) != null)
			assertEquals(listOf(600L, 600L, 600L), readingPace.epubWordsPerMinute(mangaId))
			for (daysAgo in 0..13) {
				val readingStart = LocalDate.now(zone).minusDays(daysAgo.toLong()).atTime(LocalTime.now(zone).minusHours(2))
					.atZone(zone).toInstant().toEpochMilli()
				database.getStatsDao().addDuration(mangaId, readingStart, TimeUnit.MINUTES.toMillis(6))
			}

			companionSettings.enabled = true
			val workerLocalNow = java.time.Instant.ofEpochMilli(now).atZone(zone)
			companionSettings.enabledDays = setOf(workerLocalNow.dayOfWeek)
			companionSettings.reminderTime = workerLocalNow.toLocalTime().minusMinutes(1)
			companionSettings.quietStart = LocalTime.MIDNIGHT
			companionSettings.quietEnd = LocalTime.MIDNIGHT
			companionSettings.dailyGoalMinutes = 0
			companionSettings.inactivityDays = 30
			companionSettings.maxPerDay = 1
			companionSettings.showTitle = true
			companionSettings.tone = CompanionTone.WITTY
			companionSettings.explicit = false
			companionSettings.lastNotifiedAt = 0L
			deliveryPreferences.edit().putInt("count_${workerLocalNow.toLocalDate()}", 0).commit()

			val request = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			val overlappingRequest = OneTimeWorkRequestBuilder<ReadingCompanionWorker>().build()
			workerIds += request.id
			workerIds += overlappingRequest.id
			WorkManager.getInstance(context).enqueue(listOf(request, overlappingRequest)).result.get(10, TimeUnit.SECONDS)
			val workManager = WorkManager.getInstance(context)
			val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(60)
			var workInfo = checkNotNull(workManager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
			var overlappingWorkInfo = checkNotNull(workManager.getWorkInfoById(overlappingRequest.id).get(10, TimeUnit.SECONDS))
			while ((!workInfo.state.isFinished || !overlappingWorkInfo.state.isFinished) && SystemClock.elapsedRealtime() < deadline) {
				SystemClock.sleep(100L)
				workInfo = checkNotNull(workManager.getWorkInfoById(request.id).get(10, TimeUnit.SECONDS))
				overlappingWorkInfo = checkNotNull(workManager.getWorkInfoById(overlappingRequest.id).get(10, TimeUnit.SECONDS))
			}
			assertEquals("Production Hilt worker must finish", WorkInfo.State.SUCCEEDED, workInfo.state)
			assertEquals("Overlapping worker must finish", WorkInfo.State.SUCCEEDED, overlappingWorkInfo.state)
			assertEquals("Concurrent delivery must reserve one daily notification", 1,
				deliveryPreferences.getInt("count_${workerLocalNow.toLocalDate()}", 0))

			val notification = NotificationManagerCompat.from(context).activeNotifications
				.singleOrNull { it.tag == "reading-companion" && it.id == 2056 }
				?: throw AssertionError("Worker did not publish its production notification")
			val expectedTitle = CompanionTemplates.render(
				CompanionKind.CONTINUE, CompanionTone.WITTY, false, workerLocalNow.dayOfYear,
				resolve = { context.resources.getStringArray(it).toList() },
			)
			assertEquals("Notification title uses selected, non-explicit personality", expectedTitle,
				notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString())
			val body = notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Notification names real EPUB", body.contains(title))
			assertTrue("Notification includes actual progress", body.contains("60%"))
			assertTrue("Notification includes measured remaining time: $body", body.contains("About 2 minutes of reading remain"))
			assertTrue("Notification includes daily-history estimate: $body", body.contains("finish within a day"))
			assertTrue("Explicit language stays off", !body.contains("damn") && !expectedTitle.contains("damn"))
			val actions = notification.notification.actions.map { it.title.toString() }
			assertTrue(actions.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_continue)))
			assertTrue(actions.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_snooze)))
			assertTrue(actions.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_library)))
			assertTrue(actions.contains(context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_statistics)))
			val publicText = notification.notification.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT).toString()
			assertTrue("Public lock-screen version hides the title", !publicText.contains(title))
			assertEquals("Worker leaves the exact saved EPUB fraction intact before action", .6f, novels.store.resumePosition(book.id, 0), 0.005f)
			val savedLocator = novels.store.readingLocator(book.id, 0, book.book.chapters[0].path)
			assertTrue("Worker preserves a current locator for the saved chapter: $savedLocator",
				savedLocator?.contains("\"path\":\"${book.book.chapters[0].path}\"") == true &&
					savedLocator.contains("\"quote\":\""))
			InstrumentationRegistry.getInstrumentation().uiAutomation
				.executeShellCommand("cmd statusbar expand-notifications")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			awaitNotificationShadeText(listOf(
				notification.notification.extras.getCharSequence(android.app.Notification.EXTRA_TITLE).toString(),
				body,
			))
			InstrumentationRegistry.getInstrumentation().uiAutomation
				.executeShellCommand("screencap -p /sdcard/reading-companion-measured-worker-notification.png")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			val instrumentation = InstrumentationRegistry.getInstrumentation()
			instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			instrumentation.uiAutomation.executeShellCommand("wm dismiss-keyguard")
				.use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			SystemClock.sleep(300L)
			assertTrue("Emulator keyguard and notification shade are dismissed before Continue action",
				!checkNotNull(context.getSystemService(android.app.KeyguardManager::class.java)).isKeyguardLocked)
			val continueAction = notification.notification.actions.first {
				it.title == context.getString(org.koitharu.kotatsu.R.string.reading_companion_action_continue)
			}.actionIntent
			val foreground = awaitPendingIntentActivity(continueAction, NovelReaderActivity::class.java)
			assertTrue("Continue action opens the EPUB reader", foreground.contains(NovelReaderActivity::class.java.name))
			assertEquals("Continue action preserves saved chapter", 0, novels.store.resumeChapter(book.id))
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitReader(scenario)
				scenario.onActivity { activity ->
					assertEquals("Continue action addresses the saved EPUB", book.id, activity.intent.getStringExtra("book"))
				}
				val restoreDeadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
				var resumedPosition = -1f
				do {
					scenario.onActivity { activity ->
						resumedPosition = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }.invoke(activity) as Float
					}
					if (kotlin.math.abs(resumedPosition - .6f) > .02f) SystemClock.sleep(100L)
				} while (kotlin.math.abs(resumedPosition - .6f) > .02f && SystemClock.elapsedRealtime() < restoreDeadline)
				assertEquals("EPUB reader visibly restores the saved fraction", .6f, resumedPosition, .02f)
			}
		} finally {
			ReadingCompanionClock.setForTest(null)
			workerIds.forEach { WorkManager.getInstance(context).cancelWorkById(it).result.get(10, TimeUnit.SECONDS) }
			NotificationManagerCompat.from(context).cancel("reading-companion", 2056)
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				novels.permanentlyDeleteRecord(manga)
				novels.store.delete(it.id)
			}
			fixture.delete()
			fun restorePreferences(name: String, previous: Map<String, *>) {
				val editor = context.getSharedPreferences(name, 0).edit().clear()
				previous.forEach { (key, value) -> when (value) {
					is String -> editor.putString(key, value)
					is Int -> editor.putInt(key, value)
					is Long -> editor.putLong(key, value)
					is Float -> editor.putFloat(key, value)
					is Boolean -> editor.putBoolean(key, value)
					is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
				} }
				editor.commit()
			}
			restorePreferences("reading-companion-delivery", oldDeliveryPreferences)
			restorePreferences("novel-reading", oldNovelPreferences)
			restorePreferences("reading-pace-measurements", oldPacePreferences)
			defaultPreferences.edit().clear().also { editor -> oldDefaultPreferences.forEach { (key, value) -> when (value) {
				is String -> editor.putString(key, value); is Int -> editor.putInt(key, value); is Long -> editor.putLong(key, value)
				is Float -> editor.putFloat(key, value); is Boolean -> editor.putBoolean(key, value)
				is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
			} } }.commit()
		}
	}

	@Test fun actualReaderSessionAppearsInKotatsuStatsAndEpubFilter(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Statistics reader flow ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val previousStatsEnabled = preferences.contains(AppSettings.KEY_STATS_ENABLED) to settings.isStatsEnabled
		val previousNovelPrefs = context.getSharedPreferences("novel-reading", 0).all.toMap()
		var book: NovelStore.LocalBook? = null
		try {
			preferences.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			writeEpub(fixture, title)
			novels.importEpub(Uri.fromFile(fixture))
			book = novels.store.list().single { it.book.title == title }
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java).putExtra("book", book.id)).use { scenario ->
				awaitReader(scenario)
				SystemClock.sleep(3_000L)
			}
			val mangaId = novels.mangaForBookId(book.id).id
			awaitStats(mangaId)
			val sessions = database.getStatsDao().findAll(mangaId)
			assertTrue("Reader stores elapsed time without treating EPUB text as manga pages", sessions.any { it.duration >= 1_000L && it.pages == 0 })
			val combined = statistics.getReadingStats(StatsPeriod.ALL, emptySet())
			assertTrue("Combined Kotatsu statistics include the read EPUB", combined.any { it.manga?.id == mangaId })
			val epubOnly = statistics.getReadingStats(StatsPeriod.ALL, emptySet(), epubOnly = true)
			assertTrue("EPUB filter includes this title", epubOnly.any { it.manga?.id == mangaId })
			assertTrue("EPUB filter excludes non-EPUB entries", epubOnly.all { it.manga?.epubId() != null })
			val manga = novels.mangaForBookId(book.id)
			val individual = statistics.getEpubStats(manga, StatsPeriod.WEEK)
			val dashboardSnapshot = statistics.getDashboardSnapshot(emptySet(), mangaId)
			val dashboardForBook = ReadingDashboardCalculator.calculate(
				dashboardSnapshot.sessions,
				StatsPeriod.WEEK,
				DashboardContentType.EPUB,
			)
			assertEquals("Per-book duration matches the filtered dashboard", dashboardForBook.totalDuration, individual.dashboard.totalDuration)
			assertTrue("Per-book activity bins contain the reader session", individual.dashboard.bins.any { it.duration > 0L })
			assertEquals("Filtered query returns only this book's session", setOf(mangaId), dashboardSnapshot.sessions.map { it.mangaId }.toSet())
			ActivityScenario.launch<StatsActivity>(Intent(context, StatsActivity::class.java)).use { scenario ->
				val deadline = SystemClock.elapsedRealtime() + 15_000L
				while (SystemClock.elapsedRealtime() < deadline) {
					var titleReady = false
					scenario.onActivity { activity -> titleReady = activity.viewBinding.dashboardContent.hasText(title) }
					if (titleReady) break
					SystemClock.sleep(100L)
				}
				scenario.onActivity { activity ->
					assertTrue("Recorded EPUB title appears in native dashboard", activity.viewBinding.dashboardContent.hasText(title))
					assertTrue("EPUB metadata appears in title row", activity.viewBinding.dashboardContent.hasText(context.getString(org.koitharu.kotatsu.R.string.novel_collection)))
				}
			}
			ActivityScenario.launch<StatsActivity>(Intent(context, StatsActivity::class.java)
				.putExtra(org.koitharu.kotatsu.core.nav.AppRouter.EXTRA_STATS_MANGA_ID, mangaId)
				.putExtra(org.koitharu.kotatsu.core.nav.AppRouter.EXTRA_STATS_PERIOD, StatsPeriod.WEEK.ordinal)).use { scenario ->
				val deadline = SystemClock.elapsedRealtime() + 15_000L
				while (SystemClock.elapsedRealtime() < deadline) {
					var titleReady = false
					scenario.onActivity { activity -> titleReady = activity.viewBinding.dashboardContent.hasText(title) }
					if (titleReady) break
					SystemClock.sleep(100L)
				}
				scenario.onActivity { activity ->
					assertTrue("Full statistics preserves selected title", activity.viewBinding.dashboardContent.hasText(context.getString(org.koitharu.kotatsu.R.string.dashboard_title_filter, title)))
					assertTrue("Full statistics shows the selected title duration", activity.viewBinding.dashboardContent.hasText(formatDuration(individual.dashboard.totalDuration)))
				}
				scenario.onActivity { activity -> activity.router.showStatisticSheet(manga) }
				var sheet: MangaStatsSheet? = null
				val sheetDeadline = SystemClock.elapsedRealtime() + 10_000L
				while (SystemClock.elapsedRealtime() < sheetDeadline) {
					scenario.onActivity { activity -> sheet = activity.supportFragmentManager.fragments.filterIsInstance<MangaStatsSheet>().firstOrNull() }
					if (sheet?.view != null) break
					SystemClock.sleep(100L)
				}
				val sheetView = checkNotNull(sheet?.view) { "Native EPUB statistics bottom sheet did not open" }
				assertEquals(formatDuration(individual.dashboard.totalDuration), sheetView.findViewById<android.widget.TextView>(org.koitharu.kotatsu.R.id.textView_epub_time).text.toString())
				assertEquals(android.view.View.VISIBLE, sheetView.findViewById<org.koitharu.kotatsu.stats.ui.views.BarChartView>(org.koitharu.kotatsu.R.id.chartView).visibility)
				assertEquals(android.view.View.GONE, sheetView.findViewById<android.widget.TextView>(org.koitharu.kotatsu.R.id.textView_pages).visibility)
				assertTrue("EPUB statistics sheet is visible before screenshot", sheetView.isShown)
				awaitApplicationText(listOf(title, formatDuration(individual.dashboard.totalDuration)))
				InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
					"screencap -p /sdcard/roveli-epub-statistics-2063.png",
				).use { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText() }
			}
		} finally {
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				runCatching { history.delete(manga) }
				novels.store.delete(it.id)
			}
			fixture.delete()
			preferences.edit().apply {
				if (previousStatsEnabled.first) putBoolean(AppSettings.KEY_STATS_ENABLED, previousStatsEnabled.second)
				else remove(AppSettings.KEY_STATS_ENABLED)
			}.commit()
			val novelPreferences = context.getSharedPreferences("novel-reading", 0)
			val edit = novelPreferences.edit().clear()
			previousNovelPrefs.forEach { (key, value) -> when (value) {
				is String -> edit.putString(key, value)
				is Int -> edit.putInt(key, value)
				is Long -> edit.putLong(key, value)
				is Float -> edit.putFloat(key, value)
				is Boolean -> edit.putBoolean(key, value)
				is Set<*> -> edit.putStringSet(key, value.filterIsInstance<String>().toSet())
			} }
			edit.commit()
		}
	}

	@Test fun incognitoReaderDoesNotWriteKotatsuStats(): Unit = runBlocking {
		hiltRule.inject()
		val title = "Private statistics reader ${System.nanoTime()}"
		val fixture = File(context.cacheDir, "${title.hashCode()}.epub")
		val preferences = PreferenceManager.getDefaultSharedPreferences(context)
		val previousStatsEnabled = preferences.contains(AppSettings.KEY_STATS_ENABLED) to settings.isStatsEnabled
		var book: NovelStore.LocalBook? = null
		try {
			preferences.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			writeEpub(fixture, title, wordCount = 1_000)
			novels.importEpub(Uri.fromFile(fixture))
			book = novels.store.list().single { it.book.title == title }
			val mangaId = novels.mangaForBookId(book.id).id
			val chapterPath = book.book.chapters.first().path
			novels.store.saveReadingPosition(book.id, 0, chapterPath, .35f, 2, 17, 800, 1200, "incognito-test")
			novels.recordHistory(book, 0, .35f, restore = true)
			val historyBefore = database.getHistoryDao().find(mangaId)
			val statsBefore = database.getStatsDao().findAll(mangaId)
			val paceBefore = readingPace.epubWordsPerMinute(mangaId)
			val achievementCountBefore = database.openHelper.readableDatabase
				.query("SELECT COUNT(*) FROM reading_achievements WHERE title_id = ?", arrayOf(mangaId.toString()))
				.use { check(it.moveToFirst()); it.getInt(0) }
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java)
				.putExtra("book", book.id).putExtra(ReaderIntent.EXTRA_INCOGNITO, true)).use { scenario ->
				awaitReader(scenario)
				scenario.onActivity { activity ->
					activity.findViewById<NovelWebView>(org.koitharu.kotatsu.R.id.text).scrollToFraction(.75f)
				}
				var privatePosition = 0f
				val positionDeadline = SystemClock.elapsedRealtime() + 5_000L
				while (privatePosition <= .35f && SystemClock.elapsedRealtime() < positionDeadline) {
					scenario.onActivity { activity ->
						val method = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }
						privatePosition = method.invoke(activity) as Float
					}
					if (privatePosition <= .35f) SystemClock.sleep(50L)
				}
				assertTrue("Private EPUB reader moves beyond the seeded resume position: $privatePosition", privatePosition > .35f)
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
				awaitReader(scenario)
				var foregroundPosition = 0f
				val foregroundDeadline = SystemClock.elapsedRealtime() + 5_000L
				while (foregroundPosition == 0f && SystemClock.elapsedRealtime() < foregroundDeadline) {
					scenario.onActivity { activity ->
						foregroundPosition = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }.invoke(activity) as Float
					}
					if (foregroundPosition == 0f) SystemClock.sleep(50L)
				}
				assertEquals("Private EPUB location survives background and foreground without persistence", privatePosition, foregroundPosition, .08f)
				SystemClock.sleep(1_200L)
				scenario.recreate()
				awaitReader(scenario)
				var recreatedPosition = 0f
				var recreationState = "unavailable"
				val recreateDeadline = SystemClock.elapsedRealtime() + 5_000L
				while (recreatedPosition == 0f && SystemClock.elapsedRealtime() < recreateDeadline) {
					scenario.onActivity { activity ->
						val method = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }
						recreatedPosition = method.invoke(activity) as Float
						val restore = NovelReaderActivity::class.java.getDeclaredField("restorePosition").apply { isAccessible = true }.getFloat(activity)
						val ready = NovelReaderActivity::class.java.getDeclaredField("documentReady").apply { isAccessible = true }.getBoolean(activity)
						val text = activity.findViewById<NovelWebView>(org.koitharu.kotatsu.R.id.text)
						recreationState = "ready=$ready restore=$restore range=${text.readingRange()} scrollY=${text.scrollY} height=${text.height} contentHeight=${text.contentHeight}"
					}
					if (recreatedPosition == 0f) SystemClock.sleep(50L)
				}
				assertEquals("Recreated private EPUB reader restores its in-memory position ($recreationState)", privatePosition, recreatedPosition, .08f)
			}
			assertEquals("Incognito leaves existing history unchanged", historyBefore, database.getHistoryDao().find(mangaId))
			assertEquals("Incognito leaves exact EPUB resume position unchanged", .35f, novels.store.lastPosition(book.id, 0))
			assertEquals("Incognito adds no statistics", statsBefore, database.getStatsDao().findAll(mangaId))
			assertEquals("Incognito adds no pace measurements", paceBefore, readingPace.epubWordsPerMinute(mangaId))
			val achievementCountAfter = database.openHelper.readableDatabase
				.query("SELECT COUNT(*) FROM reading_achievements WHERE title_id = ?", arrayOf(mangaId.toString()))
				.use { check(it.moveToFirst()); it.getInt(0) }
			assertEquals("Incognito adds no persisted achievement input", achievementCountBefore, achievementCountAfter)
			ActivityScenario.launch<NovelReaderActivity>(Intent(context, NovelReaderActivity::class.java)
				.putExtra("book", book.id).putExtra(ReaderIntent.EXTRA_INCOGNITO, false)).use { scenario ->
				awaitReader(scenario)
				scenario.onActivity { activity ->
					activity.findViewById<NovelWebView>(org.koitharu.kotatsu.R.id.text).scrollToFraction(.55f)
				}
				var normalPosition = 0f
				val normalDeadline = SystemClock.elapsedRealtime() + 5_000L
				while (normalPosition < .5f && SystemClock.elapsedRealtime() < normalDeadline) {
					scenario.onActivity { activity ->
						normalPosition = activity.javaClass.getDeclaredMethod("position").apply { isAccessible = true }.invoke(activity) as Float
					}
					if (normalPosition < .5f) SystemClock.sleep(50L)
				}
				assertTrue("Normal EPUB session advances after private session: $normalPosition", normalPosition >= .5f)
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
			}
			assertEquals("Normal EPUB session persists its new position", .55f, novels.store.lastPosition(book.id, 0), .08f)
			assertTrue("Normal EPUB session records statistics after private session", database.getStatsDao().findAll(mangaId).isNotEmpty())
		} finally {
			book?.let {
				val manga = novels.mangaForBookId(it.id)
				novels.store.delete(it.id)
				novels.permanentlyDeleteRecord(manga)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(manga.id))
				database.openHelper.writableDatabase.execSQL("DELETE FROM reading_achievements WHERE title_id = ?", arrayOf(manga.id))
			}
			fixture.delete()
			preferences.edit().apply {
				if (previousStatsEnabled.first) putBoolean(AppSettings.KEY_STATS_ENABLED, previousStatsEnabled.second)
				else remove(AppSettings.KEY_STATS_ENABLED)
			}.commit()
		}
	}

	@Test fun incognitoComicReaderDoesNotChangePersistedReadingState(): Unit = runBlocking {
		hiltRule.inject()
		ensureWorkManagerInitialized()
		val fixture = File(context.cacheDir, "Roveli private comic ${System.nanoTime()}.cbz")
		var comic: org.koitharu.kotatsu.parsers.model.Manga? = null
		try {
			writeComic(fixture, pageCount = 4)
			val imported = localMangaImporter.import(Uri.fromFile(fixture))
			comic = localManga.getDetails(imported.manga)
			val chapter = checkNotNull(comic!!.chapters?.single())
			history.addOrUpdate(comic!!, chapter.id, page = 0, scroll = 0, percent = 0f, force = true, notifyTracking = false)
			val historyBefore = checkNotNull(database.getHistoryDao().find(comic!!.id))
			val statsBefore = database.getStatsDao().findAll(comic!!.id)
			val paceBefore = readingPace.mangaMillisPerPage(comic!!.id)
			val achievementCountBefore = database.openHelper.readableDatabase
				.query("SELECT COUNT(*) FROM reading_achievements WHERE title_id = ?", arrayOf(comic!!.id.toString()))
				.use { check(it.moveToFirst()); it.getInt(0) }

			ActivityScenario.launch<ReaderActivity>(
				ReaderIntent.Builder(context).manga(comic!!).incognito()
					.state(org.koitharu.kotatsu.reader.ui.ReaderState(chapter.id, page = 1, scroll = 0))
					.build().intent,
			).use { scenario ->
				SystemClock.sleep(6_000L)
				scenario.onActivity { activity ->
					val initial = awaitMangaReaderState(activity)
					assertEquals("Private reader restores the requested page in the actual reader", 1, initial.page)
				}
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
				scenario.onActivity { activity ->
					assertEquals("Private comic page survives background and foreground", 1, awaitMangaReaderState(activity).page)
				}
				scenario.recreate()
				SystemClock.sleep(2_000L)
				scenario.onActivity { activity ->
					assertEquals("Recreated incognito comic reader keeps the explicit in-memory page request", 1, awaitMangaReaderState(activity).page)
				}
			}

			assertEquals("Incognito leaves seeded history and page anchor unchanged", historyBefore, database.getHistoryDao().find(comic!!.id))
			assertEquals("Incognito adds no statistics", statsBefore, database.getStatsDao().findAll(comic!!.id))
			assertEquals("Incognito adds no pace samples", paceBefore, readingPace.mangaMillisPerPage(comic!!.id))
			val achievementCountAfter = database.openHelper.readableDatabase
				.query("SELECT COUNT(*) FROM reading_achievements WHERE title_id = ?", arrayOf(comic!!.id.toString()))
				.use { check(it.moveToFirst()); it.getInt(0) }
			assertEquals("Incognito adds no persisted achievement input", achievementCountBefore, achievementCountAfter)
			ActivityScenario.launch<ReaderActivity>(ReaderIntent.Builder(context).manga(comic!!)
				.state(org.koitharu.kotatsu.reader.ui.ReaderState(chapter.id, page = 2, scroll = 0)).build().intent).use { scenario ->
				scenario.onActivity { activity -> assertEquals("Normal comic session starts on its explicit page", 2, awaitMangaReaderState(activity).page) }
				scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
			}
			assertEquals("Normal comic session persists its new page", 2, database.getHistoryDao().find(comic!!.id)?.page)
		} finally {
			comic?.let {
				history.delete(it)
				localManga.delete(it)
				database.openHelper.writableDatabase.execSQL("DELETE FROM stats WHERE manga_id = ?", arrayOf(it.id))
			}
			fixture.delete()
		}
	}

	@Test fun twentyBookRemovalScenarioKeepsHistoryAndExactReimportIdentity(): Unit = runBlocking {
		hiltRule.inject()
		val defaultPrefs = PreferenceManager.getDefaultSharedPreferences(context)
		val statsSetting = defaultPrefs.contains(AppSettings.KEY_STATS_ENABLED) to settings.isStatsEnabled
		val priorPrefs = context.getSharedPreferences("novel-reading", 0).all.toMap()
		val baselineCount = novels.store.storedBookCount()
		val priorSnapshot = statistics.getDashboardSnapshot(emptySet())
		val priorDashboard = ReadingDashboardCalculator.calculate(priorSnapshot.sessions, StatsPeriod.ALL, DashboardContentType.ALL)
		val fixtures = (0 until 20).map { index -> File(context.cacheDir, "scenario-${System.nanoTime()}-$index.epub") }
		val imported = mutableListOf<NovelStore.LocalBook>()
		val mangas = mutableListOf<org.koitharu.kotatsu.parsers.model.Manga>()
		try {
			defaultPrefs.edit().putBoolean(AppSettings.KEY_STATS_ENABLED, true).commit()
			fixtures.forEachIndexed { index, file ->
				writeScenarioEpub(file, "Storage scenario ${index + 1}", "Scenario series ${index % 3}")
				val id = novels.importEpubBook(Uri.fromFile(file))
				val item = novels.store.open(id)
				imported += item
				val manga = novels.mangaForBookId(id)
				novels.series.createAndAssign("Custom series ${index % 2}", id, index + 1.0)
				novels.store.settings().edit().putString("$id.customTitle", "Scenario override $index").commit()
				novels.store.saveReadingPosition(id, 0, item.book.chapters[0].path, .45f, 0, 123, 1080, 1920, "scenario-layout")
				novels.setBookmark(item, 0, .45f, true)
				novels.recordHistory(item, 0, if (index < 15) 1f else .5f,
					recordedAt = System.currentTimeMillis() - (index % 10) * 86_400_000L, restore = true)
				statistics.recordEpubSession(manga.id, System.currentTimeMillis() - (index % 10) * 86_400_000L, 60_000L + index)
			}
			assertEquals(20, imported.map { it.id }.distinct().size)
			assertEquals(baselineCount + 20, novels.store.storedBookCount())
			val before = statistics.getDashboardSnapshot(emptySet())
			val beforeDashboard = ReadingDashboardCalculator.calculate(before.sessions, StatsPeriod.ALL, DashboardContentType.ALL)
			mangas.addAll(imported.map { novels.mangaForBookId(it.id) })
			val ids = mangas.map { it.id }.toSet()
			assertEquals(20, beforeDashboard.titleCount - priorDashboard.titleCount)
			assertEquals(20, before.sessions.count { it.mangaId in ids })
			val retainedBookStats = statistics.getEpubStats(mangas[0], StatsPeriod.ALL).dashboard
			assertEquals(15, imported.take(15).count { database.getHistoryDao().findProgress(novels.mangaForBookId(it.id).id) == 1f })
			val bytesAfterImport = novels.store.storedBookBytes()
			val archiveBytes = imported.take(15).sumOf { novels.store.file(it.id).length() }
			imported.take(15).forEachIndexed { index, _ -> localManga.delete(mangas[index]) }
			assertEquals(baselineCount + 5, novels.store.storedBookCount())
			assertEquals(bytesAfterImport - archiveBytes, novels.store.storedBookBytes())
			assertTrue(imported.take(15).all { !novels.store.file(it.id).exists() })
			assertTrue(imported.take(15).all { File(novels.store.storageDirectory(), "${it.id}.cover").isFile })
			assertTrue(bookmarks.observeBookmarks(mangas[0]).first().isNotEmpty())
			val historical = novels.details(mangas[0])
			assertEquals("Storage scenario 1", historical.title)
			assertEquals("An original test novel featuring Storage scenario 1", historical.description)
			assertTrue(historical.chapters.orEmpty().isEmpty())
			val removedBookStats = statistics.getEpubStats(mangas[0], StatsPeriod.ALL)
			assertEquals(retainedBookStats.totalDuration, removedBookStats.dashboard.totalDuration)
			assertEquals(retainedBookStats.dayDurations, removedBookStats.dashboard.dayDurations)
			assertEquals(false, removedBookStats.isOnDevice)
			val retainedMeta = NovelSeriesDatabase(context).use { it.metadata(imported[0].id) }
			assertEquals("Mira Vale", retainedMeta?.author)
			assertEquals("Custom series 0", retainedMeta?.series)
			assertEquals(1.0, retainedMeta?.volume ?: -1.0, 0.0)
			val after = statistics.getDashboardSnapshot(emptySet())
			val afterDashboard = ReadingDashboardCalculator.calculate(after.sessions, StatsPeriod.ALL, DashboardContentType.ALL)
			assertEquals(beforeDashboard.totalDuration, afterDashboard.totalDuration)
			assertEquals(beforeDashboard.dailyAverage, afterDashboard.dailyAverage)
			assertEquals(beforeDashboard.titleCount, afterDashboard.titleCount)
			assertEquals(beforeDashboard.currentStreak, afterDashboard.currentStreak)
			assertEquals(beforeDashboard.bestStreak, afterDashboard.bestStreak)
			assertEquals(beforeDashboard.dayDurations, afterDashboard.dayDurations)
			assertEquals(beforeDashboard.contentDurations, afterDashboard.contentDurations)
			assertEquals(beforeDashboard.titleDurations, afterDashboard.titleDurations)
			assertEquals(20, afterDashboard.titleCount - priorDashboard.titleCount)
			val backup = novels.series.backupRecords(novels.store)
			assertEquals(20, backup.count { it.title?.startsWith("Storage scenario") == true })
			assertTrue(backup.first { it.book == imported[0].id }.coverData != null)
			novels.store.deleteHistoricalAssets(imported[0].id)
			novels.series.restore(backup)
			novels.series.restoreAssets(backup, novels.store)
			assertTrue(File(novels.store.storageDirectory(), "${imported[0].id}.cover").isFile)
			assertEquals("Scenario override 0", novels.store.settings().getString("${imported[0].id}.customTitle", null))
			val reimportedId = novels.importEpubBook(Uri.fromFile(fixtures[0]))
			assertEquals(imported[0].id, reimportedId)
			val reimportedStats = statistics.getEpubStats(mangas[0], StatsPeriod.ALL)
			assertEquals(retainedBookStats.totalDuration, reimportedStats.dashboard.totalDuration)
			assertEquals(retainedBookStats.dayDurations, reimportedStats.dashboard.dayDurations)
			assertEquals(true, reimportedStats.isOnDevice)
			assertEquals(baselineCount + 6, novels.store.storedBookCount())
			assertEquals(20, statistics.getDashboardSnapshot(emptySet()).titles.keys.count { it in ids })
			assertEquals(before.sessions.count { it.mangaId in ids }, statistics.getDashboardSnapshot(emptySet()).sessions.count { it.mangaId in ids })
			assertEquals(0 to 123, novels.store.exactScrollOffset(imported[0].id, 0, imported[0].book.chapters[0].path, 1080, 1920, "scenario-layout"))
			novels.permanentlyDeleteRecord(mangas[1])
			assertTrue(database.getStatsDao().findAll(mangas[1].id).isEmpty())
			assertEquals(beforeDashboard.totalDuration - (60_000L + 1),
				ReadingDashboardCalculator.calculate(statistics.getDashboardSnapshot(emptySet()).sessions, StatsPeriod.ALL, DashboardContentType.ALL).totalDuration)
		} finally {
			imported.forEachIndexed { index, item ->
				runCatching { novels.permanentlyDeleteRecord(mangas[index]) }
				novels.store.file(item.id).delete()
				novels.store.deleteHistoricalAssets(item.id)
				novels.series.deleteRecord(item.id)
				database.getMangaDao().find(mangas[index].id)?.let { database.getMangaDao().delete(listOf(it.manga)) }
			}
			fixtures.forEach(File::delete)
			defaultPrefs.edit().apply {
				if (statsSetting.first) putBoolean(AppSettings.KEY_STATS_ENABLED, statsSetting.second)
				else remove(AppSettings.KEY_STATS_ENABLED)
			}.commit()
			context.getSharedPreferences("novel-reading", 0).edit().clear().apply {
				priorPrefs.forEach { (key, value) -> when (value) {
					is String -> putString(key, value); is Int -> putInt(key, value); is Long -> putLong(key, value)
					is Float -> putFloat(key, value); is Boolean -> putBoolean(key, value)
				} }
			}.commit()
		}
	}

	private fun awaitReader(scenario: ActivityScenario<NovelReaderActivity>) {
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		while (SystemClock.elapsedRealtime() < deadline) {
			var ready = false
			scenario.onActivity { activity ->
				val field = NovelReaderActivity::class.java.getDeclaredField("documentReady").apply { isAccessible = true }
				ready = field.getBoolean(activity)
			}
			if (ready) return
			SystemClock.sleep(100L)
		}
		throw AssertionError("EPUB reader did not become ready")
	}

	private fun awaitNotificationShadeText(required: List<String>): String {
		val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
		fun shell(command: String) = uiAutomation.executeShellCommand(command).use {
			android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
		}
		shell("cmd statusbar collapse")
		val currentUser = shell("am get-current-user").trim()
		shell("am start --user $currentUser -a android.intent.action.MAIN -c android.intent.category.HOME")
		SystemClock.sleep(500L)
		shell("cmd statusbar expand-notifications")
		fun visibleText(): Pair<String, String> {
			val root = checkNotNull(uiAutomation.rootInActiveWindow) { "No active accessibility window" }
			val values = mutableListOf<String>()
			fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
				node.text?.toString()?.takeIf(String::isNotBlank)?.let(values::add)
				for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
			}
			collect(root)
			return root.packageName?.toString().orEmpty() to values.joinToString("\n")
		}
		val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
		var current = visibleText()
		while ((current.first != "com.android.systemui" || required.any { it !in current.second }) &&
			SystemClock.elapsedRealtime() < deadline) {
			SystemClock.sleep(150L)
			current = visibleText()
		}
		assertEquals("Expected Android notification shade before screenshot", "com.android.systemui", current.first)
		assertTrue("Expected notification text is visible before screenshot: $required; actual: ${current.second}",
			required.all { it in current.second })
		return current.second
	}

	private fun clearNotificationShadeForScreenshot() {
		val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
		fun shell(command: String) = uiAutomation.executeShellCommand(command).use {
			android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
		}
		shell("cmd statusbar collapse")
		val currentUser = shell("am get-current-user").trim()
		shell("am start --user $currentUser -a android.intent.action.MAIN -c android.intent.category.HOME")
		SystemClock.sleep(400L)
		shell("cmd statusbar expand-notifications")
		SystemClock.sleep(300L)
		val root = uiAutomation.rootInActiveWindow
		fun findClearAll(node: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
			if (node.text?.toString() == "Clear all" && node.isClickable) return node
			for (index in 0 until node.childCount) {
				node.getChild(index)?.let { child ->
					findClearAll(child)?.let { return it }
				}
			}
			return null
		}
		root?.let(::findClearAll)?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
		shell("cmd statusbar collapse")
	}

	private fun awaitPendingIntentActivity(
		pendingIntent: android.app.PendingIntent,
		activityClass: Class<out android.app.Activity>,
	): String {
		val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
		fun shell(command: String) = automation.executeShellCommand(command).use {
			android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
		}
		shell("cmd statusbar collapse")
		pendingIntent.send()
		val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(15)
		var foreground = ""
		while (SystemClock.elapsedRealtime() < deadline) {
			val state = shell("dumpsys activity activities")
			foreground = state.lineSequence().firstOrNull { "topResumedActivity=" in it }
				?: state.lineSequence().firstOrNull { it.trimStart().startsWith("ResumedActivity:") }.orEmpty()
			if (foreground.contains(activityClass.name)) return foreground
			SystemClock.sleep(200L)
		}
		throw AssertionError("${activityClass.simpleName} did not become the foreground activity: $foreground")
	}

	private fun awaitVisibleText(required: String): String {
		val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
		automation.executeShellCommand("cmd statusbar collapse").use {
			android.os.ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
		}
		val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
		var actual = ""
		while (SystemClock.elapsedRealtime() < deadline) {
			val root = automation.rootInActiveWindow
			val values = mutableListOf<String>()
			fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
				node.text?.toString()?.takeIf(String::isNotBlank)?.let(values::add)
				for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
			}
			root?.let(::collect)
			actual = values.joinToString("\n")
			if (required in actual) return actual
			SystemClock.sleep(150L)
		}
		throw AssertionError("Expected text '$required' in visible UI: $actual")
	}

	private fun awaitSystemUiText(): String {
		val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
		val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
		var root = uiAutomation.rootInActiveWindow
		while ((root?.packageName?.toString() != "com.android.systemui") && SystemClock.elapsedRealtime() < deadline) {
			SystemClock.sleep(150L)
			root = uiAutomation.rootInActiveWindow
		}
		assertEquals("Secure lock-screen screenshot is captured from Android System UI", "com.android.systemui", root?.packageName?.toString())
		val values = mutableListOf<String>()
		fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
			node.text?.toString()?.takeIf(String::isNotBlank)?.let(values::add)
			for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
		}
		root?.let(::collect)
		return values.joinToString("\n")
	}

	private fun awaitApplicationText(required: List<String>): String {
		val uiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
		val deadline = SystemClock.elapsedRealtime() + TimeUnit.SECONDS.toMillis(10)
		fun visibleText(): Pair<String, String> {
			val root = checkNotNull(uiAutomation.rootInActiveWindow) { "No active accessibility window" }
			val values = mutableListOf<String>()
			fun collect(node: android.view.accessibility.AccessibilityNodeInfo) {
				node.text?.toString()?.takeIf(String::isNotBlank)?.let(values::add)
				for (index in 0 until node.childCount) node.getChild(index)?.let(::collect)
			}
			collect(root)
			return root.packageName?.toString().orEmpty() to values.joinToString("\n")
		}
		var current = visibleText()
		while ((current.first != context.packageName || required.any { it !in current.second }) &&
			SystemClock.elapsedRealtime() < deadline) {
			SystemClock.sleep(150L)
			current = visibleText()
		}
		assertEquals("Expected Roveli app window before screenshot", context.packageName, current.first)
		assertTrue("Expected statistics content is visible before screenshot: $required; actual: ${current.second}",
			required.all { it in current.second })
		return current.second
	}

	private fun awaitMangaReaderState(activity: ReaderActivity): org.koitharu.kotatsu.reader.ui.ReaderState {
		val getter = ReaderActivity::class.java.getDeclaredMethod("getViewModel").apply { isAccessible = true }
		val viewModel = getter.invoke(activity)
		val method = viewModel.javaClass.getDeclaredMethod("getCurrentState")
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		while (SystemClock.elapsedRealtime() < deadline) {
			val state = method.invoke(viewModel) as? org.koitharu.kotatsu.reader.ui.ReaderState
			if (state != null) return state
			SystemClock.sleep(100L)
		}
		throw AssertionError("Comic reader state did not become ready")
	}

	private fun awaitMangaReaderState(
		activity: ReaderActivity,
		expectedChapterId: Long,
		expectedPage: Int,
	): org.koitharu.kotatsu.reader.ui.ReaderState {
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		var state: org.koitharu.kotatsu.reader.ui.ReaderState? = null
		while (SystemClock.elapsedRealtime() < deadline) {
			state = awaitMangaReaderState(activity)
			if (state.chapterId == expectedChapterId && state.page == expectedPage) return state
			SystemClock.sleep(100L)
		}
		throw AssertionError("Comic reader did not restore chapter $expectedChapterId page $expectedPage; last state=$state")
	}

	private fun awaitMangaReaderState(
		scenario: ActivityScenario<ReaderActivity>,
		expectedChapterId: Long,
		expectedPage: Int,
	): org.koitharu.kotatsu.reader.ui.ReaderState {
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		var state: org.koitharu.kotatsu.reader.ui.ReaderState? = null
		while (SystemClock.elapsedRealtime() < deadline) {
			scenario.onActivity { state = awaitMangaReaderState(it) }
			if (state?.chapterId == expectedChapterId && state?.page == expectedPage) return checkNotNull(state)
			SystemClock.sleep(100L)
		}
		throw AssertionError("Comic reader did not restore chapter $expectedChapterId page $expectedPage; last state=$state")
	}

	private suspend fun awaitStats(mangaId: Long) {
		val deadline = SystemClock.elapsedRealtime() + 15_000L
		while (SystemClock.elapsedRealtime() < deadline) {
			if (database.getStatsDao().findAll(mangaId).isNotEmpty()) return
			SystemClock.sleep(100L)
		}
		throw AssertionError("EPUB session did not reach Kotatsu statistics")
	}

	private suspend fun localIndexAvailable(mangaId: Long): Boolean = localMangaIndex.get(mangaId, withDetails = false) != null

	private fun android.view.View.hasText(expected: String): Boolean {
		if (this is android.widget.TextView && text.toString() == expected) return true
		if (this !is android.view.ViewGroup) return false
		return (0 until childCount).any { getChildAt(it).hasText(expected) }
	}

	private fun formatDuration(duration: Long): String = when {
		duration < 60_000L -> context.getString(org.koitharu.kotatsu.R.string.dashboard_seconds, duration / 1_000L)
		duration < 3_600_000L -> context.getString(org.koitharu.kotatsu.R.string.dashboard_minutes, duration / 60_000L)
		else -> context.getString(org.koitharu.kotatsu.R.string.dashboard_hours_minutes, duration / 3_600_000L, duration / 60_000L % 60L)
	}

	private fun writeEpub(file: File, title: String, wordCount: Int = 0) {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) {
				zip.putNextEntry(ZipEntry(path))
				zip.write(content.toByteArray())
				zip.closeEntry()
			}
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"book.opf\"/></rootfiles></container>")
			entry("book.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"id\">$title</dc:identifier><dc:title>$title</dc:title></metadata><manifest><item id=\"chapter\" href=\"chapter.xhtml\" media-type=\"application/xhtml+xml\"/></manifest><spine><itemref idref=\"chapter\"/></spine></package>")
			val words = List(wordCount) { "readable" }.joinToString(" ")
			entry("chapter.xhtml", "<html><body><p>$words</p></body></html>")
		}
	}

	private fun writeComic(file: File, pageCount: Int) {
		val bitmap = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
		val bytes = java.io.ByteArrayOutputStream().also {
			bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
		}.toByteArray()
		bitmap.recycle()
		ZipOutputStream(file.outputStream()).use { zip ->
			repeat(pageCount) { index ->
				zip.putNextEntry(ZipEntry("page-${(index + 1).toString().padStart(3, '0')}.png"))
				zip.write(bytes)
				zip.closeEntry()
			}
		}
	}

	private fun writeScenarioEpub(file: File, title: String, series: String, identifier: String = "scenario-book") {
		ZipOutputStream(file.outputStream()).use { zip ->
			fun entry(path: String, content: String) { zip.putNextEntry(ZipEntry(path)); zip.write(content.toByteArray()); zip.closeEntry() }
			entry("mimetype", "application/epub+zip")
			entry("META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\"><rootfiles><rootfile full-path=\"book.opf\"/></rootfiles></container>")
			entry("book.opf", "<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>$title</dc:title><dc:creator>Mira Vale</dc:creator><dc:description>An original test novel featuring $title</dc:description><dc:language>en</dc:language><dc:publisher>Roveli Test Press</dc:publisher><dc:date>2026-11-20</dc:date><dc:identifier>$identifier</dc:identifier><meta property=\"belongs-to-collection\" id=\"series\">$series</meta><meta refines=\"#series\" property=\"collection-type\">series</meta><meta refines=\"#series\" property=\"group-position\">1</meta></metadata><manifest><item id=\"chapter\" href=\"chapter.xhtml\" media-type=\"application/xhtml+xml\"/><item id=\"cover\" href=\"cover.png\" media-type=\"image/png\" properties=\"cover-image\"/></manifest><spine><itemref idref=\"chapter\"/></spine></package>")
			entry("chapter.xhtml", "<html><body><p>$title test content.</p></body></html>")
			val bitmap = android.graphics.Bitmap.createBitmap(256, 384, android.graphics.Bitmap.Config.ARGB_8888)
			val canvas = android.graphics.Canvas(bitmap)
			canvas.drawColor(android.graphics.Color.HSVToColor(floatArrayOf(Math.floorMod(title.hashCode(), 360).toFloat(), .62f, .34f)))
			val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
				color = android.graphics.Color.rgb(45, 147, 130)
				style = android.graphics.Paint.Style.FILL
			}
			canvas.drawCircle(208f, 72f, 94f, paint)
			paint.color = android.graphics.Color.rgb(235, 177, 86)
			canvas.drawRect(0f, 250f, 256f, 384f, paint)
			paint.color = android.graphics.Color.WHITE
			paint.typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
			paint.textSize = 20f
			canvas.drawText(title.uppercase().take(18), 18f, 318f, paint)
			paint.textSize = 16f
			canvas.drawText(title.uppercase().drop(18).take(22), 18f, 346f, paint)
			val bytes = java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
			zip.putNextEntry(ZipEntry("cover.png")); zip.write(bytes); zip.closeEntry(); bitmap.recycle()
		}
	}
}
