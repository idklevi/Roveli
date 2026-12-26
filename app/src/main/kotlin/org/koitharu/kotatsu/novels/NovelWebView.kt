package org.koitharu.kotatsu.novels

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.webkit.WebView
import android.graphics.Rect
import android.view.ActionMode
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.abs

class NovelWebView(context: Context, attrs: AttributeSet) : WebView(context, attrs) {

	var onCenterTap: (() -> Unit)? = null
	var onEdgeTap: ((Int) -> Unit)? = null
	var onHorizontalSwipe: ((Int) -> Boolean)? = null
	var onManualTouch: (() -> Unit)? = null
	/** Paged mode only: page direction (0 settles on the current page) and the scroll offset before the drag. */
	var onPageGesture: ((Int, Int) -> Unit)? = null
	var lineGuideEnabled: Boolean = false
	var onLineGuideTap: ((String) -> Unit)? = null
	var onLineGuideGestureEnd: (() -> Unit)? = null
	/** Text selection actions as menu item id to title. */
	var selectionActions: List<Pair<Int, Int>> = emptyList()
	var onSelectionAction: ((Int) -> Unit)? = null
	var hasHighlights: Boolean = false
	var onHighlightTap: ((Long) -> Unit)? = null
	var pagedReading: Boolean = false
	var chapterStartInset: Int = 0
		private set
	var chapterStartSpacerHeight: Int = 0
		private set
	private val locatorHandler = Handler(Looper.getMainLooper())
	private var locatorRestoreGeneration = 0
	private var lineGuideNavigationGeneration = 0
	private var startX = 0f
	private var startY = 0f
	private var startScrollX = 0
	private var pageAnimator: android.animation.ValueAnimator? = null
	private var tap = false
	private var tapZone = 0
	private val slop = ViewConfiguration.get(context).scaledTouchSlop

	override fun onTouchEvent(event: MotionEvent): Boolean {
		when (event.actionMasked) {
			MotionEvent.ACTION_DOWN -> {
				onManualTouch?.invoke()
				startX = event.x
				startY = event.y
				startScrollX = scrollX
				pageAnimator?.cancel()
				tap = true
				tapZone = when {
					startX < width * .2f -> -1
					startX > width * .8f -> 1
					else -> 0
				}
			}
			MotionEvent.ACTION_MOVE -> if (abs(event.x - startX) > slop || abs(event.y - startY) > slop) tap = false
			MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> tap = false
		}
		val toggle = event.actionMasked == MotionEvent.ACTION_UP && tap &&
			abs(event.x - startX) <= slop && abs(event.y - startY) <= slop &&
			event.eventTime - event.downTime < ViewConfiguration.getTapTimeout() * 2 &&
			hitTestResult?.type == HitTestResult.UNKNOWN_TYPE
		val direction = if (event.actionMasked == MotionEvent.ACTION_UP) {
			val deltaX = event.x - startX
			val deltaY = event.y - startY
			if (abs(deltaX) > 180 * resources.displayMetrics.density && abs(deltaX) > abs(deltaY) * 2) {
				if (deltaX < 0) 1 else -1
			} else 0
		} else 0
		val handled = super.onTouchEvent(event)
		if (pagedReading && event.actionMasked == MotionEvent.ACTION_UP && !tap) {
			val deltaX = event.x - startX
			val isPageDrag = abs(deltaX) > 48 * resources.displayMetrics.density && abs(deltaX) > abs(event.y - startY) * 2
			// The end of a chapter does not scroll, so leaving it takes a longer, deliberate swipe.
			if (scrollX != startScrollX || direction != 0) {
				onPageGesture?.invoke(if (!isPageDrag) 0 else if (deltaX < 0) 1 else -1, startScrollX)
				return true
			}
		}
		if (direction != 0 && hitTestResult?.type == HitTestResult.UNKNOWN_TYPE && onHorizontalSwipe?.invoke(direction) == true) return true
		if (toggle) {
			val x = event.x / resources.displayMetrics.density
			val y = event.y / resources.displayMetrics.density
			val zone = tapZone
			if (hasHighlights) evaluateJavascript("window.roveliMarks&&window.roveliMarks.at($x,$y)") { result ->
				val highlight = result?.trim('"')?.toLongOrNull()
				if (highlight != null) onHighlightTap?.invoke(highlight) else onTap(x, y, zone)
			} else onTap(x, y, zone)
		}
		if (event.actionMasked == MotionEvent.ACTION_UP && lineGuideEnabled && !tap) postDelayed({ onLineGuideGestureEnd?.invoke() }, 180L)
		return handled
	}

