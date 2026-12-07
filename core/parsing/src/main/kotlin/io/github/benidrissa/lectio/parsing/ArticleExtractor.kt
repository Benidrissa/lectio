package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.text.Lang
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URISyntaxException
import java.util.IdentityHashMap

/**
 * A Readability-style extraction of the article in a web page: the main content is picked (semantic markup first, else the block
 * of text with the most paragraphs and the fewest links), the clutter around and inside it is removed, and what is left is
 * walked into blocks.
 */
internal object ArticleExtractor {
    private val removeSelector =
        listOf(
            "script", "style", "noscript", "template", "iframe", "object", "embed", "applet", "canvas", "audio", "video", "source", "track", "link",
            "meta", "base", "input", "select", "option", "textarea", "button", "nav", "footer", "aside", "dialog", "menu", "svg", "head",
            "[hidden]", "[aria-hidden=true]", "[role=navigation]", "[role=banner]", "[role=contentinfo]", "[role=complementary]", "[role=search]",
            "[role=dialog]", "[role=alertdialog]", "[role=menu]", "[role=menubar]", "[role=toolbar]", "[role=tablist]",
            "[style*=display:none]", "[style*=\"display: none\"]", "[style*=visibility:hidden]", "[style*=\"visibility: hidden\"]",
        ).joinToString(", ")

    // Readability's lists, kept close to the original: what is unlikely to be the article, and what saves an element from that verdict.
    private val unlikely =
        Regex(
            "-ad-|ai2html|banner|breadcrumbs|combx|comment|community|cover-wrap|disqus|extra|footer|gdpr|header|legends|menu|related|remark|replies|rss|" +
                "shoutbox|sidebar|skyscraper|social|sponsor|supplemental|ad-break|agegate|pagination|pager|popup|yom-remote|cookie|newsletter|promo|modal",
            RegexOption.IGNORE_CASE,
        )
    private val maybeContent = Regex("and|article|body|column|content|main|shadow|post|entry|story|text", RegexOption.IGNORE_CASE)

    private val noiseTokens =
        Regex(
            "(?<![a-z0-9])(share|sharing|sharedaddy|social|follow|newsletter|subscribe|subscription|signup|sign-up|related|recommended|recommend|trending|" +
                "promo|promotion|advert|advertisement|ad|ads|sponsor|sponsored|outbrain|taboola|cookie|cookies|consent|gdpr|breadcrumb|breadcrumbs|byline|" +
                "dateline|authorbox|author-box|post-meta|entry-meta|article-meta|tags|tag-list|print|comments|comment-list|reply|pagination|pager|" +
                "skip-link|toolbar|read-more|readmore|paywall|donate|cta)(?![a-z0-9])",
            RegexOption.IGNORE_CASE,
        )

    // Page furniture of encyclopedias and journals that is removed whatever its size.
    private val furnitureTokens =
        Regex(
            "(?<![a-z0-9])(mw-editsection|editsection|edit-section|noprint|navbox|navbox-inner|catlinks|printfooter|mw-jump-link|hatnote|ambox|sistersitebox|" +
                "toc|toctitle|infobox|infobox_v2|vertical-navbox|mw-cite-backlink|reference-text-backlink|metadata|dablink|navigation-not-searchable)(?![a-z0-9])",
            RegexOption.IGNORE_CASE,
        )

    private val semanticSelectors =
        listOf(
            "article", "[itemprop=articleBody]", "main", "[role=main]", "#article-body", ".article-body", ".article__body", ".article-content",
            ".entry-content", ".post-content", ".post-body", ".story-body", ".story-content", ".content-body", "#content", "#main-content", "#main",
            ".main-content", "#article", ".post", ".blog-post", ".markdown-body", ".prose", ".content",
        )

