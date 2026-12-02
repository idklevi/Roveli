package org.koitharu.kotatsu.novels

import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.net.URI
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal object LnReaderBackup {

	data class Chapter(val id: Long, val name: String, val position: Int, val progress: Float, val bookmark: Boolean,
		val readTime: String, val timeSpent: Long)
	data class Book(val id: Long, val title: String, val author: String, val chapters: List<Chapter>)

	fun localBook(json: JSONObject): Book? {
		if (json.optString("pluginId") != "local") return null
		val id = json.getLong("id")
		val chapters = json.getJSONArray("chapters")
		val ordered = List(chapters.length()) { index ->
			val chapter = chapters.getJSONObject(index)
			Chapter(
				chapter.getLong("id"), chapter.getString("name"), chapter.optInt("position", index),
				(chapter.optDouble("progress", 0.0) / 100).toFloat().takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f,
				chapter.optBoolean("bookmark"), chapter.optString("readTime").takeUnless { it == "null" }.orEmpty(),
				chapter.optLong("timeSpent").coerceAtLeast(0),
			)
		}.sortedBy(Chapter::position)
		if (ordered.isEmpty() || ordered.any { it.id < 0 } || ordered.map(Chapter::id).distinct().size != ordered.size) return null
		return Book(id, json.getString("name"), json.optString("author"), ordered)
	}

	fun writeEpub(files: ZipFile, book: Book, output: File) {
		val root = "local/${book.id}/"
		val reserved = book.chapters.map { "chapter-${it.id}.xhtml" }.toSet() + setOf("package.opf", "toc.ncx")
		val shared = files.entries().asSequence().filter { entry ->
			!entry.isDirectory && entry.name.startsWith(root) && entry.name.removePrefix(root).let {
				'/' !in it && '\\' !in it && it !in setOf("", ".", "..") && it !in reserved && mediaType(it) != null
			}
		}.sortedBy(ZipEntry::getName).toList()
		val chapters = book.chapters
		ZipOutputStream(output.outputStream().buffered()).use { zip ->
			fun write(name: String, bytes: ByteArray, stored: Boolean = false) {
				val entry = ZipEntry(name).apply {
					time = 0L
					if (stored) {
						method = ZipEntry.STORED
						size = bytes.size.toLong()
						crc = CRC32().apply { update(bytes) }.value
					}
				}
				zip.putNextEntry(entry)
				zip.write(bytes)
				zip.closeEntry()
			}
			write("mimetype", "application/epub+zip".toByteArray(), stored = true)
			write("META-INF/container.xml", """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
				<rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
				</container>""".toByteArray())
			val manifest = chapters.joinToString("") { """<item id="ch${it.id}" href="chapter-${it.id}.xhtml" media-type="application/xhtml+xml"/>""" }
			val resources = shared.mapIndexed { index, entry ->
				val name = entry.name.removePrefix(root)
				val href = URI(null, null, name, null).toASCIIString().xml().replace("\"", "&quot;")
				"""<item id="resource$index" href="$href" media-type="${mediaType(name)}"/>"""
			}.joinToString("")
			val spine = chapters.joinToString("") { """<itemref idref="ch${it.id}"/>""" }
			write("OEBPS/package.opf", """<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="id">
				<metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">lnreader-local-${book.id}</dc:identifier>
				<dc:title>${book.title.xml()}</dc:title><dc:creator>${book.author.xml()}</dc:creator><dc:language>und</dc:language></metadata>
				<manifest>$manifest$resources<item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest>
				<spine toc="ncx">$spine</spine></package>""".toByteArray())
			val nav = chapters.mapIndexed { index, it ->
				"""<navPoint id="ch${it.id}" playOrder="${index + 1}"><navLabel><text>${it.name.xml()}</text></navLabel><content src="chapter-${it.id}.xhtml"/></navPoint>"""
			}.joinToString("")
			write("OEBPS/toc.ncx", """<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
				<head><meta name="dtb:uid" content="lnreader-local-${book.id}"/></head>
				<docTitle><text>${book.title.xml()}</text></docTitle><navMap>$nav</navMap></ncx>""".toByteArray())
			var total = 0L
			for (entry in shared) {
				val name = entry.name.removePrefix(root)
				val bytes = files.read(entry, 48L * 1024 * 1024)
				total += bytes.size
				require(total <= 512L * 1024 * 1024)
				write("OEBPS/$name", bytes)
			}
			for (chapter in chapters) {
				val entry = requireNotNull(files.getEntry("$root${chapter.id}/index.html"))
				val content = files.read(entry, 8L * 1024 * 1024).toString(Charsets.UTF_8)
				total += content.length
				require(total <= 512L * 1024 * 1024)
				val relative = Regex("""((?:src|href)\s*=\s*["'])file://[^"']*/([^/"']+)(["'])""", RegexOption.IGNORE_CASE)
					.replace(content) { it.groupValues[1] + it.groupValues[2] + it.groupValues[3] }
				val normalized = Jsoup.parse(relative).apply {
					select("script, iframe, object, embed").remove()
					select("html").attr("xmlns", "http://www.w3.org/1999/xhtml")
					outputSettings().syntax(Document.OutputSettings.Syntax.xml)
				}
				write("OEBPS/chapter-${chapter.id}.xhtml", normalized.outerHtml().toByteArray())
			}
		}
	}

	fun ZipFile.read(entry: ZipEntry, limit: Long): ByteArray = getInputStream(entry).use { input ->
		ByteArrayOutputStream().use { output ->
			input.copyBounded(output, limit)
			output.toByteArray()
		}
	}

	private fun mediaType(name: String): String? = when (name.substringAfterLast('.').lowercase()) {
		"png" -> "image/png"
		"jpeg", "jpg" -> "image/jpeg"
		"svg" -> "image/svg+xml"
		"gif" -> "image/gif"
		"webp" -> "image/webp"
		"css" -> "text/css"
		"ttf" -> "font/ttf"
		"otf" -> "font/otf"
		"woff" -> "font/woff"
		"woff2" -> "font/woff2"
		else -> null
	}

	private fun String.xml() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
