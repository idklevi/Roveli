package org.koitharu.kotatsu.novels

import android.content.Context
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import org.koitharu.kotatsu.list.ui.MangaSelectionDecoration

/** Uses Kotatsu's rounded, theme-aware selection treatment with EPUB stable IDs. */
class EpubSelectionDecoration(context: Context) : MangaSelectionDecoration(context) {

	override fun getItemId(parent: RecyclerView, child: View): Long =
		parent.getChildViewHolder(child)?.itemId ?: RecyclerView.NO_ID
}