    private val junkBlock =
        Regex(
            "^(advertisement|advertising|publicit[eé]|sponsored( content)?|contenu sponsoris[eé]|continue reading|lire la suite|read more|en savoir plus|" +
                "share|partager|tweet|print|imprimer|share this( article| story| page)?|partager cet article|copy link|copier le lien|skip to (main )?content|" +
                "aller au contenu|accept( all)?( cookies)?|tout accepter|refuser( tout)?|facebook|twitter|linkedin|whatsapp|email|e-mail|pinterest|reddit|" +
                "cet article est r[eé]serv[eé] aux abonn[eé]s.*|subscribe to (continue|read).*|this article is for subscribers.*|" +
                "[àa] lire aussi|lire aussi|voir aussi|see also|you may also like|vous aimerez aussi|newsletter|abonnez-vous|s'abonner|inscrivez-vous|sign up|" +
                "follow us|suivez-nous|leave a (comment|reply)|laisser un commentaire|poster un commentaire)\\s*[:.>»›…]*$",
            RegexOption.IGNORE_CASE,
        )
    private val junkHeading =
        Regex(
            "^(related( articles| stories| posts| topics| content| reading)?|articles? (li[eé]s?|similaires|associ[eé]s?)|sur le m[eê]me sujet|[àa] lire aussi|" +
                "lire aussi|voir aussi|see also|you may also like|vous aimerez aussi|recommended( for you| reading)?|recommand[eé]s? pour vous|most (read|popular)|" +
                "les plus (lus|partag[eé]s)|newsletter|share( this)?|partager|suivez-nous|follow us|commentaires?|comments?|[a-z]* ?comments?|" +
                "leave a (comment|reply)|laisser un commentaire|more (from|stories|articles)|dans la m[eê]me rubrique|[àa] d[eé]couvrir|[àa] voir aussi|" +
                "partenaires|nos partenaires|publicit[eé]|advertisement|similar content( being viewed by others)?|this article is cited by|rights and permissions|" +
                "about this article|cite this article|reprints and permissions|author information|ethics declarations|additional information|supplementary information|" +
                "article metrics|metrics( details)?|share this article|sur le m[eê]me th[eè]me|articles? recommand[eé]s?)\\s*[:.>»›…]*$",
            RegexOption.IGNORE_CASE,
        )

    private val blockTags = setOf("p", "div", "section", "article", "ul", "ol", "li", "table", "blockquote", "pre", "h1", "h2", "h3", "h4", "h5", "h6", "figure", "form")

    fun parse(html: String, baseUrl: String?): ParsedDocument {
        val doc = Jsoup.parse(html, baseUrl.orEmpty())
        val meta = PageMeta(doc)
        val resolver = UrlResolver(doc.baseUri().ifEmpty { baseUrl.orEmpty() })

        val language = pageLanguage(doc, meta)
        val author = pageAuthor(doc, meta)
        val site = meta.first("og:site_name", "application-name")
        // What the page says about itself is read before the clutter (head included) is cut away.
        val htmlTitle = TextUtil.collapse(doc.title())
        val structuredBody = structuredArticleBody(doc)
        val firstHeading = doc.selectFirst("h1")?.text()?.let { TextUtil.collapse(it) }.orEmpty()

        removeClutter(doc)
        val roots = chooseContent(doc)
        for (root in roots) cleanContent(root)

        val walker = BlockWalker(
            WalkOptions(
                imageFor = { el -> imageUrl(el, resolver) },
                linkFor = { href -> resolver.absolute(href)?.takeIf { it.startsWith("http") || it.startsWith("mailto:") } },
            ),
        )
        for (root in roots) walker.walkElement(root)
        var blocks = filterBlocks(walker.blocks)
        // A page that builds its text with scripts often still carries the article in its structured data.
        if (structuredBody != null && blocks.sumOf { if (it.kind == BlockKind.PARAGRAPH) TextUtil.wordCount(it.text) else 0 } < 120 &&
            TextUtil.wordCount(structuredBody) > 150
        ) {
            blocks = structuredBody.split(Regex("\\n\\s*\\n|\\r?\\n")).map { TextUtil.collapse(it) }.filter { it.isNotEmpty() }.map { RawBlock(BlockKind.PARAGRAPH, it) }
        }

        val title = pageTitle(meta, blocks, site, resolver.hostLabel(), firstHeading, htmlTitle)
        val abstract = abstractOf(meta)
        val bodyWords = blocks.filter { it.kind == BlockKind.PARAGRAPH || it.kind == BlockKind.LIST_ITEM || it.kind == BlockKind.QUOTE }.sumOf { TextUtil.wordCount(it.text) }
        val abstractWords = abstract?.let { TextUtil.wordCount(it) } ?: 0
        val warnings = HashSet<ImportWarning>()

        if (meta.isScholarly() && abstract != null && abstractWords >= 25 && bodyWords < maxOf(300, abstractWords * 5 / 2)) {
            blocks = listOf(RawBlock(BlockKind.HEADING, "Résumé", level = 1), RawBlock(BlockKind.PARAGRAPH, abstract))
            warnings.add(ImportWarning.ABSTRACT_ONLY)
        } else {
            // A title alone is not a document: without any text under it the page is empty.
            if (blocks.none { it.kind != BlockKind.IMAGE && it.kind != BlockKind.HEADING && it.text.isNotBlank() }) {
                TextUtil.fail(ImportError.EMPTY_DOCUMENT, "La page ne contient pas de texte à lire")
            }
            blocks = withTitle(blocks, title)
        }
        val detected = language ?: Lang.detect(blocks.filter { it.kind == BlockKind.PARAGRAPH }.joinToString(" ") { it.text }.take(20_000)).takeIf { it != "und" }
        return ParsedDocument(
            title = title,
            author = author,
            language = detected,
            format = DocFormat.WEB,
            blocks = blocks,
            cover = null,
            pageCount = null,
            warnings = warnings,
        )
    }

