package org.koitharu.kotatsu.history.ui

import android.content.Context
import org.koitharu.kotatsu.core.ui.list.fastscroll.FastScroller
import org.koitharu.kotatsu.list.ui.adapter.MangaListAdapter
import org.koitharu.kotatsu.list.ui.adapter.MangaListListener
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver
import org.koitharu.kotatsu.core.prefs.AppSettings

class HistoryListAdapter(
	listener: MangaListListener,
	sizeResolver: ItemSizeResolver,
	settings: AppSettings,
) : MangaListAdapter(listener, sizeResolver, settings), FastScroller.SectionIndexer {

	override fun getSectionText(context: Context, position: Int): CharSequence? {
		return findHeader(position)?.getText(context)
	}
}
