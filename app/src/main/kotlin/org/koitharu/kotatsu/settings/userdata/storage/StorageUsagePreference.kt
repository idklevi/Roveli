package org.koitharu.kotatsu.settings.userdata.storage

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.util.AttributeSet
import androidx.annotation.StringRes
import androidx.core.widget.TextViewCompat
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import kotlinx.coroutines.flow.FlowCollector
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.core.ui.widgets.SegmentedBarView
import org.koitharu.kotatsu.core.util.FileSize
import org.koitharu.kotatsu.core.util.KotatsuColors
import org.koitharu.kotatsu.databinding.PreferenceMemoryUsageBinding

class StorageUsagePreference @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : Preference(context, attrs), FlowCollector<StorageUsage?> {

	private val labelPattern = context.getString(R.string.memory_usage_pattern)
	private var usage: StorageUsage? = null

	init {
		layoutResource = R.layout.preference_memory_usage
		isSelectable = false
		isPersistent = false
	}

	override fun onBindViewHolder(holder: PreferenceViewHolder) {
		super.onBindViewHolder(holder)
		val binding = PreferenceMemoryUsageBinding.bind(holder.itemView)
		val storageSegment = SegmentedBarView.Segment(
			usage?.savedManga?.percent ?: 0f,
			KotatsuColors.segmentColorRandom(context, Color.BLUE),
		)
		val pagesSegment = SegmentedBarView.Segment(
			usage?.pagesCache?.percent ?: 0f,
			KotatsuColors.segmentColorRandom(context, Color.GREEN),
		)
		val ebookSegment = SegmentedBarView.Segment(
			usage?.ebooks?.percent ?: 0f,
			KotatsuColors.segmentColorRandom(context, Color.MAGENTA),
		)
		val appDataSegment = SegmentedBarView.Segment(
			usage?.appData?.percent ?: 0f,
			KotatsuColors.segmentColorRandom(context, Color.DKGRAY),
		)
		val otherSegment = SegmentedBarView.Segment(
			usage?.otherCache?.percent ?: 0f,
			KotatsuColors.segmentColorRandom(context, Color.GRAY),
		)

		with(binding) {
			bar.animateSegments(listOf(storageSegment, ebookSegment, pagesSegment, otherSegment, appDataSegment).filter { it.percent > 0f })
			labelStorage.text = formatLabel(usage?.savedManga, R.string.saved_manga)
			labelEbooks.text = formatLabel(usage?.ebooks, R.string.ebooks)
			labelPagesCache.text = formatLabel(usage?.pagesCache, R.string.pages_cache)
			labelOtherCache.text = formatLabel(usage?.otherCache, R.string.other_cache)
			labelAvailable.text = usage?.let {
				context.getString(R.string.roveli_storage_available,
					FileSize.BYTES.format(context, it.available.bytes))
			} ?: context.getString(R.string.computing_)
			labelTotalUsed.text = usage?.let {
				context.getString(R.string.roveli_storage_total_used,
					FileSize.BYTES.format(context, it.totalUsed))
			} ?: context.getString(R.string.computing_)
			labelAppData.text = formatLabel(usage?.appData, R.string.other_app_data)

			TextViewCompat.setCompoundDrawableTintList(labelStorage, ColorStateList.valueOf(storageSegment.color))
			TextViewCompat.setCompoundDrawableTintList(labelEbooks, ColorStateList.valueOf(ebookSegment.color))
			TextViewCompat.setCompoundDrawableTintList(labelPagesCache, ColorStateList.valueOf(pagesSegment.color))
			TextViewCompat.setCompoundDrawableTintList(labelOtherCache, ColorStateList.valueOf(otherSegment.color))
			TextViewCompat.setCompoundDrawableTintList(labelAppData, ColorStateList.valueOf(appDataSegment.color))
			TextViewCompat.setCompoundDrawableTintList(labelTotalUsed, ColorStateList.valueOf(Color.DKGRAY))
			TextViewCompat.setCompoundDrawableTintList(labelAvailable, ColorStateList.valueOf(Color.DKGRAY))
		}
	}

	override suspend fun emit(value: StorageUsage?) {
		usage = value
		notifyChanged()
	}

	private fun formatLabel(
		item: StorageUsage.Item?,
		@StringRes labelResId: Int,
		@StringRes emptyResId: Int = R.string.computing_,
	): String {
		return if (item != null) {
			labelPattern.format(
				FileSize.BYTES.format(context, item.bytes),
				context.getString(labelResId),
			)
		} else {
			context.getString(emptyResId)
		}
	}
}
