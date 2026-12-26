package org.koitharu.kotatsu.novels

import android.content.SharedPreferences
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode

internal object NovelTextSettings {
	data class Palette(val name: String, val background: String, val foreground: String)
	data class Font(val name: String, val family: String, val asset: String? = null)

	val palettes = listOf(
		Palette("Light gray", "#F5F5FA", "#111111"),
		Palette("White", "#FFFFFF", "#000000"),
		Palette("Sepia", "#F7DFC6", "#593100"),
		Palette("Soft mint", "#DCE5E2", "#000000"),
		Palette("Dark", "#292832", "#CCCCCC"),
		Palette("AMOLED", "#000000", "#FFFFFFB3"),
	)
	val fonts = listOf(
		Font("Original", "", null),
		Font("Lora", "lora", "lora.ttf"),
		Font("Nunito", "nunito", "nunito.ttf"),
		Font("Noto Sans", "noto-sans", "noto-sans.ttf"),
		Font("Open Sans", "open-sans", "open-sans.ttf"),
		Font("Arbutus Slab", "arbutus-slab", "arbutus-slab.ttf"),
		Font("Domine", "domine", "domine.ttf"),
		Font("Lato", "lato", "lato.ttf"),
		Font("PT Serif", "pt-serif", "pt-serif.ttf"),
		Font("OpenDyslexic", "OpenDyslexic3-Regular", "OpenDyslexic3-Regular.ttf"),
		Font("Monospace", "monospace", null),
	)
	/** Default page colors, used while no palette is chosen. They follow the app's light or dark theme. */
	fun autoPalette(dark: Boolean) =
		if (dark) Palette("Auto", "#181818", "#E6E6E6") else Palette("Auto", "#FFFFFF", "#222222")

	private val alignments = listOf("left", "center", "justify", "right")

	/** Maps legacy native theme values to the six LNReader presets once, without resetting custom colors. */
	fun migratePalette(settings: SharedPreferences) {
		if (settings.getBoolean("readerPaletteV1", false) && settings.getBoolean("readerFontV1", false)) return
		val edit = settings.edit()
		if (!settings.getBoolean("readerPaletteV1", false)) {
			val legacy = settings.getInt("theme", 0)
			// Legacy native values were 1=white, 2=AMOLED, 3=sepia.
			edit.putInt("theme", when (legacy) { 1 -> 2; 2 -> 6; 3 -> 3; else -> 0 })
			edit.putBoolean("readerPaletteV1", true)
		}
		if (!settings.getBoolean("readerFontV1", false)) {
			if (settings.contains("font")) {
				val index = when (settings.getInt("font", 0)) { 0 -> 8; 1 -> 4; 2 -> 10; else -> 0 }
				edit.putInt("font", index)
			}
			edit.putBoolean("readerFontV1", true)
		}
		edit.apply()
	}

	fun colors(settings: SharedPreferences, dark: Boolean): Pair<String, String> = with(settings) {
		val preset = getInt("theme", 0)
		val base = when {
			preset in 1..palettes.size -> palettes[preset - 1].let { it.background to it.foreground }
			else -> autoPalette(dark).let { it.background to it.foreground }
		}
		return (getString("backgroundColor", null) ?: base.first) to (getString("textColor", null) ?: base.second)
	}

	fun hasFooter(settings: SharedPreferences) =
		settings.getBoolean("footerBattery", true) || settings.getBoolean("footerProgress", true) ||
			settings.getBoolean("footerClock", true)

	fun isAmoled(settings: SharedPreferences) = settings.getInt("theme", 0) == palettes.size

