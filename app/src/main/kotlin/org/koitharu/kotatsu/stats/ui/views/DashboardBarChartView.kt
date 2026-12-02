package org.koitharu.kotatsu.stats.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import org.koitharu.kotatsu.R
import org.koitharu.kotatsu.stats.domain.DashboardActivityBin
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.ceil
import kotlin.math.max

class DashboardBarChartView @JvmOverloads constructor(
	context: Context,
	attrs: AttributeSet? = null,
) : View(context, attrs) {

	var bins: List<DashboardActivityBin> = emptyList()
		set(value) { field = value; selectedIndex = -1; invalidate() }
	var onBinSelected: ((DashboardActivityBin) -> Unit)? = null
	private var selectedIndex = -1
	private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(11f) }
	private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = dp(1f) }
	private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
	private val bounds = RectF()

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		if (bins.isEmpty()) return
		val left = dp(42f)
		val right = width - dp(8f)
		val top = dp(16f)
		val bottom = height - dp(30f)
		val plotHeight = bottom - top
		val maxDuration = if (bins.none { it.duration > 0L }) 15 * 60_000L else max(1L, bins.maxOf { it.duration })
		val maxAxis = niceAxis(maxDuration)
		val muted = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant)
		val line = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant)
		val accent = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer)
		labelPaint.color = muted
		gridPaint.color = line
		for (step in 0..3) {
			val y = bottom - plotHeight * step / 3f
			canvas.drawLine(left, y, right, y, gridPaint)
			val value = maxAxis * step / 3f
			canvas.drawText(formatAxis(value.toLong()), 0f, y + dp(4f), labelPaint)
		}
		val gap = dp(5f)
		val slot = (right - left) / bins.size
		val barWidth = (slot - gap).coerceAtLeast(dp(3f))
		bins.forEachIndexed { index, bin ->
			val barHeight = plotHeight * (bin.duration.toFloat() / maxAxis).coerceIn(0f, 1f)
			val x = left + slot * index + gap / 2f
			bounds.set(x, bottom - barHeight, x + barWidth, bottom)
			barPaint.color = if (selectedIndex == index) accent else MaterialColors.getColor(this, com.google.android.material.R.attr.colorSecondaryContainer)
			canvas.drawRoundRect(bounds, barWidth / 2f, barWidth / 2f, barPaint)
			if (shouldLabel(index)) {
				val text = shortLabel(bin.label)
				val textWidth = labelPaint.measureText(text)
				canvas.drawText(text, x + (barWidth - textWidth) / 2f, height - dp(6f), labelPaint)
			}
		}
	}

	override fun onTouchEvent(event: MotionEvent): Boolean {
		if (event.action == MotionEvent.ACTION_UP && bins.isNotEmpty()) {
			val left = dp(42f)
			val right = width - dp(8f)
			val index = (((event.x - left) / (right - left)) * bins.size).toInt().coerceIn(bins.indices)
			selectedIndex = index
			invalidate()
			onBinSelected?.invoke(bins[index])
			performClick()
			return true
		}
		return true
	}

	override fun performClick(): Boolean { super.performClick(); return true }

	private fun shouldLabel(index: Int): Boolean = bins.size <= 8 || index == 0 || index == bins.lastIndex || index % ceil(bins.size / 6.0).toInt() == 0
	private fun shortLabel(label: String) = when {
		label.length == 10 -> label.substring(5)
		label.length == 7 -> label.substring(5)
		label.length > 10 -> label.take(4)
		else -> label
	}
	private fun niceAxis(value: Long): Long {
		val step = when {
			value <= 15_000L -> 5_000L
			value <= 60_000L -> 15_000L
			value <= 5 * 60_000L -> 60_000L
			value <= 15 * 60_000L -> 5 * 60_000L
			value <= 60 * 60_000L -> 15 * 60_000L
			value <= 3 * 60 * 60_000L -> 30 * 60_000L
			else -> 60 * 60_000L
		}
		return ((value + step - 1) / step * step).coerceAtLeast(step)
	}
	private fun formatAxis(millis: Long) = if (millis < 60_000L) "${millis / 1000}s" else if (millis < 3_600_000L) "${millis / 60_000}m" else "${millis / 3_600_000}h"
	private fun dp(value: Float) = value * resources.displayMetrics.density
	private fun sp(value: Float) = value * resources.displayMetrics.scaledDensity
}
