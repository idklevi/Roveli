package org.koitharu.kotatsu.list.ui.adapter

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import androidx.appcompat.R as appcompatR
import androidx.core.graphics.ColorUtils
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import com.hannesdorfmann.adapterdelegates4.dsl.adapterDelegateViewBinding
import org.koitharu.kotatsu.core.util.ext.getThemeColor
import org.koitharu.kotatsu.core.util.ext.getThemeDimensionPixelOffset
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.list.AdapterDelegateClickListenerAdapter
import org.koitharu.kotatsu.core.ui.list.OnListItemClickListener
import org.koitharu.kotatsu.core.util.ext.setTooltipCompat
import org.koitharu.kotatsu.core.prefs.AppSettings
import org.koitharu.kotatsu.core.prefs.LibraryCoverCorners
import org.koitharu.kotatsu.core.prefs.LibraryCoverScale
import org.koitharu.kotatsu.databinding.ItemMangaGridBinding
import org.koitharu.kotatsu.list.ui.ListModelDiffCallback.Companion.PAYLOAD_PROGRESS_CHANGED
import org.koitharu.kotatsu.list.ui.model.ListModel
import org.koitharu.kotatsu.list.ui.model.MangaGridModel
import org.koitharu.kotatsu.list.ui.model.MangaListModel
import org.koitharu.kotatsu.list.ui.size.ItemSizeResolver
import org.koitharu.kotatsu.novels.epubId
import com.google.android.material.shape.ShapeAppearanceModel
import org.koitharu.kotatsu.image.ui.CoverImageView
import android.widget.ImageView

// A separate overload rather than a defaulted parameter: callers pass the click listener as a trailing lambda,
// which would otherwise bind to the new last parameter.
fun mangaGridItemAD(
	sizeResolver: ItemSizeResolver,
	clickListener: OnListItemClickListener<MangaListModel>,
) = createMangaGridItemAD(sizeResolver, clickListener, null, null)

fun mangaGridItemAD(
	sizeResolver: ItemSizeResolver,
	clickListener: OnListItemClickListener<MangaListModel>,
	onDismissClick: ((MangaListModel, View) -> Unit)?,
) = createMangaGridItemAD(sizeResolver, clickListener, onDismissClick, null)

fun mangaGridItemAD(
	sizeResolver: ItemSizeResolver,
	clickListener: OnListItemClickListener<MangaListModel>,
	settings: AppSettings,
	onDismissClick: ((MangaListModel, View) -> Unit)? = null,
) = createMangaGridItemAD(sizeResolver, clickListener, onDismissClick, settings)

private fun createMangaGridItemAD(
	sizeResolver: ItemSizeResolver,
	clickListener: OnListItemClickListener<MangaListModel>,
	onDismissClick: ((MangaListModel, View) -> Unit)?,
	settings: AppSettings?,
) = adapterDelegateViewBinding<MangaGridModel, ListModel, ItemMangaGridBinding>(
	{ inflater, parent -> ItemMangaGridBinding.inflate(inflater, parent, false) },
) {

	AdapterDelegateClickListenerAdapter(this, clickListener).attach(itemView)
	var titleView = binding.applyLibraryCardAppearance(settings?.showLibraryGridTitles ?: true)
	sizeResolver.attachToView(itemView, titleView, binding.progressView)
	// Opt-in: only Explore passes a callback. The button consumes its own touches, so the card's click
	// and long-press never see them.
	binding.buttonDismiss.isVisible = onDismissClick != null
	if (onDismissClick != null) {
		binding.buttonDismiss.setTooltipCompat(R.string.not_interested)
		binding.buttonDismiss.setOnClickListener { onDismissClick(item, it) }
	}

	bind { payloads ->
		val summary = item.getSummary(context)
		itemView.setTooltipCompat(summary)
		itemView.contentDescription = summary
		titleView = binding.applyLibraryCardAppearance(settings?.showLibraryGridTitles ?: true)
		titleView.text = item.title
		binding.progressView.setProgress(item.progress, PAYLOAD_PROGRESS_CHANGED in payloads)
		val isEpub = item.manga.epubId() != null
		// The dismiss button takes the corner the progress ring would use
		if (onDismissClick != null) binding.progressView.isVisible = false
		with(binding.iconsView) {
			clearIcons()
			if (!isEpub && item.isPinned) addIcon(R.drawable.ic_pin_small)
			if (!isEpub && item.isSaved) addIcon(R.drawable.ic_storage)
			isVisible = iconsCount > 0
		}
		// Favourite moved out of the top-left icon strip and into the status cluster opposite it.
		binding.imageViewFavourite.isVisible = item.isFavorite && !isEpub
		settings?.let { binding.imageViewCover.applyLibraryCoverAppearance(it, 12f) }
		binding.imageViewCover.setImageAsync(item.coverUrl, item.manga)
		binding.badge.number = item.counter
		binding.badge.isVisible = item.counter > 0 && !isEpub
	}
}