	fun css(settings: SharedPreferences, dark: Boolean, preview: Map<String, Int> = emptyMap()): String = with(settings) {
		val (background, foreground) = colors(settings, dark)
		val font = fonts.getOrElse(getInt("font", 0)) { fonts.first() }
		val alignment = alignments.getOrElse(getInt("alignment", 0)) { alignments.first() }
		val fontSize = preview["fontSize"] ?: getInt("fontSize", 18).coerceIn(12, 50)
		val lineHeight = ((preview["lineHeight"] ?: getInt("lineHeight", 155).coerceIn(130, 200)) / 100.0)
		val padding = preview["margin"] ?: getInt("margin", 20).coerceIn(0, 50)
		val paragraph = getInt("paragraph", 12).coerceIn(0, 40)
		val paged = getBoolean("pageReader", false)
		val footerPadding = if (hasFooter(settings)) "padding-bottom: 30px !important;" else ""
		val fontFace = font.asset?.let {
			"@font-face { font-family: '${font.family}'; src: url('https://novel.invalid/__assets/fonts/$it') format('truetype'); font-display: swap; }"
		}.orEmpty()
		val chosenFont = if (font.family.isNotEmpty()) "font-family: '${font.family}' !important;" else ""
		val pagination = if (paged) """
			html, body { height: 100% !important; overflow-x: auto !important; overflow-y: hidden !important; }
			body { height: calc(100vh - 24px) !important; column-width: calc(100vw - ${padding * 2}px) !important;
				column-gap: ${padding * 2}px !important; column-fill: auto !important; }
			img, svg, video { break-inside: avoid; }
		""" else "html, body { overflow-x: hidden !important; overflow-y: auto !important; }"
		"""
			$fontFace
			html, body { background: $background !important; color: $foreground !important; }
			body { box-sizing: border-box !important; width: 100% !important; max-width: none !important; min-height: 100vh !important;
				margin: 0 !important; padding: 0 ${padding}px ${if (hasFooter(settings)) 30 else 0}px ${padding}px !important;
				font-size: ${fontSize}px !important; line-height: $lineHeight !important; $chosenFont
				text-align: $alignment !important; overflow-wrap: break-word; }
			html body p, html body div, html body li, html body blockquote, html body dd, html body dt, html body pre, html body figcaption {
				box-sizing: border-box !important; color: $foreground !important; font-size: ${fontSize}px !important;
				line-height: $lineHeight !important; $chosenFont text-align: $alignment !important;
			}
			body * { color: $foreground !important; background-color: transparent !important; }
			p { margin-block-end: ${if (getBoolean("removeExtraParagraphSpacing", false)) 4 else paragraph}px !important; }
			${if (getBoolean("removeExtraParagraphSpacing", false)) "p:empty, div:empty { display: none !important; }" else ""}
			img, svg, video { max-width: 100% !important; height: auto !important; background-color: transparent !important; }
			a { color: $foreground !important; text-decoration: underline; }
			$pagination
		""".trimIndent()
	}

	/** Style patch is replaced per document; text nodes keep their logical location through reflow. */
	fun liveStyleScript(css: String, settings: SharedPreferences, preview: Map<String, Int>, fallback: Float, dark: Boolean, chapterEndCss: String): String {
		val font = fonts.getOrElse(settings.getInt("font", 0)) { fonts.first() }
		val fontSize = preview["fontSize"] ?: settings.getInt("fontSize", 18).coerceIn(12, 50)
		val lineHeight = ((preview["lineHeight"] ?: settings.getInt("lineHeight", 155).coerceIn(130, 200)) / 100.0)
		val padding = preview["margin"] ?: settings.getInt("margin", 20).coerceIn(0, 50)
		val alignment = listOf("left", "center", "justify", "right").getOrElse(settings.getInt("alignment", 0)) { "left" }
		val (background, foreground) = colors(settings, dark)
		val fallbackFraction = fallback.coerceIn(0f, 1f)
		return """
			(function(){
			  var body=document.body, root=document.documentElement;
			  if(!body||!root)return false;
			  var paged=${settings.getBoolean("pageReader", false)};
			  var fallback=$fallbackFraction;
			  var targetX=innerWidth*.5,targetY=innerHeight*.42;
			  var anchor=null;
			  try {
			    var r=document.caretRangeFromPoint?document.caretRangeFromPoint(targetX,targetY):null;
			    if(r&&r.startContainer&&r.startContainer.nodeType===3){
			      var w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT),n,index=0;
			      while((n=w.nextNode())){if(n===r.startContainer)break;index++;}
			      if(n){var q=document.createRange(),offset=Math.min(r.startOffset,Math.max(0,n.length-1));q.setStart(n,offset);q.setEnd(n,Math.min(n.length,offset+1));var rect=q.getBoundingClientRect();anchor={index:index,offset:offset,left:rect.left,top:rect.top};}
			    }
			  }catch(e){}
			  var style=document.getElementById('roveli-live-settings');
			  if(!style){style=document.createElement('style');style.id='roveli-live-settings';(document.head||root).appendChild(style);}
			  style.textContent=${org.json.JSONObject.quote(css)};
			  var endStyle=document.getElementById('roveli-chapter-end-settings');
			  if(endStyle)endStyle.textContent=${org.json.JSONObject.quote(chapterEndCss)};
		  root.style.setProperty('background-color',${org.json.JSONObject.quote(background)},'important');root.style.setProperty('color',${org.json.JSONObject.quote(foreground)},'important');
		  body.style.setProperty('background-color',${org.json.JSONObject.quote(background)},'important');body.style.setProperty('color',${org.json.JSONObject.quote(foreground)},'important');
		  body.style.setProperty('box-sizing','border-box','important');body.style.setProperty('width','100%','important');body.style.setProperty('max-width','none','important');body.style.setProperty('margin','0','important');
		  body.style.setProperty('padding','0 ${padding}px ${if (hasFooter(settings)) 30 else 0}px ${padding}px','important');
			Array.prototype.forEach.call(body.querySelectorAll('*'),function(el){if(el.closest('.kotatsu-chapter-end')||el.id==='roveli-chapter-start-spacer')return;if(!/^(IMG|SVG|VIDEO|CANVAS)$/.test(el.tagName))el.style.setProperty('background-color','transparent','important');});
			  var blocks=body.querySelectorAll('p,div,li,blockquote,dd,dt,pre,figcaption');
			  var targets=[body];for(var i=0;i<blocks.length;i++)targets.push(blocks[i]);
		  targets.forEach(function(el){
		    if(el.closest('.kotatsu-chapter-end')||el.id==='roveli-chapter-start-spacer')return;
			    if(!el.hasAttribute('data-roveli-font-saved')){el.setAttribute('data-roveli-font-saved','1');el.setAttribute('data-roveli-font-original',el.style.getPropertyValue('font-family'));el.setAttribute('data-roveli-font-priority',el.style.getPropertyPriority('font-family'));}
			    el.style.setProperty('font-size','${fontSize}px','important');
			    el.style.setProperty('line-height','$lineHeight','important');
		    el.style.setProperty('color',${org.json.JSONObject.quote(foreground)},'important');
			    el.style.setProperty('text-align','$alignment','important');
			    ${if (font.family.isNotEmpty()) "el.style.setProperty('font-family',${org.json.JSONObject.quote(font.family)},'important');" else "var f=el.getAttribute('data-roveli-font-original')||'',p=el.getAttribute('data-roveli-font-priority')||'';if(f)el.style.setProperty('font-family',f,p);else el.style.removeProperty('font-family');"}
			  });
		  var done=false;function finish(){if(done)return;done=true;requestAnimationFrame(function(){requestAnimationFrame(function(){
			      var restored=false;
			      try{if(anchor){var w=document.createTreeWalker(body,NodeFilter.SHOW_TEXT),n,index=0;while((n=w.nextNode())){if(index++===anchor.index)break;}if(n){var q=document.createRange(),offset=Math.min(anchor.offset,Math.max(0,n.length-1));q.setStart(n,offset);q.setEnd(n,Math.min(n.length,offset+1));var rect=q.getBoundingClientRect();if(paged)body.scrollLeft=Math.floor((body.scrollLeft+rect.left+1)/innerWidth)*innerWidth;else window.scrollBy(0,rect.top-anchor.top);restored=true;}}}catch(e){}
			      if(!restored){var range=paged?Math.max(0,body.scrollWidth-innerWidth):Math.max(0,root.scrollHeight-innerHeight);if(paged)body.scrollLeft=Math.round(range*fallback/innerWidth)*innerWidth;else window.scrollTo(0,range*fallback);}
		    });});}
		  try{document.fonts&&document.fonts.ready?document.fonts.ready.then(finish):finish();}catch(e){finish();}
		  setTimeout(finish,250);
		  return true;
			})()
		""".trimIndent()
	}

