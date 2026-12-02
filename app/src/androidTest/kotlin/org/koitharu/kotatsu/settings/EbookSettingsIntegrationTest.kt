package org.koitharu.kotatsu.settings

import android.content.Intent
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.nav.AppRouter
import org.koitharu.kotatsu.novels.catalog.EbookProvider
import org.koitharu.kotatsu.novels.catalog.EbookProviderRegistry
import org.koitharu.kotatsu.novels.catalog.EbookSourceSettings
import javax.inject.Inject

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class EbookSettingsIntegrationTest {

	@get:Rule val hiltRule = HiltAndroidRule(this)
	@get:Rule val emulatorStateRule = org.koitharu.kotatsu.EmulatorTestState.rule

	@Inject lateinit var providers: EbookProviderRegistry
	@Inject lateinit var sourceSettings: EbookSourceSettings

	@Test fun sourceSettingsPersistAndStoragePreferenceOpensManagement() {
		hiltRule.inject()
		val ids = providers.providers.map(EbookProvider::id)
		val original = sourceSettings.enabledProviderIds(providers.providers)
		val targetId = ids.first()
		val wasEnabled = targetId in original
		ActivityScenario.launch<SettingsActivity>(settingsIntent(AppRouter.ACTION_EBOOK_SOURCES)).use { scenario ->
			scenario.onActivity { activity ->
				val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as EbookSourcesSettingsFragment
				val sourceSwitch = fragment.preferenceScreen.findPreference<androidx.preference.SwitchPreferenceCompat>("ebook_source_$targetId")
				assertNotNull(sourceSwitch)
				assertEquals(wasEnabled, sourceSwitch!!.isChecked)
				sourceSwitch.performClick()
				assertEquals(!wasEnabled, sourceSettings.enabledProviderIds(providers.providers).contains(targetId))
				sourceSwitch.performClick()
				assertEquals(wasEnabled, sourceSettings.enabledProviderIds(providers.providers).contains(targetId))
			}
		}
		ActivityScenario.launch<SettingsActivity>(settingsIntent(AppRouter.ACTION_MANAGE_DOWNLOADS)).use { scenario ->
			scenario.onActivity { activity ->
				val fragment = activity.supportFragmentManager.findFragmentById(R.id.container) as DownloadsSettingsFragment
				val storage = fragment.preferenceScreen.findPreference<androidx.preference.Preference>("ebook_storage_location")
				assertNotNull(storage)
				storage!!.performClick()
				activity.supportFragmentManager.executePendingTransactions()
				assertTrue(activity.supportFragmentManager.findFragmentById(R.id.container) is EbookStorageSettingsFragment)
			}
		}
	}

	private fun settingsIntent(action: String) = Intent(
		ApplicationProvider.getApplicationContext(),
		SettingsActivity::class.java,
	).setAction(action)
}
