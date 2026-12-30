package org.koitharu.kotatsu.novels

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import org.xml.sax.InputSource
import java.net.URI
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

internal data class EpubChapter(val path: String, val title: String)
internal data class EpubSeries(val name: String, val volume: Double?)

internal data class EpubBook(
	val title: String,
	val author: String?,
	val chapters: List<EpubChapter>,
	val coverPath: String? = null,
	val series: EpubSeries? = null,
	val description: String? = null,
	val language: String? = null,
	val publisher: String? = null,
	val publicationDate: String? = null,
	val isbn: String? = null,
	val originalFormat: String = "EPUB",
)

internal object EpubParser {

	private data class Item(val path: String, val media: String, val properties: Set<String>)

	fun parse(zip: ZipFile): EpubBook = try {
		read(zip)
	} catch (e: StackOverflowError) {
		throw IllegalArgumentException("The EPUB is nested too deeply", e)
	}

	private fun read(zip: ZipFile): EpubBook {
		val container = xml(zip, "META-INF/container.xml")
		val packagePath = container.descendants("rootfile").first().getAttribute("full-path")
		val opf = xml(zip, packagePath)
		val manifest = opf.children("manifest").single().children("item").mapNotNull { entry ->
			val path = resolve(packagePath, entry.getAttribute("href")) ?: return@mapNotNull null
			entry.getAttribute("id") to Item(
				path,
				entry.getAttribute("media-type"),
				entry.getAttribute("properties").split(Regex("\\s+")).toSet(),
			)
		}.toMap()
		val spine = opf.children("spine").single()
		val metadata = opf.children("metadata").single()
		val cover = metadata.children("meta").firstOrNull { it.getAttribute("name") == "cover" }
			?.getAttribute("content")
		val guide = opf.children("guide").flatMap { it.children("reference") }
		val coverDocument = manifest[cover]?.path ?: guide.firstOrNull { it.getAttribute("type") == "cover" }
			?.let { resolve(packagePath, it.getAttribute("href")) }
		val imageItems = manifest.values.filter { it.media.startsWith("image/") }
		val coverImage = imageItems.firstOrNull { "cover-image" in it.properties }?.path
			?: imageItems.firstOrNull { it.path == coverDocument }?.path
			?: coverDocument?.let { document ->
				optionalXml(zip, document)?.let { markup ->
					(markup.descendants("img").map { it.getAttribute("src") } +
						markup.descendants("image").map {
							it.getAttribute("href").ifBlank { it.getAttributeNS("http://www.w3.org/1999/xlink", "href") }
						}).firstNotNullOfOrNull { href ->
						resolve(document, href)?.takeIf { path -> imageItems.any { it.path == path } }
					}
				}
			}
		val labels = mutableMapOf<String, String>()
		val excluded = mutableSetOf<String>()
		val frontMatter = setOf("cover", "title-page", "titlepage", "copyright-page", "toc")
		fun exclude(base: String, href: String) {
			if ('#' !in href) resolve(base, href)?.let(excluded::add)
		}
		for (nav in manifest.values.filter { "nav" in it.properties }) {
			val sections = optionalXml(zip, nav.path)?.descendants("nav").orEmpty()
			val toc = sections.firstOrNull { "toc" in it.epubTypes() }
			toc?.descendants("a")?.forEach { link ->
				val title = link.textContent.cleanTitle()
				if (title.isNotEmpty()) resolve(nav.path, link.getAttribute("href"))?.let { labels.putIfAbsent(it, title) }
			}
			sections.filter { "landmarks" in it.epubTypes() }.forEach { landmarks ->
				landmarks.descendants("a").filter { it.epubTypes().any(frontMatter::contains) }.forEach {
					exclude(nav.path, it.getAttribute("href"))
				}
			}
		}
		for (reference in guide) {
			if (reference.getAttribute("type") in frontMatter) exclude(packagePath, reference.getAttribute("href"))
		}
		val ncx = manifest[spine.getAttribute("toc")] ?: manifest.values.firstOrNull { it.media == "application/x-dtbncx+xml" }
		ncx?.let { item ->
			optionalXml(zip, item.path)?.descendants("navPoint")?.forEach { point ->
				val src = point.children("content").firstOrNull()?.getAttribute("src").orEmpty()
				val title = point.children("navLabel").firstOrNull()?.textContent.orEmpty().cleanTitle()
				if (title.isNotEmpty()) resolve(item.path, src)?.let { labels.putIfAbsent(it, title) }
			}
		}
		val chapters = spine.children("itemref")
			.filterNot { it.getAttribute("linear") == "no" || it.getAttribute("idref") == cover }
			.mapNotNull { manifest[it.getAttribute("idref")] }
			.filter { it.media in setOf("application/xhtml+xml", "text/html") }
			.filterNot { "nav" in it.properties || "cover" in it.properties || it.path in excluded }
			.distinctBy { it.path }
			.filter { zip.getEntry(it.path)?.isDirectory == false }
			.mapIndexed { index, item ->
				val label = labels[item.path] ?: optionalXml(zip, item.path)?.let { document ->
					listOf("title", "h1", "h2").firstNotNullOfOrNull { tag ->
						document.descendants(tag).firstOrNull()?.textContent?.cleanTitle()?.takeIf(String::isNotEmpty)
					}
				}
				EpubChapter(item.path, label ?: "Chapter ${index + 1}")
			}
		require(chapters.isNotEmpty()) { "No readable documents in the EPUB spine" }
		return EpubBook(
			metadata.children("title").firstOrNull()?.textContent.orEmpty().cleanTitle(),
			metadata.children("creator").firstOrNull()?.textContent?.cleanTitle(),
			chapters,
			coverImage,
			seriesMetadata(metadata),
			metadata.children("description").firstOrNull()?.textContent?.cleanTitle(),
			metadata.children("language").firstOrNull()?.textContent?.cleanTitle(),
			metadata.children("publisher").firstOrNull()?.textContent?.cleanTitle(),
			metadata.children("date").firstOrNull()?.textContent?.cleanTitle(),
			metadata.children("identifier").firstOrNull()?.textContent?.cleanTitle()?.takeIf { it.contains("isbn", true) || it.matches(Regex("97[89][0-9Xx-]{10,}")) },
		)
	}