	private fun onTap(x: Float, y: Float, zone: Int) {
		if (lineGuideEnabled) {
			evaluateJavascript("window.roveliLineGuide&&window.roveliLineGuide.navigateAt($x,$y)") { result ->
				onLineGuideTap?.invoke(result?.trim('"') ?: "none")
			}
		} else if (zone == 0) performClick() else onEdgeTap?.invoke(zone)
	}

	override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
		super.startActionMode(callback?.let(::SelectionCallback), type)

	/** Adds the reader's own actions in front of the usual Copy and Share. */
	private inner class SelectionCallback(private val delegate: ActionMode.Callback) : ActionMode.Callback2() {

		override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean =
			delegate.onCreateActionMode(mode, menu).also { addActions(menu) }

		override fun onPrepareActionMode(mode: ActionMode, menu: Menu): Boolean =
			delegate.onPrepareActionMode(mode, menu).also { addActions(menu) }

		private fun addActions(menu: Menu) {
			for ((id, title) in selectionActions) {
				if (menu.findItem(id) == null) menu.add(Menu.NONE, id, 0, title).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
			}
		}

		override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
			if (selectionActions.none { it.first == item.itemId }) return delegate.onActionItemClicked(mode, item)
			onSelectionAction?.invoke(item.itemId)
			return true
		}

		override fun onDestroyActionMode(mode: ActionMode) = delegate.onDestroyActionMode(mode)