	/** Apply the supplied LNReader bionic/spacing behavior to a transient DOM copy, never to the EPUB archive. */
	fun prepareHtml(html: String, settings: SharedPreferences): String {
		if (!settings.getBoolean("bionicReading", false) && !settings.getBoolean("removeExtraParagraphSpacing", false)) return html
		val document = Jsoup.parse(html)
		if (settings.getBoolean("removeExtraParagraphSpacing", false)) {
			document.select("p:empty").remove()
			document.select("br + br + br").forEach { it.remove() }
		}
		if (settings.getBoolean("bionicReading", false)) {
			val nodes = ArrayList<TextNode>()
			collectText(document.body(), nodes)
			nodes.forEach { textNode ->
				if (textNode.parent() == null || textNode.text().isBlank()) return@forEach
				val source = textNode.getWholeText()
				val transformed = StringBuilder()
				var cursor = 0
				val words = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}'’\\-]*")
				words.findAll(source).forEach { match ->
					transformed.append(Element("span").text(source.substring(cursor, match.range.first)).html())
					val word = match.value
					val bold = ((word.length + 1) / 2).coerceAtLeast(1)
					transformed.append("<span class=\"roveli-bionic\"><b>")
					transformed.append(Element("span").text(word.substring(0, bold)).html())
					transformed.append("</b>")
					transformed.append(Element("span").text(word.substring(bold)).html())
					transformed.append("</span>")
					cursor = match.range.last + 1
				}
				if (cursor == 0) return@forEach
				transformed.append(Element("span").text(source.substring(cursor)).html())
				textNode.before(transformed.toString())
				textNode.remove()
			}
		}
		return document.outerHtml()
	}

	fun addChapterStartSpacer(html: String, height: Int): String {
		val spacer = "<div id=\"roveli-chapter-start-spacer\" aria-hidden=\"true\" style=\"display:block;height:${height.coerceAtLeast(0)}px;margin:0;padding:0;border:0;line-height:0\"></div>"
		val body = Regex("<body\\b[^>]*>", RegexOption.IGNORE_CASE).find(html)
		return if (body != null) html.substring(0, body.range.last + 1) + spacer + html.substring(body.range.last + 1)
		else spacer + html
	}

	private fun collectText(node: Node, output: MutableList<TextNode>) {
		if (node is TextNode) {
			val tag = node.parent()?.normalName()
			if (tag !in setOf("script", "style", "code", "pre", "svg")) output += node
			return
		}
		node.childNodes().toList().forEach { collectText(it, output) }
	}
}