	fun readableWordCount(zip: ZipFile, path: String): Long {
		val entry = zip.getEntry(path) ?: return 0L
		if (entry.isDirectory || entry.size !in 1..MAX_DOCUMENT) return 0L
		val bytes = zip.getInputStream(entry).use { input ->
			java.io.ByteArrayOutputStream().use { output ->
				input.copyBounded(output, MAX_DOCUMENT)
				output.toByteArray()
			}
		}
		val document = Jsoup.parse(EpubMarkup.decode(bytes))
		document.select("head,script,style,noscript,nav,svg,math,[hidden],[aria-hidden=true],[role=doc-pagebreak]").remove()
		document.getAllElements().filter { element ->
			element.attributes().any { attribute -> attribute.key.endsWith(":type", ignoreCase = true) && attribute.value.split(Regex("\\s+")).any { it.equals("pagebreak", true) } }
		}.forEach { it.remove() }
		val text = document.body()?.text().orEmpty()
		return READABLE_WORD.findAll(text).count().toLong()
	}

	private fun seriesMetadata(metadata: Element): EpubSeries? {
		val tags = metadata.children("meta")
		fun volume(text: String) = text.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
		for (collection in tags.filter { it.getAttribute("property") == "belongs-to-collection" }) {
			val id = collection.getAttribute("id").takeIf(String::isNotBlank) ?: continue
			val refinements = tags.filter { it.getAttribute("refines") == "#$id" }
				.associate { it.getAttribute("property") to it.textContent.cleanTitle() }
			val name = collection.textContent.cleanTitle()
			if (name.isNotEmpty() && refinements["collection-type"].equals("series", ignoreCase = true)) {
				return EpubSeries(name, refinements["group-position"]?.let(::volume))
			}
		}
		val legacy = tags.associate { it.getAttribute("name") to it.getAttribute("content") }
		val name = legacy["calibre:series"]?.cleanTitle()?.takeIf(String::isNotEmpty) ?: return null
		return EpubSeries(name, legacy["calibre:series_index"]?.let(::volume))
	}

