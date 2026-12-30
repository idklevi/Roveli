package org.koitharu.kotatsu.novels

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/** Turns the bytes of a book's page into markup that an HTML parser understands. */
internal object EpubMarkup {

	private val declaredCharset = Regex("(?:encoding|charset)\\s*=\\s*[\"']?\\s*([A-Za-z0-9._:-]+)", RegexOption.IGNORE_CASE)
	private val voidElements = setOf(
		"area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
	)

	fun decode(bytes: ByteArray): String = expandEmptyElements(text(bytes))

	private fun text(bytes: ByteArray): String {
		fun at(index: Int) = bytes.getOrNull(index)?.toInt()?.and(0xFF) ?: -1
		return when {
			at(0) == 0xEF && at(1) == 0xBB && at(2) == 0xBF -> String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
			at(0) == 0xFF && at(1) == 0xFE -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
			at(0) == 0xFE && at(1) == 0xFF -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
			at(0) == '<'.code && at(1) == 0 -> String(bytes, Charsets.UTF_16LE)
			at(0) == 0 && at(1) == '<'.code -> String(bytes, Charsets.UTF_16BE)
			else -> try {
				Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
			} catch (_: CharacterCodingException) {
				val head = String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1)
				val declared = declaredCharset.find(head)?.groupValues?.get(1)
				// A page that claims UTF-8 and is not valid has a few damaged characters at most.
				String(bytes, declared?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: windows1252)
			}
		}
	}

	private val windows1252: Charset get() = runCatching { Charset.forName("windows-1252") }.getOrDefault(Charsets.ISO_8859_1)

	/**
	 * Books are XHTML, where `<title/>` is a complete element. HTML ignores the slash, so the rest of
	 * the page would become part of the title and disappear. Writes such elements as `<title></title>`.
	 */
	fun expandEmptyElements(html: String): String {
		if ("/>" !in html) return html
		val result = StringBuilder(html.length + 256)
		var copied = 0
		var at = html.indexOf('<')
		while (at >= 0) {
			val end = when {
				html.startsWith("<!--", at) -> html.indexOf("-->", at + 4).let { if (it < 0) it else it + 2 }
				html.startsWith("<![CDATA[", at) -> html.indexOf("]]>", at + 9).let { if (it < 0) it else it + 2 }
				else -> tagEnd(html, at)
			}
			if (end < 0) break
			if (html[end - 1] == '/' && at + 1 < html.length && html[at + 1].isLetter()) {
				var nameEnd = at + 1
				while (nameEnd < end - 1 && !html[nameEnd].isWhitespace() && html[nameEnd] != '/') nameEnd++
				val name = html.substring(at + 1, nameEnd)
				if (name.lowercase() !in voidElements) {
					result.append(html, copied, end - 1).append("></").append(name).append('>')
					copied = end + 1
				}
			}
			at = html.indexOf('<', end + 1)
		}
		return if (copied == 0) html else result.append(html, copied, html.length).toString()
	}

	/** Index of the `>` that closes the tag at [start], which may also occur inside a quoted attribute. */
	private fun tagEnd(html: String, start: Int): Int {
		var quote = '\u0000'
		for (index in start + 1 until html.length) {
			val char = html[index]
			when {
				quote != '\u0000' -> if (char == quote) quote = '\u0000'
				char == '>' -> return index
				(char == '"' || char == '\'') && html[index - 1].let { it == '=' || it.isWhitespace() } -> quote = char
			}
		}
		return -1
	}
}
