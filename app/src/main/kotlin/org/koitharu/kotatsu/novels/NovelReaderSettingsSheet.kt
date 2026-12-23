package org.koitharu.kotatsu.novels

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.R as MaterialR
import org.koitharu.kotatsu.R
import java.util.Locale

/** Native in-reader settings panel. Preferences share NovelStore's existing reader preference file. */
internal class NovelReaderSettingsSheet(
	private val context: Context,
	private val preferences: SharedPreferences,
	private val onChanged: (String) -> Unit,
	private val onTtsAction: (TtsAction) -> Unit,
	private val onSliderChanged: (String, Int, Boolean) -> Unit = { _, _, _ -> },
	private val showTtsTab: Boolean = true,
	/** Keep the page above the sheet visible, so changes can be seen as they are made. */
	private val showPagePreview: Boolean = true,
) {
	enum class TtsAction { PLAY, PAUSE, STOP, PREVIOUS, NEXT, PICK_VOICE, PICK_LANGUAGE, ENGINE_SETTINGS }

	private val density = context.resources.displayMetrics.density
	private val surface by lazy { if (NovelTextSettings.isAmoled(preferences)) android.graphics.Color.BLACK else MaterialColors.getColor(context, MaterialR.attr.colorSurface, 0xFF151515.toInt()) }
	private val ink by lazy { if (NovelTextSettings.isAmoled(preferences)) android.graphics.Color.WHITE else MaterialColors.getColor(context, MaterialR.attr.colorOnSurface, 0xFFF4F4F4.toInt()) }
	private val muted by lazy { if (NovelTextSettings.isAmoled(preferences)) 0xFFBDBDBD.toInt() else MaterialColors.getColor(context, MaterialR.attr.colorOnSurfaceVariant, 0xFFBDBDBD.toInt()) }
	private val accent by lazy {
		if (NovelTextSettings.isAmoled(preferences)) android.graphics.Color.WHITE
		else MaterialColors.getColor(context, android.R.attr.colorAccent, 0xFFFFFFFF.toInt())
	}
	private val sliderActive by lazy {
		if (NovelTextSettings.isAmoled(preferences)) android.graphics.Color.WHITE
		else MaterialColors.getColor(context, androidx.appcompat.R.attr.colorPrimary, accent)
	}
	private val sliderInactive by lazy {
		if (NovelTextSettings.isAmoled(preferences)) 0xFF444444.toInt()
		else MaterialColors.getColor(context, MaterialR.attr.colorSecondaryContainer, muted)
	}
	private lateinit var tabLabels: List<TextView>
	private lateinit var pages: List<ScrollView>
	private lateinit var host: FrameLayout
	private lateinit var sheetBehavior: BottomSheetBehavior<FrameLayout>
	private var selectedTab = 0

	fun show(): BottomSheetDialog {
		NovelTextSettings.migratePalette(preferences)
		val dialog = BottomSheetDialog(context, R.style.ThemeOverlay_Kotatsu_BottomSheetDialog)
		val root = LinearLayout(context).apply {
			orientation = LinearLayout.VERTICAL
			background = GradientDrawable().apply {
				setColor(surface)
				val corner = dp(28).toFloat()
				cornerRadii = floatArrayOf(corner, corner, corner, corner, 0f, 0f, 0f, 0f)
				// A black sheet over a black page needs an edge.
				if (NovelTextSettings.isAmoled(preferences)) setStroke(dp(1), 0xFF444444.toInt())
			}
			setPadding(dp(12), dp(8), dp(12), dp(8))
		}
		val handle = View(context).apply {
			background = shape(muted, dp(3).toFloat())
			contentDescription = "Drag down to close reader settings"
			layoutParams = LinearLayout.LayoutParams(dp(52), dp(5)).apply { gravity = Gravity.CENTER; bottomMargin = dp(8) }
		}
		root.addView(handle)
		val tabs = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
		val names = if (showTtsTab) listOf("Reader", "General", "TTS") else listOf("Reader", "General")
		val indicators = names.map { _ -> View(context).apply { background = shape(accent, dp(3).toFloat()); visibility = View.INVISIBLE } }
		tabLabels = names.mapIndexed { index, name ->
			val item = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
			val label = TextView(context).apply {
				text = name
				textSize = 16f
				gravity = Gravity.CENTER
				setTextColor(if (index == 0) ink else muted)
				setPadding(dp(8), dp(10), dp(8), dp(8))
				contentDescription = "$name tab"
			}
			item.addView(label, LinearLayout.LayoutParams(-1, dp(42)))
			item.addView(indicators[index], LinearLayout.LayoutParams(dp(64), dp(3)))
			item.setOnClickListener { selectTab(index, tabLabels, indicators, pages) }
			tabs.addView(item, LinearLayout.LayoutParams(0, -2, 1f))
			label
		}
		indicators[0].visibility = View.VISIBLE
		root.addView(tabs)
		host = FrameLayout(context)
		pages = if (showTtsTab) listOf(readerPage(), generalPage(), ttsPage()) else listOf(readerPage(), generalPage())
		pages.forEachIndexed { index, page ->
			page.visibility = if (index == 0) View.VISIBLE else View.GONE
			host.addView(page, FrameLayout.LayoutParams(-1, -2))
		}
		root.addView(host, LinearLayout.LayoutParams(-1, -2))
		ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
			val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
			view.setPadding(dp(12), dp(8), dp(12), dp(8) + bottom)
			insets
		}
		dialog.setContentView(root)
		dialog.window?.setDimAmount(if (showPagePreview) 0f else .28f)
		dialog.setOnShowListener {
			val sheet = dialog.findViewById<View>(MaterialR.id.design_bottom_sheet) ?: return@setOnShowListener
			sheet.background = null // The content draws its own rounded surface.
			sheetBehavior = BottomSheetBehavior.from(sheet as FrameLayout)
			(sheet.layoutParams as? ViewGroup.LayoutParams)?.let { params ->
				params.height = ViewGroup.LayoutParams.WRAP_CONTENT
				sheet.layoutParams = params
			}
			sheetBehavior.apply {
				state = BottomSheetBehavior.STATE_EXPANDED
				skipCollapsed = true
				isHideable = true
				peekHeight = 0
			}
			resizeSheetForTab()
		}
		dialog.show()
		return dialog
	}

	private fun selectTab(index: Int, labels: List<TextView>, indicators: List<View>, pageList: List<ScrollView>) {
		selectedTab = index
		labels.forEachIndexed { i, label ->
			label.setTextColor(if (i == index) ink else muted)
			label.setTypeface(null, if (i == index) Typeface.BOLD else Typeface.NORMAL)
			indicators[i].visibility = if (i == index) View.VISIBLE else View.INVISIBLE
			pageList[i].visibility = if (i == index) View.VISIBLE else View.GONE
		}
		resizeSheetForTab()
	}

	private fun resizeSheetForTab() {
		if (!::host.isInitialized || !::sheetBehavior.isInitialized) return
		host.post {
			val root = host.parent as? View ?: return@post
			val sheet = root.parent as? View ?: return@post
			val screen = context.resources.displayMetrics.heightPixels
			val insets = ViewCompat.getRootWindowInsets(host)?.getInsets(WindowInsetsCompat.Type.systemBars())
			val available = (screen - (insets?.top ?: 0) - (insets?.bottom ?: 0)).coerceAtLeast(dp(320))
			val activePage = pages.firstOrNull { it.visibility == View.VISIBLE }
			val content = activePage?.getChildAt(0)
			val contentWidth = (host.width.takeIf { it > 0 } ?: root.width).coerceAtLeast(dp(1))
			content?.measure(View.MeasureSpec.makeMeasureSpec(contentWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
			val contentHeight = content?.measuredHeight ?: host.measuredHeight
			val fixed = (root.measuredHeight - host.height).coerceAtLeast(dp(64))
			val maxSheet = (available * if (showPagePreview) .5f else .92f).toInt()
			val target = (contentHeight + fixed).coerceAtMost(maxSheet).coerceAtLeast(dp(280))
			android.util.Log.d("ReaderSheetMeasure", "tabContent=$contentHeight fixed=$fixed target=$target max=$maxSheet")
			(host.layoutParams as? LinearLayout.LayoutParams)?.let { params ->
				params.height = (target - fixed).coerceAtLeast(dp(180))
				host.layoutParams = params
			}
			sheet.layoutParams = sheet.layoutParams.apply { height = target }
			sheet.requestLayout()
			sheetBehavior.state = BottomSheetBehavior.STATE_EXPANDED
		}
	}

	private fun readerPage(): ScrollView = page().apply {
		addSection("Display")
		addSlider("Text size", "fontSize", 12, 50, 18, "")
		addPalette()
		addAlignment()
		addSlider("Line height", "lineHeight", 130, 200, 155, "×", 10) { "${"%.1f".format(Locale.ROOT, it / 100f)}×" }
		addSlider("Padding", "margin", 0, 50, 20, "", 2)
		addFonts()
	}

	private fun generalPage(): ScrollView = page().apply {
		val generalPageView = this
		addSection("Display")
		addSwitch("Fullscreen", "Hide the status bar and navigation bar while reading", "fullScreenMode", true)
		addSwitch("Battery & time", "Show the device battery and clock in the reading footer", "showBatteryAndTime", preferences.getBoolean("footerBattery", true) || preferences.getBoolean("footerClock", true))
		addSwitch("Reading progress", "Show chapter progress at the bottom of the screen", "footerProgress", true)
		addSwitch("Vertical seekbar", "Show a side slider to jump within this chapter", "verticalSeekbar", true)
		addSection("Line Guide")
		addSwitch("Line Guide", "Dim text outside the selected reading line", "lineGuideEnabled", false) {
			generalPageView.rebuildGeneral()
		}
		if (preferences.getBoolean("lineGuideEnabled", false)) {
			addSlider("Dimming intensity", "lineGuideDim", 0, 95, 75, "%")
			append(TextView(context).apply { text = "Guide size"; textSize = 16f; setTextColor(ink); setPadding(dp(12), dp(8), 0, dp(8)) })
			val sizes = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
			listOf(1, 2, 3).forEach { count ->
				val selected = preferences.getInt("lineGuideLines", 1) == count
				val control = button("$count line${if (count == 1) "" else "s"}", selected) {
					preferences.edit().putInt("lineGuideLines", count).apply()
					onChanged("lineGuideLines")
					generalPageView.rebuildGeneral()
				}
				sizes.addView(control, LinearLayout.LayoutParams(0, dp(44), 1f))
			}
			append(sizes, LinearLayout.LayoutParams(-1, -2))
			addSwitch("Follow reading position", "Keep the guide near the current passage while scrolling", "lineGuideFollow", true)
		}
		addSwitch("Remove extra spacing", "Collapse empty paragraphs and repeated line breaks", "removeExtraParagraphSpacing", false, reload = true)
		addSwitch("Bionic reading", "Emphasize the beginning of words", "bionicReading", false, reload = true)
		addSwitch("Keep screen on", "Prevent sleep while this reader is open", "keepScreenOn", true)
		addSection("Navigation")
		addSwitch("Auto-scroll", "Start or stop steady scrolling; adjust speed below", "autoScroll", false)
		if (preferences.getBoolean("autoScroll", false)) addSlider("Auto-scroll speed", "autoScrollSpeed", 1, 20, 4, " px / 50 ms")
		addSwitch("Swipe between chapters", "Swipe horizontally to open the adjacent chapter", "swipeGestures", false)
		addSwitch("Volume button scrolling", "Use volume buttons to scroll the current chapter", "useVolumeButtons", false)
		addSwitch("Tap to scroll", "Tap the screen edges to scroll within this chapter", "tapToScroll", false)
		addSwitch("Disable reader animations", "Use instant scrolling and page transitions", "pageReaderDisableAnimation", false)
		addSection("Reading Mode")
		addSwitch("Paged reading (Experimental)", "Lay chapter out as horizontal pages; swipe left or right", "pageReader", false, descriptionExtra = "Experimental. Some complex EPUB layouts may paginate imperfectly.")
		if (preferences.getBoolean("pageReader", false)) {
			addSwitch("Invert volume buttons", "Reverse page and scroll direction for volume keys", "pageReaderInvertVolumeButtons", false)
		}
	}

	private fun ttsPage(): ScrollView = page().apply {
		addSection("Text to Speech")
		addSwitch("Enable TTS", "Allow the system speech engine to read this book", "TTSEnable", true) {
			if (!it) onTtsAction(TtsAction.STOP)
		}
		listOf(
			listOf("Previous" to TtsAction.PREVIOUS, "Play" to TtsAction.PLAY, "Pause" to TtsAction.PAUSE),
			listOf("Stop" to TtsAction.STOP, "Next" to TtsAction.NEXT),
		).forEach { controlsInRow ->
			val controls = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
			controlsInRow.forEach { (label, action) ->
				controls.addView(button(label) { if (preferences.getBoolean("TTSEnable", true)) onTtsAction(action) }, LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(4) })
			}
			append(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
		}
		addActionRow("Voice", "Select a voice provided by the Android speech engine", TtsAction.PICK_VOICE)
		addActionRow("Language", preferences.getString("ttsLanguage", "System default") ?: "System default", TtsAction.PICK_LANGUAGE)
		addActionRow("Speech engine", "Open Android text-to-speech settings", TtsAction.ENGINE_SETTINGS)
		addSwitch("Auto chapter advance", "Continue speaking in the next chapter", "ttsAutoPageAdvance", false)
		addSwitch("Scroll with speech", "Move the reading position to the spoken paragraph", "ttsScrollWithSpeech", true)
		addSwitch("Scroll to top", "Start each automatically advanced chapter at its beginning", "ttsScrollToTop", true)
		addSlider("Speech rate", "speechRate", 50, 300, 100, "%")
		addSlider("Pitch", "speechPitch", 50, 200, 100, "%")
		val content = tag as LinearLayout
		content.children.drop(2).forEach { setTreeEnabled(it, preferences.getBoolean("TTSEnable", true)) }
	}

	private fun page(): ScrollView {
		val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(4), dp(24)) }
		return ScrollView(context).apply {
			isFillViewport = true
			// Lets the sheet scroll back to the top before a downward drag closes it.
			isNestedScrollingEnabled = true
			addView(content)
			tag = content
		}
	}

	private fun ScrollView.append(view: View) = (tag as LinearLayout).addView(view)
	private fun ScrollView.append(view: View, params: ViewGroup.LayoutParams) = (tag as LinearLayout).addView(view, params)

	private fun ScrollView.addSection(title: String) {
		append(TextView(context).apply {
			text = title
			textSize = 15f
			setTextColor(muted)
			setTypeface(typeface, Typeface.BOLD)
			ViewCompat.setAccessibilityHeading(this, true)
			setPadding(dp(12), dp(18), dp(12), dp(4))
		}, LinearLayout.LayoutParams(-1, -2))
	}

	private fun ScrollView.addSlider(
		label: String,
		key: String,
		min: Int,
		max: Int,
		default: Int,
		unit: String,
		step: Int = 1,
		formatter: ((Int) -> String)? = null,
	) {
		val stored = preferences.getInt(key, default).coerceIn(min, max)
		val current = min + (((stored - min + step / 2) / step) * step)
		if (current != stored && key in setOf("fontSize", "lineHeight", "margin")) {
			preferences.edit().putInt(key, current).apply()
			onSliderChanged(key, current, true)
		}
		val group = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8)) }
		val title = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
		title.addView(TextView(context).apply { text = label; textSize = 16f; setTextColor(ink) }, LinearLayout.LayoutParams(0, -2, 1f))
		val valueLabel = TextView(context).apply { textSize = 16f; setTextColor(ink) }
		title.addView(valueLabel)
		group.addView(title)
		val slider = SeekBar(context).apply {
			this.max = (max - min) / step
			progress = (current - min) / step
			progressTintList = android.content.res.ColorStateList.valueOf(sliderActive)
			thumbTintList = android.content.res.ColorStateList.valueOf(sliderActive)
			contentDescription = label
		}
		fun render(value: Int) { valueLabel.text = formatter?.invoke(value) ?: "$value$unit" }
		render(current)
		var selectedValue = current
		slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
			override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
				val value = min + progress * step
				selectedValue = value
				render(value)
				if (fromUser) onSliderChanged(key, value, false)
			}
			override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
			override fun onStopTrackingTouch(seekBar: SeekBar) { onSliderChanged(key, selectedValue, true) }
		})
		if (key == "fontSize" || key == "lineHeight" || key == "margin") {
			val discrete = NovelDiscreteSlider(context).apply {
				minimum = min; maximum = max; interval = step
				value = current
				contentDescription = label
				setPalette(sliderActive, sliderInactive)
				listener = { value, finished ->
					selectedValue = value
					render(value)
					onSliderChanged(key, value, finished)
				}
			}
			group.addView(discrete, LinearLayout.LayoutParams(-1, dp(48)))
		} else group.addView(slider)
		append(group, LinearLayout.LayoutParams(-1, -2))
	}

	private fun ScrollView.addPalette() {
		append(TextView(context).apply { text = "Color"; textSize = 16f; setTextColor(ink); setPadding(dp(12), dp(10), 0, dp(8)) })
		val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(8), 0, dp(8), 0) }
		val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
		val customColors = preferences.contains("backgroundColor") || preferences.contains("textColor")
		val current = preferences.getInt("theme", 0)
		// The stored value is 0 for automatic colors, then each palette's position plus one.
		(listOf(NovelTextSettings.autoPalette(night)) + NovelTextSettings.palettes).forEachIndexed { theme, palette ->
			val selected = if (theme == 0) current !in 1..NovelTextSettings.palettes.size && !customColors else current == theme
			row.addView(swatch(palette, isAuto = theme == 0, selected = selected) { view ->
				preferences.edit().putInt("theme", theme).remove("backgroundColor").remove("textColor").apply()
				onChanged("theme")
				pageFor(view).rebuild()
			}, LinearLayout.LayoutParams(dp(56), dp(56)))
		}
		append(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, dp(66)))
	}

	private fun swatch(palette: NovelTextSettings.Palette, isAuto: Boolean, selected: Boolean, onClick: (View) -> Unit) =
		FrameLayout(context).apply {
			contentDescription = "${palette.name} theme${if (selected) ", selected" else ""}"
			isFocusable = true
			setOnClickListener(onClick)
			if (selected) background = GradientDrawable().apply {
				shape = GradientDrawable.OVAL
				setColor(android.graphics.Color.TRANSPARENT)
				setStroke(dp(2), sliderActive)
			}
			addView(TextView(context).apply {
				text = if (isAuto) palette.name else "A"
				textSize = if (isAuto) 14f else 20f
				gravity = Gravity.CENTER
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
				setTextColor(android.graphics.Color.parseColor(palette.foreground))
				background = shape(android.graphics.Color.parseColor(palette.background), dp(24).toFloat()).apply {
					setStroke(dp(1), MaterialColors.getColor(context, MaterialR.attr.colorOutlineVariant, muted))
				}
			}, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.CENTER))
			if (selected) addView(ImageView(context).apply {
				setImageResource(R.drawable.ic_check)
				imageTintList = android.content.res.ColorStateList.valueOf(surface)
				background = shape(sliderActive, dp(9).toFloat())
				setPadding(dp(3), dp(3), dp(3), dp(3))
				importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
			}, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.BOTTOM or Gravity.END))
		}

	private fun pageFor(view: View): ScrollView = view.parent.let { parent ->
		var node: android.view.ViewParent? = parent
		while (node != null && node !is ScrollView) node = node.parent
		(node as? ScrollView) ?: error("Reader palette is detached")
	}

	private fun ScrollView.rebuild() {
		val parent = parent as? ViewGroup ?: return
		val index = parent.indexOfChild(this)
		val wasVisible = visibility == View.VISIBLE
		val previousScroll = scrollY
		val replacement = when (index) {
			1 -> generalPage()
			2 -> ttsPage()
			else -> readerPage()
		}
		replacement.visibility = if (index == selectedTab && wasVisible) View.VISIBLE else View.GONE
		replacement.post { replacement.scrollTo(0, previousScroll) }
		parent.removeViewAt(index)
		parent.addView(replacement, index, FrameLayout.LayoutParams(-1, -1))
		pages = pages.toMutableList().also { it[index] = replacement }
	}

	private fun ScrollView.rebuildGeneral() {
		val parent = parent as? ViewGroup ?: return
		val index = parent.indexOfChild(this)
		val wasVisible = visibility == View.VISIBLE
		val previousScroll = scrollY
		val replacement = generalPage()
		replacement.visibility = if (index == selectedTab && wasVisible) View.VISIBLE else View.GONE
		replacement.post { replacement.scrollTo(0, previousScroll) }
		parent.removeViewAt(index)
		parent.addView(replacement, index, FrameLayout.LayoutParams(-1, -1))
		pages = pages.toMutableList().also { it[index] = replacement }
	}

	private fun ScrollView.addAlignment() {
		append(TextView(context).apply { text = "Text alignment"; textSize = 16f; setTextColor(ink); setPadding(dp(12), dp(8), 0, dp(8)) })
		val labels = listOf("Left", "Center", "Justify", "Right")
		val row = LinearLayout(context).apply {
			orientation = LinearLayout.HORIZONTAL
			background = shape(android.graphics.Color.TRANSPARENT, dp(22).toFloat(), muted)
			clipToOutline = true
		}
		labels.forEachIndexed { index, label ->
			val current = preferences.getInt("alignment", 0)
			if (index > 0) row.addView(View(context).apply { setBackgroundColor(muted) }, LinearLayout.LayoutParams(dp(1), dp(24)).apply { gravity = Gravity.CENTER_VERTICAL })
			val control = FrameLayout(context).apply {
				contentDescription = "Align $label${if (index == current) ", selected" else ""}"
				isSelected = index == current
				isFocusable = true
				if (index == current) setBackgroundColor(if (NovelTextSettings.isAmoled(preferences)) 0xFF3A3A3A.toInt() else MaterialColors.getColor(context, MaterialR.attr.colorSecondaryContainer, 0xFF444444.toInt()))
				addView(AlignmentGlyph(context, index, ink), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
				setOnClickListener {
				preferences.edit().putInt("alignment", index).apply(); onChanged("alignment");
				val page = row.parent.parent as? ScrollView
				page?.rebuild()
				}
			}
			row.addView(control, LinearLayout.LayoutParams(0, dp(44), 1f))
		}
		append(row, LinearLayout.LayoutParams(-1, -2))
	}

	private fun ScrollView.addFonts() {
		append(TextView(context).apply { text = "Font style"; textSize = 16f; setTextColor(ink); setPadding(dp(12), dp(14), 0, dp(8)) })
		val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(2), dp(4), dp(8)) }
		val selectedIndex = preferences.getInt("font", 0).coerceIn(NovelTextSettings.fonts.indices)
		NovelTextSettings.fonts.forEachIndexed { index, font ->
			val chip = button(font.name, selected = index == selectedIndex) {
				preferences.edit().putInt("font", index).apply(); onChanged("font")
				val parentScroll = row.parent.parent.parent as? ScrollView
				parentScroll?.rebuild()
			}
			if (font.asset != null) runCatching { chip.typeface = Typeface.createFromAsset(context.assets, "fonts/${font.asset}") }
			row.addView(chip, LinearLayout.LayoutParams(-2, dp(44)).apply { marginEnd = dp(8) })
		}
		append(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) }, LinearLayout.LayoutParams(-1, dp(62)))
	}

	private fun ScrollView.addSwitch(
		label: String,
		description: String,
		key: String,
		default: Boolean,
		reload: Boolean = false,
		descriptionExtra: String? = null,
		afterChange: ((Boolean) -> Unit)? = null,
	) {
		val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(8), dp(8), dp(8)) }
		val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
		textColumn.addView(TextView(context).apply { text = label; textSize = 16f; setTextColor(ink); contentDescription = label })
		textColumn.addView(TextView(context).apply { text = listOfNotNull(description, descriptionExtra).joinToString("\n"); textSize = 13f; setTextColor(muted) })
		row.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
		val toggle = MaterialSwitch(context).apply {
			isChecked = if (key == "tapToScroll") preferences.getBoolean(key, preferences.getInt("edgeTap", 0) == 1) else preferences.getBoolean(key, default)
			contentDescription = label
			if (NovelTextSettings.isAmoled(preferences)) {
				val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
				thumbTintList = android.content.res.ColorStateList(states, intArrayOf(android.graphics.Color.WHITE, 0xFFBDBDBD.toInt()))
				trackTintList = android.content.res.ColorStateList(states, intArrayOf(0x66FFFFFF, 0xFF454545.toInt()))
			}
			setOnCheckedChangeListener { _, checked ->
				preferences.edit().putBoolean(key, checked).apply()
				if (key == "tapToScroll") preferences.edit().putInt("edgeTap", if (checked) 1 else 0).apply()
				onChanged(if (reload) "reload:$key" else key)
				afterChange?.invoke(checked)
				if (key == "TTSEnable") {
					val content = row.parent as? ViewGroup
					val index = content?.indexOfChild(row) ?: -1
					if (content != null && index >= 0) for (i in index + 1 until content.childCount) setTreeEnabled(content.getChildAt(i), checked)
				}
				if (key == "autoScroll" || key == "pageReader") {
					val page = row.parent.parent as? ScrollView
					page?.rebuild()
				}
			}
		}
		row.addView(toggle)
		row.setOnClickListener { toggle.isChecked = !toggle.isChecked }
		append(row, LinearLayout.LayoutParams(-1, -2))
	}

	private fun ScrollView.addActionRow(title: String, detail: String, action: TtsAction) {
		val row = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)); isClickable = true; isFocusable = true }
		row.addView(TextView(context).apply { text = title; textSize = 16f; setTextColor(ink) })
		row.addView(TextView(context).apply { text = detail; textSize = 13f; setTextColor(muted) })
		row.setOnClickListener { onTtsAction(action) }
		append(row, LinearLayout.LayoutParams(-1, -2))
	}

	private fun button(label: String, selected: Boolean = false, onClick: () -> Unit): MaterialButton =
		MaterialButton(context).apply {
			text = label
			isAllCaps = false
			textSize = 13f
			setOnClickListener { onClick() }
			val amoled = NovelTextSettings.isAmoled(preferences)
			setBackgroundColor(if (amoled) (if (selected) 0xFF444444.toInt() else 0xFF242424.toInt()) else if (selected) MaterialColors.getColor(this, MaterialR.attr.colorSecondaryContainer, 0xFF444444.toInt()) else MaterialColors.getColor(this, MaterialR.attr.colorSurfaceVariant, 0xFF292929.toInt()))
			setTextColor(if (amoled) android.graphics.Color.WHITE else if (selected) MaterialColors.getColor(this, MaterialR.attr.colorOnSecondaryContainer, ink) else ink)
		}

	private fun shape(color: Int, radius: Float, stroke: Int? = null) = GradientDrawable().apply {
		setColor(color); cornerRadius = radius
		stroke?.let { setStroke(dp(2), it) }
	}

	private fun setTreeEnabled(view: View, enabled: Boolean) {
		view.isEnabled = enabled
		view.alpha = if (enabled) 1f else .45f
		if (view is ViewGroup) for (index in 0 until view.childCount) setTreeEnabled(view.getChildAt(index), enabled)
	}

	private val LinearLayout.children: Sequence<View>
		get() = (0 until childCount).asSequence().map(::getChildAt)

	private fun dp(value: Int) = (value * density).toInt()
}

private class AlignmentGlyph(context: Context, private val alignment: Int, color: Int) : View(context) {
	private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; strokeWidth = 2.2f * resources.displayMetrics.density; strokeCap = Paint.Cap.SQUARE }
	override fun onDraw(canvas: Canvas) {
		super.onDraw(canvas)
		val density = resources.displayMetrics.density
		val widths = if (alignment == 2) floatArrayOf(.86f, .86f, .86f, .86f) else floatArrayOf(.86f, .58f, .86f, .70f)
		val x0 = 2f * density; val x1 = width - x0
		for (i in widths.indices) {
			val w = (x1 - x0) * widths[i]
			val left = when (alignment) { 1 -> (width - w) / 2f; 2 -> x0; 3 -> x1 - w; else -> x0 }
			canvas.drawLine(left, (3f + i * 6f) * density, left + w, (3f + i * 6f) * density, paint)
		}
	}
}
