package org.koitharu.kotatsu.novels

import org.jsoup.nodes.Element
import org.jsoup.nodes.Node
import org.jsoup.nodes.TextNode
import org.jsoup.select.NodeTraversor
import org.jsoup.select.NodeVisitor
import java.util.zip.ZipFile

internal data class EpubSearchHit(val chapter: Int, val matches: Int, val snippet: String)

/** Plain text of a chapter, split where the page shows a new block. */
internal object EpubText {

	private val hidden = setOf("script", "style", "noscript", "template", "head")

	/** Each piece of text appears once and in reading order, including repeated lines and nested quotes. */
	fun paragraphs(body: Element): List<String> {
		val result = ArrayList<String>()
		val current = StringBuilder()
		fun flush() {
			current.toString().replace(WHITESPACE, " ").trim().takeIf(String::isNotEmpty)?.let(result::add)
			current.setLength(0)
		}
		NodeTraversor.traverse(object : NodeVisitor {
			override fun head(node: Node, depth: Int) {
				when {
					node is TextNode -> if (!node.isHidden()) current.append(node.wholeText)
					node is Element && node.normalName() == "br" -> current.append(' ')
					node is Element && node.isBlock -> flush()
				}
			}

			override fun tail(node: Node, depth: Int) {
				if (node is Element && node.isBlock && node.normalName() != "br") flush() // jsoup counts br as a block
			}
		}, body)
		flush()
		return result
	}

	/** Finds [query] in every chapter. [isActive] lets a cancelled search stop between chapters. */
	fun search(
		archive: ZipFile,
		book: EpubBook,
		query: String,
		readChapter: (ZipFile, String) -> String,
		isActive: () -> Boolean = { true },
	): List<EpubSearchHit> {
		val needle = query.trim()
		if (needle.isEmpty()) return emptyList()
		val hits = ArrayList<EpubSearchHit>()
		for ((index, chapter) in book.chapters.withIndex()) {
			if (!isActive()) break
			val paragraphs = runCatching {
				paragraphs(org.jsoup.Jsoup.parse(readChapter(archive, chapter.path)).body())
			}.getOrDefault(emptyList())
			var matches = 0
			var snippet = ""
			for (paragraph in paragraphs) {
				var at = paragraph.indexOf(needle, ignoreCase = true)
				while (at >= 0) {
					if (matches++ == 0) snippet = snippet(paragraph, at, needle.length)
					at = paragraph.indexOf(needle, at + needle.length, ignoreCase = true)
				}
			}
			if (matches > 0) hits += EpubSearchHit(index, matches, snippet)
		}
		return hits
	}

	private fun snippet(text: String, at: Int, length: Int): String {
		val start = if (at <= SNIPPET_BEFORE) 0 else text.indexOf(' ', at - SNIPPET_BEFORE).takeIf { it in 0 until at }?.plus(1) ?: at
		val limit = at + length + SNIPPET_AFTER
		val end = if (limit >= text.length) text.length else text.lastIndexOf(' ', limit).takeIf { it >= at + length } ?: (at + length)
		return (if (start > 0) "…" else "") + text.substring(start, end) + if (end < text.length) "…" else ""
	}

	private fun TextNode.isHidden(): Boolean {
		var parent = parent()
		while (parent != null) {
			if (parent.normalName() in hidden) return true
			parent = parent.parent()
		}
		return false
	}

	private val WHITESPACE = Regex("\\s+")
	private const val SNIPPET_BEFORE = 40
	private const val SNIPPET_AFTER = 80
}
