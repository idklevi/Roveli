package org.koitharu.kotatsu.novels.catalog

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class EbookCatalogActivityTest {

	@get:Rule var hiltRule = HiltAndroidRule(this)

	@Test fun catalogOpensFromKotatsuActivityHost() {
		hiltRule.inject()
		ActivityScenario.launch(EbookCatalogActivity::class.java).use { scenario ->
			scenario.onActivity { activity ->
				assertEquals(activity.getString(org.koitharu.kotatsu.R.string.ebook_catalog_title), activity.title)
				val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
				val views = buildList { content.collectDescendants(this) }
				assertTrue(views.any { it is androidx.recyclerview.widget.RecyclerView })
				assertTrue(views.any { it is com.google.android.material.appbar.MaterialToolbar })
				assertFalse(views.any { it is android.widget.Button })
				val menu = androidx.appcompat.view.menu.MenuBuilder(activity)
				activity.menuInflater.inflate(org.koitharu.kotatsu.R.menu.opt_ebook_catalog, menu)
				assertTrue(menu.findItem(org.koitharu.kotatsu.R.id.action_search) != null)
				assertTrue(menu.findItem(org.koitharu.kotatsu.R.id.action_ebook_sources) != null)
				assertTrue(menu.findItem(org.koitharu.kotatsu.R.id.action_ebook_import_list) != null)
			}
		}
	}

	private fun android.view.ViewGroup.collectDescendants(target: MutableList<android.view.View>) {
		for (index in 0 until childCount) {
			val child = getChildAt(index)
			target.add(child)
			(child as? android.view.ViewGroup)?.collectDescendants(target)
		}
	}
}
