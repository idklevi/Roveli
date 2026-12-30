package org.koitharu.kotatsu.main.ui

import android.content.Context
import android.util.AttributeSet
import android.view.View
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import org.koitharu.kotatsu.core.ui.util.ShrinkOnScrollBehavior
import org.koitharu.kotatsu.core.ui.widgets.SlidingBottomNavigationView

class MainActionButtonBehavior : ShrinkOnScrollBehavior {

	constructor() : super()
	constructor(context: Context?, attrs: AttributeSet?) : super(context, attrs)

	override fun layoutDependsOn(
		parent: CoordinatorLayout,
		child: ExtendedFloatingActionButton,
		dependency: View
	): Boolean {
		return dependency is SlidingBottomNavigationView || super.layoutDependsOn(parent, child, dependency)
	}

	override fun onDependentViewChanged(
		parent: CoordinatorLayout,
		child: ExtendedFloatingActionButton,
		dependency: View
	): Boolean {
		if (dependency is SlidingBottomNavigationView) updateGap(parent, child, dependency)
		val bottom = child.bottom
		val bottomLine = parent.height
		return if (bottom > bottomLine) {
			ViewCompat.offsetTopAndBottom(child, bottomLine - bottom)
			true
		} else {
			false
		}
	}

	override fun onLayoutChild(parent: CoordinatorLayout, child: ExtendedFloatingActionButton, layoutDirection: Int): Boolean {
		parent.getDependencies(child).firstOrNull { it is SlidingBottomNavigationView }?.let { updateGap(parent, child, it) }
		return super.onLayoutChild(parent, child, layoutDirection)
	}

	/**
	 * Keeps the button half its height above the navigation bar, or its full height above the edge when the bar is hidden.
	 * Do not use layout_insetEdge for this: together with layout_dodgeInsetEdges the button avoids itself, and
	 * CoordinatorLayout moves it back and forth on every frame.
	 */
	private fun updateGap(parent: CoordinatorLayout, child: ExtendedFloatingActionButton, navigation: View) {
		val height = child.measuredHeight
		val anchor = navigation.top + navigation.translationY
		val anchoredBottom = minOf(anchor, parent.height.toFloat())
		child.translationY = minOf(anchor - height / 2, (parent.height - height).toFloat()) - anchoredBottom
	}
}
