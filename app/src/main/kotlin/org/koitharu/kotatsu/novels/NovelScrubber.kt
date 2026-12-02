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

class NovelScrubber(context: Context, attrs: AttributeSet) : View(context, attrs) {
	private val unit = resources.displayMetrics.density
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
	private var ink = 0
	private var capsuleColor = android.graphics.Color.BLACK

	fun setPalette(ink: Int, surface: Int, amoled: Boolean) {
		this.ink = ink
		val alpha = when {
			amoled -> 150
			androidx.core.graphics.ColorUtils.calculateLuminance(surface) > .179 -> 46
			else -> 116
		}
		capsuleColor = androidx.core.graphics.ColorUtils.setAlphaComponent(android.graphics.Color.BLACK, alpha)
		invalidate()
	}
	private val inset get() = height * .125f
	private var dragging = false
	var onSeek: ((Float) -> Unit)? = null
	var fraction = 0f
		set(value) {
			field = value.coerceIn(0f, 1f)
			invalidate()
		}

	override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
		val availableHeight = MeasureSpec.getSize(heightMeasureSpec)
		val desiredHeight = maxOf((200 * unit).roundToInt(), (availableHeight * .5f).roundToInt())
		setMeasuredDimension(
			resolveSize(suggestedMinimumWidth, widthMeasureSpec),
			resolveSize(desiredHeight, heightMeasureSpec),
		)
	}

	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val x = width / 2f
		paint.color = capsuleColor
		paint.alpha = android.graphics.Color.alpha(capsuleColor)
		val capsule = android.graphics.RectF(8 * unit, 2 * unit, width - 8 * unit, height - 2 * unit)
		canvas.drawRoundRect(capsule, capsule.width() / 2f, capsule.width() / 2f, paint)
		paint.color = ink
		paint.strokeWidth = 1.6f * unit
		paint.strokeCap = Paint.Cap.ROUND
		val thumbY = inset + (height - 2 * inset) * fraction
		paint.alpha = 88
		canvas.drawLine(x, inset, x, height - inset, paint)
		paint.alpha = 220
		canvas.drawLine(x, inset, x, thumbY, paint)
		canvas.drawCircle(x, thumbY, 8 * unit, paint)
		paint.textAlign = Paint.Align.CENTER
		paint.textSize = 14 * unit
		paint.typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
		val label = "${(fraction * 100).roundToInt()}%"
		val metrics = paint.fontMetrics
		val topLabelY = height * .0625f - (metrics.ascent + metrics.descent) / 2f
		val bottomLabelY = height * .9375f - (metrics.ascent + metrics.descent) / 2f
		paint.alpha = 255
		canvas.drawText(label, x, topLabelY, paint)
		canvas.drawText("100", x, bottomLabelY, paint)
	}

	override fun onTouchEvent(event: MotionEvent): Boolean {
		if (!isEnabled) return false
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				dragging = true
				parent?.requestDisallowInterceptTouchEvent(true)
				seek((event.y - inset) / (height - 2 * inset).coerceAtLeast(1f))
			}
			MotionEvent.ACTION_MOVE -> if (dragging) {
				seek((event.y - inset) / (height - 2 * inset).coerceAtLeast(1f))
			}
			MotionEvent.ACTION_UP -> {
				if (dragging) seek((event.y - inset) / (height - 2 * inset).coerceAtLeast(1f))
				dragging = false
				parent?.requestDisallowInterceptTouchEvent(false)
				performClick()
			}
			MotionEvent.ACTION_CANCEL -> {
				dragging = false
				parent?.requestDisallowInterceptTouchEvent(false)
			}
			else -> return false
		}
		return true
	}

	override fun performClick(): Boolean {
		super.performClick()
		return true
	}

	override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
		super.onInitializeAccessibilityNodeInfo(info)
		info.className = "android.widget.SeekBar"
		info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, 0f, 1f, fraction)
		if (isEnabled) {
			if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
				info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
			}
			info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
			info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
		}
	}

	override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
		if (!isEnabled) return super.performAccessibilityAction(action, arguments)
		val value = when {
			Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && action == AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id ->
				arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) ?: return false
			action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> fraction + .05f
			action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> fraction - .05f
			else -> return super.performAccessibilityAction(action, arguments)
		}
		seek(value)
		return true
	}

	private fun seek(value: Float) {
		fraction = value
		onSeek?.invoke(fraction)
	}

}