    // --- the page's own description of itself ---

    private fun pageLanguage(doc: Document, meta: PageMeta): String? {
        val declared = doc.selectFirst("html")?.attr("lang").orEmpty()
        return TextUtil.normalizeLanguage(declared)
            ?: TextUtil.normalizeLanguage(doc.selectFirst("html")?.attr("xml:lang"))
            ?: TextUtil.normalizeLanguage(meta.first("content-language", "citation_language", "dc.language", "dcterms.language", "og:locale", "language"))
    }

    private fun pageAuthor(doc: Document, meta: PageMeta): String? {
        val scholarly = meta.all("citation_author").map { TextUtil.collapse(it) }.filter { it.isNotEmpty() }
        val candidates = ArrayList<String>()
        meta.first("author")?.let { candidates.add(it) }
        meta.first("article:author")?.let { candidates.add(it) }
        if (scholarly.isNotEmpty()) candidates.add(scholarly.joinToString(if (scholarly.any { it.contains(',') }) "; " else ", "))
        meta.first("dc.creator", "dcterms.creator", "sailthru.author", "parsely-author")?.let { candidates.add(it) }
        doc.selectFirst("[rel=author], [itemprop=author]")?.text()?.let { candidates.add(it) }
        for (raw in candidates) {
            val value = TextUtil.collapse(raw).replace(Regex("^(by|par|de)\\s+", RegexOption.IGNORE_CASE), "")
            if (value.isEmpty() || value.length > 160 || value.startsWith("http", ignoreCase = true)) continue
            return value
        }
        return null
    }

    private fun pageTitle(meta: PageMeta, blocks: List<RawBlock>, site: String?, hostLabel: String?, firstHeading: String, htmlTitle: String): String? {
        val sites = listOfNotNull(site, hostLabel).map { TextUtil.fold(it) }.filter { it.length >= 3 }
        meta.first("og:title", "twitter:title")?.let { TextUtil.collapse(it) }?.takeIf { it.isNotEmpty() }?.let { return stripSite(it, sites, false) }
        meta.first("citation_title", "dc.title", "dcterms.title")?.let { TextUtil.collapse(it) }?.takeIf { it.isNotEmpty() }?.let { return it }
        blocks.firstOrNull { it.kind == BlockKind.HEADING && it.level == 1 }?.text?.takeIf { it.length in 3..300 }?.let { return it }
        firstHeading.takeIf { it.length in 3..300 }?.let { return it }
        if (htmlTitle.isEmpty()) return null
        return stripSite(htmlTitle, sites, true)
    }