	internal fun resolve(base: String, href: String): String? {
		if (href.isBlank() || href.startsWith('#')) return null
		return runCatching {
			val target = URI(href.replace(" ", "%20"))
			if (target.isAbsolute || target.rawAuthority != null || target.path.startsWith('/')) return null
			val parts = ArrayDeque<String>()
			for (part in (base.substringBeforeLast('/', "") + "/" + target.path).split('/')) {
				when (part) {
					"", "." -> Unit
					".." -> if (parts.removeLastOrNull() == null) return null
					else -> parts.addLast(part)
				}
			}
			parts.joinToString("/").takeIf { it.isNotEmpty() && '\\' !in it && '\u0000' !in it }
		}.getOrNull()
	}

	private fun xml(zip: ZipFile, path: String): Element {
		val entry = requireNotNull(zip.getEntry(path)) { "Missing EPUB document: $path" }
		require(entry.size in 1..MAX_DOCUMENT)
		val factory = DocumentBuilderFactory.newInstance().apply {
			isNamespaceAware = true
			isExpandEntityReferences = false
			for (feature in listOf(
				"http://xml.org/sax/features/external-general-entities",
				"http://xml.org/sax/features/external-parameter-entities",
				"http://apache.org/xml/features/nonvalidating/load-external-dtd",
			)) runCatching { setFeature(feature, false) }
		}
		return zip.getInputStream(entry).use { input ->
			val bytes = java.io.ByteArrayOutputStream().use { output ->
				input.copyBounded(output, MAX_DOCUMENT)
				output.toByteArray()
			}
			require(!bytes.toString(Charsets.ISO_8859_1).replace("\u0000", "").contains("<!ENTITY", ignoreCase = true))
			factory.newDocumentBuilder().apply {
				setEntityResolver { _, _ -> InputSource(ByteArrayInputStream(byteArrayOf())) }
			}.parse(ByteArrayInputStream(bytes)).documentElement
		}
	}

	private fun optionalXml(zip: ZipFile, path: String) = runCatching { xml(zip, path) }.getOrNull()

	private fun Element.epubTypes() =
		getAttributeNS("http://www.idpf.org/2007/ops", "type").split(Regex("\\s+"))

	private fun Element.children(name: String): List<Element> = buildList {
		var child: Node? = firstChild
		while (child != null) {
			if (child is Element && child.localName == name) add(child)
			child = child.nextSibling
		}
	}

	private fun Element.descendants(name: String): List<Element> {
		// Android's getElementsByTagNameNS() is recursive and overflows the stack on deeply nested pages.
		val result = ArrayList<Element>()
		var node: Node? = firstChild
		while (node != null) {
			if (node is Element && node.localName == name) result += node
			var next = node.firstChild
			while (next == null && node != null && node !== this) {
				next = node.nextSibling
				if (next == null) node = node.parentNode
			}
			node = next
		}
		return result
	}

	private fun String.cleanTitle() = trim().replace(Regex("\\s+"), " ")

	private const val MAX_DOCUMENT = 8L * 1024 * 1024
	private val READABLE_WORD = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}\\p{N}]+)*")
}

internal fun InputStream.copyBounded(output: OutputStream, limit: Long) {
	val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
	var total = 0L
	while (true) {
		val count = read(buffer)
		if (count < 0) break
		total += count
		require(total <= limit) { "EPUB exceeds the supported size limit" }
		output.write(buffer, 0, count)
	}
}