		override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) =
			(delegate as? ActionMode.Callback2)?.onGetContentRect(mode, view, outRect) ?: super.onGetContentRect(mode, view, outRect)
	}

	override fun performClick(): Boolean {
		super.performClick()
		onCenterTap?.invoke()
		return true
	}

	fun readingRange(): Int = if (pagedReading) {
		(computeHorizontalScrollRange() - computeHorizontalScrollExtent()).coerceAtLeast(0)
	} else {
		(computeVerticalScrollRange() - computeVerticalScrollExtent() - chapterStartScrollOffset).coerceAtLeast(0)
	}

	fun afterLineGuideNavigation(onComplete: () -> Unit) {
		val generation = ++lineGuideNavigationGeneration
		fun poll() {
			if (generation != lineGuideNavigationGeneration) return
			evaluateJavascript("window.roveliLineGuide&&window.roveliLineGuide.isNavigating()") { result ->
				if (generation != lineGuideNavigationGeneration) return@evaluateJavascript
				if (result == "true") locatorHandler.postDelayed(::poll, 75L) else onComplete()
			}
		}
		poll()
	}

	fun readingFraction(): Float {
		val range = readingRange()
		if (range == 0) return 0f
		val offset = if (pagedReading) scrollX else (scrollY - chapterStartScrollOffset).coerceAtLeast(0)
		return (offset.toFloat() / range).coerceIn(0f, 1f)
	}

	fun scrollToFraction(fraction: Float, animated: Boolean = false) {
		val normalized = fraction.coerceIn(0f, 1f)
		val destination = if (pagedReading || normalized == 0f) (readingRange() * normalized).toInt()
		else chapterStartScrollOffset + (readingRange() * normalized).toInt()
		if (pagedReading) {
			if (animated) flingScroll((destination - scrollX) * 4, 0) else scrollTo(destination, 0)
		} else if (animated) flingScroll(0, (destination - scrollY) * 4) else scrollTo(0, destination)
	}

	/** Scrolls to a whole page beside [fromScrollX]. Returns false when there is no page in that direction. */
	fun scrollToPage(direction: Int, fromScrollX: Int, animated: Boolean): Boolean {
		val range = readingRange()
		// Column widths are rounded, so measure a page from the whole range to avoid drifting.
		val lastPage = if (width == 0) 0 else Math.round(range.toFloat() / width)
		val pageWidth = if (lastPage == 0) 0f else range.toFloat() / lastPage
		val current = if (pageWidth == 0f) 0 else Math.round(fromScrollX / pageWidth)
		val target = current + direction
		if (target !in 0..lastPage) return false
		val destination = Math.round(target * pageWidth)
		pageAnimator?.cancel()
		flingScroll(0, 0)
		if (!animated) scrollTo(destination, 0) else {
			pageAnimator = android.animation.ValueAnimator.ofInt(scrollX, destination).apply {
				duration = 200L
				addUpdateListener { scrollTo(it.animatedValue as Int, 0) }
				start()
			}
		}
		return true
	}

	fun scrollToAnchor(anchor: String, onDone: () -> Unit) {
		val id = org.json.JSONObject.quote(anchor)
		evaluateJavascript("""(function(){var e=document.getElementById($id)||document.getElementsByName($id)[0];if(!e)return false;
			var r=e.getBoundingClientRect();
			if($pagedReading){var b=document.body;b.scrollLeft=Math.floor((r.left+b.scrollLeft+1)/innerWidth)*innerWidth}
			else window.scrollTo(0,Math.max(0,r.top+scrollY-innerHeight*.15));return true})()""") {
			postOnAnimation { postOnAnimation(onDone) }
		}
	}

	override fun onDetachedFromWindow() {
		pageAnimator?.cancel()
		super.onDetachedFromWindow()
	}

	fun setChapterStartInset(inset: Int): Boolean {
		val value = inset.coerceAtLeast(0)
		if (chapterStartInset == value) return false
		chapterStartInset = value
		return true
	}

	fun updateChapterStartInset(onUpdated: (() -> Unit)? = null) {
		val script = """(function(){var s=document.getElementById('roveli-chapter-start-spacer');if(!s)return 0;s.style.height='${chapterStartInset}px';var first=s.nextElementSibling;while(first&&/^(SCRIPT|STYLE|LINK|META)$/.test(first.tagName))first=first.nextElementSibling;if(!first)return s.offsetHeight;var target=s.offsetHeight,top=first.getBoundingClientRect().top+window.scrollY;var height=Math.max(0,target-Math.max(0,top-target));s.style.height=height+'px';return Math.round(height)})()"""
		evaluateJavascript(script) { result ->
			chapterStartSpacerHeight = result?.toIntOrNull()?.coerceAtLeast(0) ?: chapterStartInset
			onUpdated?.invoke()
		}
	}

	private val chapterStartScrollOffset: Int
		get() = (chapterStartSpacerHeight * scale).toInt()

	fun captureReadingLocator(chapterPath: String, callback: (String?) -> Unit) {
		val path = org.json.JSONObject.quote(chapterPath)
		val script = """(function(){var body=document.body;if(!body)return null;function valid(n){var p=n&&n.parentElement;return !!p&&!p.closest('#roveli-chapter-start-spacer,.kotatsu-chapter-end,script,style,noscript');}var x=innerWidth*.5,y=innerHeight*.42,r=document.caretRangeFromPoint?document.caretRangeFromPoint(x,y):null;if(!r||r.startContainer.nodeType!==3||!valid(r.startContainer)){var w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT),n;while((n=w.nextNode())){if(!valid(n)||!n.length)continue;var q=document.createRange();q.selectNodeContents(n);var rects=q.getClientRects();for(var i=0;i<rects.length;i++){if(rects[i].bottom>=0&&rects[i].top<=innerHeight){r=document.createRange();r.setStart(n,0);r.collapse(true);break;}}if(r&&r.startContainer===n)break;}}if(!r||r.startContainer.nodeType!==3||!valid(r.startContainer))return null;var nodes=[],parts=[],offset=0,target=0,local=r.startOffset,w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT),n;while((n=w.nextNode())){if(!valid(n))continue;nodes.push(n);parts.push(n.nodeValue||'');if(n===r.startContainer)target=offset+Math.min(local,n.length);offset+=n.length;}var text=parts.join(''),rect=document.createRange();rect.setStart(r.startContainer,Math.min(local,r.startContainer.length));rect.collapse(true);var box=rect.getBoundingClientRect();return {version:1,path:$path,offset:target,quote:text.slice(target,target+32),prefix:text.slice(Math.max(0,target-24),target),suffix:text.slice(target+32,target+56),x:box.left/innerWidth,y:box.top/innerHeight,scrollX:scrollX,scrollY:scrollY}})()"""
		evaluateJavascript(script) { result ->
			callback(result?.takeUnless { it == "null" })
		}
	}

	fun restoreReadingLocator(
		locator: String?,
		chapterPath: String,
		fallback: Float,
		exactOffset: Pair<Int, Int>?,
		callback: (Boolean) -> Unit,
	) {
		val generation = ++locatorRestoreGeneration
		val data = locator?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
		if (data == null || data.optString("path") != chapterPath) {
			applySavedFallback(fallback, exactOffset)
			callback(false)
			return
		}
		val encoded = org.json.JSONObject.quote(data.toString())
		val script = """(function(){window.__roveliLocatorState='pending';var d=JSON.parse($encoded);function run(){try{var body=document.body;if(!body||d.path!==${org.json.JSONObject.quote(chapterPath)})throw 0;function valid(n){var p=n&&n.parentElement;return !!p&&!p.closest('#roveli-chapter-start-spacer,.kotatsu-chapter-end,script,style,noscript');}var nodes=[],parts=[],w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT),n,total=0;while((n=w.nextNode()))if(valid(n)){nodes.push(n);parts.push(n.nodeValue||'');total+=n.length;}var text=parts.join(''),offset=Math.max(0,Math.min(total,d.offset|0)),quote=String(d.quote||'');if(quote&&text.slice(offset,offset+quote.length)!==quote){var from=Math.max(0,offset-512),found=text.indexOf(quote,from);if(found<0||found>offset+512)throw 0;offset=found;}var node=null,local=0,base=0;for(var i=0;i<nodes.length;i++){if(offset<=base+nodes[i].length){node=nodes[i];local=offset-base;break;}base+=nodes[i].length;}if(!node)throw 0;var range=document.createRange();range.setStart(node,Math.min(local,node.length));range.collapse(true);var rect=range.getBoundingClientRect();if(!rect||!isFinite(rect.top))throw 0;var scroller=document.scrollingElement;if(scroller)scroller.style.scrollBehavior='auto';if(${pagedReading})body.scrollLeft=Math.floor((body.scrollLeft+rect.left+1)/innerWidth)*innerWidth;else window.scrollTo(scrollX+rect.left-innerWidth*(Number(d.x)||0),scrollY+rect.top-innerHeight*(Number(d.y)||0));requestAnimationFrame(function(){requestAnimationFrame(function(){window.__roveliLocatorState='restored';});});}catch(e){window.__roveliLocatorState='miss';}}function ready(){requestAnimationFrame(function(){requestAnimationFrame(run);});}try{document.fonts&&document.fonts.ready?document.fonts.ready.then(ready):ready();}catch(e){ready();}setTimeout(function(){if(window.__roveliLocatorState==='pending')run();},800);return true;})()"""
		evaluateJavascript(script) {
			if (generation == locatorRestoreGeneration) pollLocatorRestore(generation, fallback, exactOffset, callback, 0)
		}
	}

	private fun pollLocatorRestore(
		generation: Int,
		fallback: Float,
		exactOffset: Pair<Int, Int>?,
		callback: (Boolean) -> Unit,
		attempt: Int,
	) {
		if (generation != locatorRestoreGeneration) return
		evaluateJavascript("window.__roveliLocatorState||''") { result ->
			when (result?.trim('"')) {
				"restored" -> callback(true)
				"miss" -> {
					applySavedFallback(fallback, exactOffset)
					callback(false)
				}
				else -> if (attempt < 40) locatorHandler.postDelayed({
					pollLocatorRestore(generation, fallback, exactOffset, callback, attempt + 1)
				}, 50L) else {
					applySavedFallback(fallback, exactOffset)
					callback(false)
				}
			}
		}
	}

	private fun applySavedFallback(fallback: Float, exactOffset: Pair<Int, Int>?) {
		if (exactOffset != null) scrollTo(exactOffset.first, exactOffset.second) else scrollToFraction(fallback)
	}
}