    /** "Title | Site" becomes "Title". [guess] allows keeping the longest part when the site name is not known. */
    private fun stripSite(title: String, sites: List<String>, guess: Boolean): String {
        val parts = title.split(Regex("""\s+[|\-–—·•»«]\s+|\s+::\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size < 2) return title
        val kept = parts.filter { part -> val f = TextUtil.fold(part); sites.none { it == f || (f.length <= it.length + 6 && f.contains(it)) } }
        if (kept.isNotEmpty() && kept.size < parts.size) return kept.maxByOrNull { it.length } ?: title
        if (!guess) return title
        val longest = parts.maxByOrNull { it.length } ?: return title
        val others = parts.filter { it !== longest }
        return if (longest.length >= 15 && others.all { it.length <= 40 && it.length * 2 <= longest.length }) longest else title
    }

    private fun abstractOf(meta: PageMeta): String? {
        val raw = meta.first("citation_abstract", "dc.description", "dcterms.abstract", "dcterms.description", "og:description", "description", "twitter:description")
            ?: return null
        val text = TextUtil.collapse(Jsoup.parse(raw).text())
            .replace(Regex("^(abstract|résumé|resume|summary)\\s*[:.\\-–—]*\\s*", RegexOption.IGNORE_CASE), "")
        return text.takeIf { it.length >= 40 }
    }

    // --- structured data ---

    private val json = Json { isLenient = true }

    /** The `articleBody` of a schema.org Article in a `application/ld+json` script, the longest one, or null. */
    private fun structuredArticleBody(doc: Document): String? {
        var best: String? = null
        for (script in doc.select("script[type=application/ld+json]")) {
            val data = script.data()
            if (data.length < 400 || !data.contains("articleBody")) continue
            val root = try {
                json.parseToJsonElement(data)
            } catch (e: Exception) {
                continue
            }
            val found = findBody(root, 0)
            if (found != null && (best == null || found.length > best.length)) best = found
        }
        return best
    }

    private fun findBody(element: JsonElement, depth: Int): String? {
        if (depth > 8) return null
        var best: String? = null
        fun consider(candidate: String?) {
            if (candidate != null && candidate.length > (best?.length ?: -1)) best = candidate
        }
        when (element) {
            is JsonObject -> {
                val body = element["articleBody"]
                if (body is JsonPrimitive && body.isString && body.content.length > 400) consider(body.content)
                for ((_, value) in element) consider(findBody(value, depth + 1))
            }
            is JsonArray -> for (value in element) consider(findBody(value, depth + 1))
            else -> Unit
        }
        return best
    }

    // --- picking the article ---

    private fun removeClutter(doc: Document) {
        doc.select(removeSelector).remove()
        for (header in doc.select("header").toList()) {
            if (header.parents().none { it.normalName() == "article" || it.normalName() == "main" }) header.remove()
        }
        val body = doc.body()
        for (el in body.allElements.toList()) {
            if (el === body || el.root() !== doc) continue
            val tag = el.normalName()
            if (tag == "article" || tag == "main" || tag == "a" || tag == "html" || tag == "body" || tag == "table" || tag == "code" || tag == "pre") continue
            val signature = el.className() + " " + el.id()
            if (signature.isBlank()) continue
            if (unlikely.containsMatchIn(signature) && !maybeContent.containsMatchIn(signature)) {
                if (el.parents().none { it.normalName() == "table" || it.normalName() == "code" }) el.remove()
            }
        }
    }

    private fun textLength(el: Element): Int = el.text().length

    private fun linkDensity(el: Element): Double {
        val total = textLength(el)
        if (total == 0) return 0.0
        val links = el.select("a").sumOf { it.text().length }
        return links.toDouble() / total
    }

    private fun chooseContent(doc: Document): List<Element> {
        val body = doc.body()
        val semantic = findSemantic(body)
        val scored = scoredRoots(body)
        val scoredTop = scored?.first
        if (semantic != null) {
            val semanticLength = textLength(semantic)
            if (scoredTop == null) return listOf(semantic)
            val related = semantic === scoredTop || scoredTop.parents().any { it === semantic } || semantic.parents().any { it === scoredTop }
            if (related || semanticLength * 10 >= textLength(scoredTop) * 4) return listOf(semantic)
        }
        return scored?.second ?: listOf(body)
    }

    private fun findSemantic(body: Element): Element? {
        for (selector in semanticSelectors) {
            val found = body.select(selector).filter { it !== body }
            if (found.isEmpty()) continue
            val ranked = found.map { it to textLength(it) }.sortedByDescending { it.second }
            val best = ranked.first()
            val minimum = if (selector == "article" || selector == "main" || selector == "[role=main]" || selector.contains("articleBody")) 140 else 220
            if (best.second < minimum) continue
            // Several articles of similar size: a listing of teasers, not one article.
            if (selector == "article" && ranked.size >= 3 && ranked[1].second * 10 >= best.second * 6) continue
            return best.first
        }
        return null
    }

    private fun scoredRoots(body: Element): Pair<Element, List<Element>>? {
        val scores = IdentityHashMap<Element, Double>()

        fun ensure(el: Element): Double {
            val existing = scores[el]
            if (existing != null) return existing
            val initial =
                when (el.normalName()) {
                    "div" -> 5.0
                    "pre", "td", "blockquote" -> 3.0
                    "address", "ol", "ul", "dl", "dd", "dt", "li", "form" -> -3.0
                    "h1", "h2", "h3", "h4", "h5", "h6", "th" -> -5.0
                    else -> 0.0
                }
            scores[el] = initial
            return initial
        }

        for (p in body.select("p, pre, td, blockquote, div, section, li")) {
            val tag = p.normalName()
            if ((tag == "div" || tag == "section" || tag == "li") && p.children().any { it.normalName() in blockTags }) continue
            val text = TextUtil.collapse(p.text())
            if (text.length < 25) continue
            val parent = p.parent() ?: continue
            val score = 1.0 + text.count { it == ',' || it == '，' } + minOf(text.length / 100, 3)
            var level = 0
            var ancestor: Element? = parent
            while (ancestor != null && level < 3 && ancestor.normalName() != "body" && ancestor.normalName() != "html") {
                val divider = if (level == 0) 1.0 else if (level == 1) 2.0 else level * 3.0
                scores[ancestor] = ensure(ancestor) + score / divider
                ancestor = ancestor.parent()
                level++
            }
        }
        if (scores.isEmpty()) return null
        var top: Element? = null
        var topScore = Double.NEGATIVE_INFINITY
        for ((el, raw) in scores) {
            val adjusted = raw * (1.0 - linkDensity(el))
            scores[el] = adjusted
            if (adjusted > topScore) {
                topScore = adjusted
                top = el
            }
        }
        val winner = top ?: return null
        val parent = winner.parent() ?: return winner to listOf(winner)
        val threshold = maxOf(10.0, topScore * 0.2)
        val roots =
            parent.children().filter { sibling ->
                sibling === winner ||
                    (scores[sibling] ?: Double.NEGATIVE_INFINITY) >= threshold ||
                    (sibling.normalName() == "p" && textLength(sibling) >= 80 && linkDensity(sibling) < 0.25)
            }
        return winner to roots
    }

    // --- cleaning what was picked ---

    private fun cleanContent(root: Element) {
        root.select("form, button, input, select, textarea, iframe, [role=form]").filter { it !== root }.forEach { it.remove() }
        root.select("a[href*=action=edit], a[href*=veaction=edit]").forEach { it.remove() }
        for (el in root.allElements.toList()) {
            if (el === root || el.root() !== root.root()) continue
            val signature = (el.className() + " " + el.id()).lowercase()
            if (signature.isBlank()) continue
            if (furnitureTokens.containsMatchIn(signature) && el.normalName() != "article" && el.normalName() != "main" && el.normalName() != "body") {
                el.remove()
                continue
            }
            if (!noiseTokens.containsMatchIn(signature)) continue
            val tag = el.normalName()
            if (tag == "article" || tag == "main" || tag == "p" && textLength(el) > 400) continue
            if (textLength(el) < 600) el.remove()
        }
        for (el in root.select("ul, ol, table, div, section").toList()) {
            if (el === root || el.root() !== root.root()) continue
            val length = textLength(el)
            if (length == 0) continue
            val density = linkDensity(el)
            val tag = el.normalName()
            val items = if (tag == "ul" || tag == "ol") el.children().size else 0
            if ((tag == "ul" || tag == "ol") && items >= 3 && density > 0.7) el.remove()
            else if (tag == "table" && density > 0.6) el.remove()
            else if ((tag == "div" || tag == "section") && length < 300 && density > 0.5 && el.select("p").size < 2) el.remove()
        }
    }

    private fun filterBlocks(raw: List<RawBlock>): List<RawBlock> {
        val out = ArrayList<RawBlock>()
        var skipUntilLevel = 0
        for (block in raw) {
            if (skipUntilLevel > 0) {
                if (block.kind == BlockKind.HEADING && block.level <= skipUntilLevel) skipUntilLevel = 0 else continue
            }
            val text = block.text.trim()
            when (block.kind) {
                BlockKind.IMAGE -> out.add(block)
                BlockKind.HEADING -> {
                    if (junkHeading.containsMatchIn(text.lowercase().replace('’', '\''))) {
                        skipUntilLevel = block.level.coerceAtLeast(1)
                        continue
                    }
                    out.add(block)
                }
                else -> {
                    if (text.length < 2 || text.none { it.isLetterOrDigit() }) continue
                    if (text.length <= 80 && junkBlock.containsMatchIn(text.replace('’', '\''))) continue
                    val previous = out.lastOrNull()
                    if (previous != null && previous.kind == block.kind && text.length >= 30 && previous.text == text) continue
                    out.add(block)
                }
            }
        }
        return out
    }

    /** The title goes first as a level-1 heading, so that the lead paragraphs belong to a section rather than to "front matter". */
    private fun withTitle(blocks: List<RawBlock>, title: String?): List<RawBlock> {
        if (title.isNullOrBlank()) return blocks
        val firstHeading = blocks.take(4).indexOfFirst { it.kind == BlockKind.HEADING }
        if (firstHeading >= 0 && blocks[firstHeading].level <= 1) {
            val list = blocks.toMutableList()
            list[firstHeading] = list[firstHeading].copy(level = 1)
            return list
        }
        val key = TextUtil.fold(title)
        // Pages often print the title again as plain text just under it: once is enough.
        val rest = blocks.filterIndexed { i, b -> !(i < 3 && (b.kind == BlockKind.PARAGRAPH || b.kind == BlockKind.HEADING) && TextUtil.fold(b.text) == key) }
        return listOf(RawBlock(BlockKind.HEADING, title, level = 1)) + rest
    }

    // --- pictures ---

    private val trackerWords =
        Regex("(?<![a-z0-9])(pixel|beacon|tracking|tracker|track|spacer|blank|transparent|clear|doubleclick|analytics|sprite|spinner|loader|loading|placeholder|avatar|emoji|badge|favicon|logo|icon|icons)(?![a-z0-9])", RegexOption.IGNORE_CASE)

    private fun imageUrl(el: Element, resolver: UrlResolver): String? {
        val raw = ArrayList<String>()
        for (attribute in listOf("data-src", "data-original", "data-lazy-src", "data-full-src", "data-large-file", "data-hi-res-src")) {
            el.attr(attribute).takeIf { it.isNotBlank() }?.let { raw.add(it) }
        }
        bestOfSrcset(el.attr("data-srcset").ifBlank { el.attr("srcset") })?.let { raw.add(it) }
        val parent = el.parent()
        if (parent != null && parent.normalName() == "picture") {
            for (source in parent.children().filter { it.normalName() == "source" }) bestOfSrcset(source.attr("srcset"))?.let { raw.add(it) }
        }
        el.attr("src").takeIf { it.isNotBlank() }?.let { raw.add(it) }
        el.attr("xlink:href").takeIf { it.isNotBlank() }?.let { raw.add(it) }
        val alt = el.attr("alt")
        val width = Regex("^\\s*(\\d+)").find(el.attr("width"))?.groupValues?.get(1)?.toIntOrNull()
        val height = Regex("^\\s*(\\d+)").find(el.attr("height"))?.groupValues?.get(1)?.toIntOrNull()
        if ((width != null && width < 80) || (height != null && height < 80)) return null
        val hint = el.className() + " " + el.id()
        if (alt.isBlank() && trackerWords.containsMatchIn(hint)) return null
        if (trackerWords.containsMatchIn(el.className()) && (width != null || height != null)) return null
        for (candidate in raw) {
            if (candidate.startsWith("data:")) continue
            val absolute = resolver.absolute(candidate) ?: continue
            if (!absolute.startsWith("http://") && !absolute.startsWith("https://")) continue
            val path = absolute.substringBefore('?').substringBefore('#').lowercase()
            if (path.endsWith(".svg") || path.endsWith(".ico") || path.endsWith(".cur")) continue
            if (trackerWords.containsMatchIn(path.substringAfterLast('/'))) continue
            if (path.contains("/1x1") || path.contains("/pixel")) continue
            return absolute
        }
        return null
    }

    private fun bestOfSrcset(srcset: String): String? {
        if (srcset.isBlank()) return null
        var best: String? = null
        var bestWeight = -1.0
        for (piece in srcset.split(Regex(",\\s+"))) {
            val tokens = piece.trim().split(Regex("\\s+"))
            val url = tokens.firstOrNull()?.trimEnd(',') ?: continue
            if (url.isEmpty()) continue
            val descriptor = tokens.getOrNull(1)
            val weight = descriptor?.dropLast(1)?.toDoubleOrNull() ?: 1.0
            if (weight > bestWeight) {
                bestWeight = weight
                best = url
            }
        }
        return best
    }

    // --- scholarly meta ---

    fun scholarlyMeta(html: String, baseUrl: String?): Map<String, String> {
        val doc = Jsoup.parse(html, baseUrl.orEmpty())
        val meta = PageMeta(doc)
        val resolver = UrlResolver(doc.baseUri().ifEmpty { baseUrl.orEmpty() })
        val out = LinkedHashMap<String, String>()
        for ((key, values) in meta.entries()) {
            val wanted = key.startsWith("citation_") || key.startsWith("dc.") || key.startsWith("dcterms.") || key.startsWith("prism.") ||
                key.startsWith("eprints.") || key.startsWith("bepress_citation_") || key == "og:url"
            if (!wanted) continue
            val cleaned = values.map { TextUtil.collapse(it) }.filter { it.isNotEmpty() }
            if (cleaned.isEmpty()) continue
            val joined = if (key == "citation_author" || key == "dc.creator" || key == "citation_keywords") cleaned.joinToString("; ") else cleaned.first()
            out[key] = if (key.endsWith("_url") || key == "og:url") resolver.absolute(joined) ?: joined else joined
        }
        val doi = (out["citation_doi"] ?: out["prism.doi"] ?: out["dc.identifier"]?.takeIf { it.contains("10.") })?.let { normalizeDoi(it) }
        if (doi != null) {
            out["doi"] = doi
            out.putIfAbsent("citation_doi", doi)
        }
        val pdf = out["citation_pdf_url"] ?: out["bepress_citation_pdf_url"] ?: out["eprints.document_url"] ?: alternatePdf(doc, resolver)
        if (pdf != null) {
            out["pdf_url"] = pdf
            out.putIfAbsent("citation_pdf_url", pdf)
        }
        doc.selectFirst("link[rel=canonical]")?.attr("href")?.takeIf { it.isNotBlank() }?.let { href -> resolver.absolute(href)?.let { out["canonical_url"] = it } }
        return out
    }

    private fun alternatePdf(doc: Document, resolver: UrlResolver): String? {
        val link = doc.select("link[rel=alternate][type=application/pdf], link[type=application/pdf]").firstOrNull() ?: return null
        return resolver.absolute(link.attr("href"))
    }

    private fun normalizeDoi(raw: String): String? {
        val m = Regex("""10\.\d{4,9}/[^\s"<>]+""").find(raw) ?: return null
        return m.value.trimEnd('.', ',', ';')
    }

    // --- helpers ---

    private class PageMeta(doc: Document) {
        private val map = LinkedHashMap<String, MutableList<String>>()

        init {
            for (el in doc.select("meta")) {
                val content = el.attr("content")
                if (content.isBlank()) continue
                for (attribute in listOf("name", "property", "itemprop", "http-equiv")) {
                    val key = el.attr(attribute).trim().lowercase()
                    if (key.isNotEmpty()) map.getOrPut(key) { ArrayList() }.add(content)
                }
            }
        }

        fun first(vararg keys: String): String? {
            for (key in keys) map[key]?.firstOrNull { it.isNotBlank() }?.let { return it }
            return null
        }

        fun all(key: String): List<String> = map[key].orEmpty()

        fun entries(): Set<Map.Entry<String, List<String>>> = map.entries

        fun isScholarly(): Boolean =
            map.containsKey("citation_title") || map.containsKey("citation_doi") || map.containsKey("citation_pdf_url") || map.containsKey("citation_journal_title") ||
                map.containsKey("prism.doi") || map.containsKey("bepress_citation_title") || map.containsKey("citation_arxiv_id")
    }

    private class UrlResolver(private val base: String) {
        private val baseUri: URI? =
            try {
                if (base.isBlank()) null else URI(base.replace(" ", "%20"))
            } catch (_: URISyntaxException) {
                null
            }

        fun absolute(url: String): String? {
            val trimmed = url.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("javascript:", ignoreCase = true)) return null
            return try {
                val uri = URI(trimmed.replace(" ", "%20"))
                when {
                    uri.isAbsolute -> uri.toString()
                    baseUri != null -> baseUri.resolve(uri).toString()
                    else -> null
                }
            } catch (_: URISyntaxException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** The part of the host name that usually names the site ("lemonde" for www.lemonde.fr). */
        fun hostLabel(): String? {
            val host = baseUri?.host ?: return null
            val parts = host.removePrefix("www.").split('.')
            return if (parts.size >= 2) parts[parts.size - 2] else parts.firstOrNull()
        }
    }
}
