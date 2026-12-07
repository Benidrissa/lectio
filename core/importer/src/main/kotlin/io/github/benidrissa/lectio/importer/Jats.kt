package io.github.benidrissa.lectio.importer

import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser

/**
 * Turns the full-text XML (JATS) that Europe PMC serves for open-access articles into a plain HTML article that the web-page reader
 * understands: title, abstract, then the sections with their headings and paragraphs. Pictures, tables and the reference list are left out.
 */
internal object Jats {
    private val noise = setOf("tex-math", "mml:math", "math", "disp-formula", "table-wrap", "graphic", "inline-graphic", "media")

    /** Null when the XML holds no body text. */
    fun toHtml(xml: String, abstractHeading: String): String? {
        val source = Jsoup.parse(xml, "", Parser.xmlParser())
        val body = source.getElementsByTag("body").firstOrNull() ?: return null
        val out = Document.createShell("")
        val page = out.body().appendElement("article")

        val title = source.getElementsByTag("article-title").firstOrNull()?.let { clean(it) }.orEmpty()
        if (title.isNotEmpty()) page.appendElement("h1").text(title)

        val summary = source.getElementsByTag("abstract").firstOrNull { it.attr("abstract-type").isEmpty() }
        if (summary != null) {
            val paragraphs = paragraphsOf(summary)
            if (paragraphs.isNotEmpty()) {
                page.appendElement("h2").text(abstractHeading)
                paragraphs.forEach { page.appendElement("p").text(it) }
            }
        }

        var words = 0
        fun walk(parent: Element, depth: Int) {
            for (child in parent.children()) {
                when (child.tagName()) {
                    "sec", "boxed-text" -> {
                        val heading = child.children().firstOrNull { it.tagName() == "title" }?.let { clean(it) }.orEmpty()
                        if (heading.isNotEmpty()) page.appendElement("h${(depth + 2).coerceAtMost(6)}").text(heading)
                        walk(child, depth + 1)
                    }
                    "p" -> {
                        val text = clean(child)
                        if (text.isNotEmpty()) {
                            page.appendElement("p").text(text)
                            words += text.split(' ').size
                        }
                    }
                    "list" ->
                        for (item in child.children()) {
                            val text = clean(item)
                            if (text.isNotEmpty()) {
                                page.appendElement("p").text("• $text")
                                words += text.split(' ').size
                            }
                        }
                    "fig" -> {
                        val caption = child.children().firstOrNull { it.tagName() == "caption" }?.let { clean(it) }.orEmpty()
                        if (caption.isNotEmpty()) page.appendElement("figure").appendElement("figcaption").text(caption)
                    }
                }
            }
        }
        walk(body, 0)
        return if (words < 50) null else out.outerHtml()
    }

    private fun paragraphsOf(element: Element): List<String> {
        val paragraphs = element.getElementsByTag("p").map { clean(it) }.filter { it.isNotEmpty() }
        if (paragraphs.isNotEmpty()) return paragraphs
        return listOf(clean(element)).filter { it.isNotEmpty() }
    }

    /** The text of an element without the bibliography calls ("[1]"), the formulas and the pictures that would garble it. */
    private fun clean(element: Element): String {
        val copy = element.clone()
        for (inner in copy.getAllElements().toList()) {
            val name = inner.tagName()
            if (inner !== copy && (name in noise || (name == "xref" && inner.attr("ref-type") == "bibr"))) inner.remove()
        }
        return copy.text().replace(Regex("\\s+"), " ").trim()
    }
}
