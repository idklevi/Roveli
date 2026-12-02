package org.koitharu.kotatsu.novels

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.roundToInt

/** Dotted, discrete typography slider modeled after LNReader's showStops slider. */
internal class NovelDiscreteSlider(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
	private val density = resources.displayMetrics.density
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	var minimum = 0
	var maximum = 1
	var interval = 1
	var listener: ((Int, Boolean) -> Unit)? = null
	var value = 0
		set(newValue) { field = snap(newValue); invalidate() }
	private var active = 0xffeeeeee.toInt()
	private var inactive = 0xff555555.toInt()
	private val steps get() = ((maximum - minimum).coerceAtLeast(0) / interval.coerceAtLeast(1)) + 1
	private val left get() = 12f * density
	private val right get() = (width - 12f * density).coerceAtLeast(left + 1f)

	fun setPalette(active: Int, inactive: Int) { this.active = active; this.inactive = inactive; invalidate() }
	private fun snap(raw: Int): Int = minimum + (((raw - minimum).toFloat() / interval.coerceAtLeast(1)).roundToInt().coerceIn(0, steps - 1) * interval)
	private fun indexFor(v: Int) = ((snap(v) - minimum) / interval.coerceAtLeast(1)).coerceIn(0, steps - 1)

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val y = height / 2f
		val selected = indexFor(value)
		paint.color = inactive; paint.strokeWidth = 12f * density; paint.strokeCap = Paint.Cap.ROUND
		canvas.drawLine(left, y, right, y, paint)
		paint.color = active
		val thumbX = if (steps <= 1) left else left + (right - left) * selected / (steps - 1)
		canvas.drawLine(left, y, thumbX, y, paint)
		paint.color = 0xff292929.toInt(); paint.style = Paint.Style.FILL
		val dotRadius = if (steps > 40) 1.3f * density else 1.8f * density
		for (i in 0 until steps) {
			val x = if (steps <= 1) left else left + (right - left) * i / (steps - 1)
			canvas.drawCircle(x, y, dotRadius, paint)
		}
		paint.color = active
		canvas.drawRoundRect(thumbX - 2f * density, y - 18f * density, thumbX + 2f * density, y + 18f * density, 2f * density, 2f * density, paint)
	}

	override fun onTouchEvent(event: MotionEvent): Boolean {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); update(event.x, false); return true }
			MotionEvent.ACTION_MOVE -> { update(event.x, false); return true }
			MotionEvent.ACTION_UP -> { update(event.x, true); performClick(); parent?.requestDisallowInterceptTouchEvent(false); return true }
			MotionEvent.ACTION_CANCEL -> { parent?.requestDisallowInterceptTouchEvent(false); return true }
		}
		return false
	}

	private fun update(x: Float, finished: Boolean) {
		val ratio = ((x - left) / (right - left)).coerceIn(0f, 1f)
		value = minimum + (ratio * (steps - 1)).roundToInt() * interval
		listener?.invoke(value, finished)
		announceForAccessibility("$value")
	}

	override fun performClick(): Boolean { super.performClick(); return true }
	override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
		super.onInitializeAccessibilityNodeInfo(info)
		info.className = "android.widget.SeekBar"
		info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, minimum.toFloat(), maximum.toFloat(), value.toFloat())
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
			info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
		}
		info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
		info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
	}
	override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
		val next = when {
			Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id ->
				arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE)?.roundToInt() ?: return false
			action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> value + interval
			action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> value - interval
			else -> return super.performAccessibilityAction(action, arguments)
		}
		value = next; listener?.invoke(value, true); announceForAccessibility("$value"); return true
	}
}
