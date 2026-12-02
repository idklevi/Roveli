package org.koitharu.kotatsu.readingcompanion

import org.koitharu.kotatsu.R
import javax.xml.parsers.DocumentBuilderFactory
import java.io.File

internal object TestCompanionTemplates {
    private val arrays by lazy {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File("src/main/res/values/reading_companion_templates.xml"))
        val nodes = document.getElementsByTagName("string-array")
        (0 until nodes.length).associate { index ->
            val element = nodes.item(index) as org.w3c.dom.Element
            val items = element.getElementsByTagName("item")
            val id = R.array::class.java.getField(element.getAttribute("name")).getInt(null)
            id to (0 until items.length).map { items.item(it).textContent.replace("\\'", "'") }
        }
    }
    private fun resolve(id: Int): List<String> = arrays.getValue(id)
    fun tonesMissingAlternatives() = CompanionTemplates.tonesMissingAlternatives(::resolve)
    fun hasMultipleOptionsForEveryTone() = CompanionTemplates.hasMultipleOptionsForEveryTone(::resolve)
    fun render(kind: CompanionKind, tone: CompanionTone, explicit: Boolean, seed: Int,
        values: Map<String, String> = emptyMap(), recent: Set<String> = emptySet()): String =
        CompanionTemplates.render(kind, tone, explicit, seed, values, recent, ::resolve)
}