private const val SCRIM_DARKEN = 0.78f
private const val SCRIM_CORNER_RADIUS_DP = 12f


internal fun ItemMangaGridBinding.applyLibraryCardAppearance(showTitle: Boolean = true): android.widget.TextView {
	val context = root.context
	// Backdrop for the overlaid title: a short fade of a heavily darkened theme accent, tall enough
	// for two lines, with its bottom corners following the cover's own rounding. Only the theme that
	// draws titles over the artwork shows it, which is the same condition that reveals that title.
	val titleOverCoverStyle = (root.getTag(R.id.textView_title_overlay) as? Boolean)
		?: textViewTitleOverlay.isVisible.also { root.setTag(R.id.textView_title_overlay, it) }
	val isTitleOverCover = showTitle && titleOverCoverStyle
	textViewTitleOverlay.isVisible = isTitleOverCover
	textViewTitle.isVisible = showTitle && !isTitleOverCover
	viewScrim.isVisible = isTitleOverCover
	// Spacing between cards, per theme. The layout's own margin and padding are both replaced here so
	// there is a single source for the inset rather than two that have to agree.
	val gridSpacing = context.getThemeDimensionPixelOffset(R.attr.mangaGridSpacing)
	root.updateLayoutParams<ViewGroup.MarginLayoutParams> {
		setMargins(0, 0, 0, 0)
	}
	// Nothing sits below the cover once the title is on the artwork, so that edge needs no inset.
	root.setPadding(gridSpacing, gridSpacing, gridSpacing, if (isTitleOverCover) 0 else gridSpacing)
	if (isTitleOverCover) {
		val darkAccent = ColorUtils.blendARGB(
			context.getThemeColor(appcompatR.attr.colorPrimary),
			Color.BLACK,
			SCRIM_DARKEN,
		)
		viewScrim.background = GradientDrawable(
			GradientDrawable.Orientation.BOTTOM_TOP,
			intArrayOf(
				ColorUtils.setAlphaComponent(darkAccent, 0xF2),
				ColorUtils.setAlphaComponent(darkAccent, 0xC0),
				ColorUtils.setAlphaComponent(darkAccent, 0x00),
			),
		).apply {
			val radius = SCRIM_CORNER_RADIUS_DP * context.resources.displayMetrics.density
			cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius)
		}
	}

	return if (isTitleOverCover) textViewTitleOverlay else textViewTitle
}

internal fun CoverImageView.applyLibraryCoverAppearance(settings: AppSettings, originalRadiusDp: Float) {
	scaleType = if (settings.libraryCoverScale == LibraryCoverScale.FIT) {
		ImageView.ScaleType.FIT_CENTER
	} else {
		ImageView.ScaleType.CENTER_CROP
	}
	val density = resources.displayMetrics.density
	val radius = when (settings.libraryCoverCorners) {
		LibraryCoverCorners.ORIGINAL -> originalRadiusDp
		LibraryCoverCorners.SQUARE -> 0f
		LibraryCoverCorners.ROUNDED -> 8f
		LibraryCoverCorners.ROUND -> 16f
	} * density
	shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(radius).build()
}
