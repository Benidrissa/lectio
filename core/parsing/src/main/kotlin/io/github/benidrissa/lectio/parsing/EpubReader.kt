package io.github.benidrissa.lectio.parsing

import io.github.benidrissa.lectio.model.BlockKind
import io.github.benidrissa.lectio.model.DocFormat
import io.github.benidrissa.lectio.model.DocumentParseException
import io.github.benidrissa.lectio.model.ImportError
import io.github.benidrissa.lectio.model.ImportWarning
import io.github.benidrissa.lectio.model.ParsedDocument
import io.github.benidrissa.lectio.model.RawBlock
import io.github.benidrissa.lectio.text.Lang
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.URLDecoder
import java.nio.charset.Charset
import java.nio.file.NoSuchFileException
import java.security.MessageDigest
import java.util.TreeMap
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Reads an EPUB 2 or 3: package document, spine, table of contents, pictures. Never tries to decrypt anything.
 *
 * Nothing in the archive decides where a file is written: pictures get a name made here, so an entry named `../../x` cannot escape.
 */
internal object EpubReader {
    private const val MAX_TEXT_ENTRY = 24L * 1024 * 1024
    private const val MAX_XML_ENTRY = 8L * 1024 * 1024
    private const val MAX_IMAGE = 10L * 1024 * 1024
    private const val MAX_TOTAL = 768L * 1024 * 1024
    private const val MAX_ENTRIES = 30_000

    private val FONT_ALGORITHMS = setOf("http://www.idpf.org/2008/embedding", "http://ns.adobe.com/pdf/enc#RC")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp")
    private val TOC_TITLES = setOf("table des matieres", "sommaire", "contents", "table of contents", "contenu", "table des matiere", "toc")

    fun parse(file: File, imagesDir: File): ParsedDocument {
        val zip = openZip(file)
        try {
            return Session(zip, imagesDir).read()
        } finally {
            try {
                zip.close()
            } catch (_: IOException) {
            }
        }
    }

    private fun openZip(file: File): ZipFile {
        if (!file.exists()) TextUtil.fail(ImportError.NOT_FOUND, "Fichier introuvable")
        if (!file.isFile || !file.canRead()) TextUtil.fail(ImportError.CORRUPTED, "Ce fichier n'est pas une archive EPUB lisible")
        return try {
            ZipFile(file)
        } catch (e: ZipException) {
            tryLegacyCharset(file, e)
        } catch (e: IllegalArgumentException) {
            tryLegacyCharset(file, e)
        } catch (e: NoSuchFileException) {
            TextUtil.fail(ImportError.NOT_FOUND, "Fichier introuvable", e)
        } catch (e: FileNotFoundException) {
            TextUtil.fail(ImportError.NOT_FOUND, "Fichier introuvable", e)
        } catch (e: IOException) {
            TextUtil.fail(ImportError.CORRUPTED, "Archive illisible", e)
        }
    }

    private fun tryLegacyCharset(file: File, cause: Exception): ZipFile =
        try {
            ZipFile(file, Charset.forName("windows-1252"))
        } catch (e: Exception) {
            TextUtil.fail(ImportError.CORRUPTED, "Ce fichier n'est pas une archive EPUB", cause)
        }

    private fun parseXml(bytes: ByteArray): Document = Jsoup.parse(ByteArrayInputStream(bytes), null, "", Parser.xmlParser())

    private fun Element.local(): String = normalName().substringAfter(':')

    private fun Element.all(local: String): List<Element> = allElements.filter { it.local() == local }

    private fun Element.child(local: String): Element? = children().firstOrNull { it.local() == local }

    private class Item(val id: String, val href: String, val path: String?, val type: String, val properties: Set<String>)

    private class TocEntry(val label: String, val path: String, val fragment: String?, val depth: Int)

    private class DocPart(
        val path: String,
        val item: Item?,
        val blocks: List<RawBlock>,
        val anchors: Map<String, Int>,
        val textChars: Int,
        val linkChars: Int,
        val firstImage: String?,
        val language: String?,
    )

    private class Session(private val zip: ZipFile, private val imagesDir: File) {
        private val byName = HashMap<String, ZipEntry>()
        private val byLower = HashMap<String, ZipEntry>()
        private var consumed = 0L
        private val imageNames = HashMap<String, String>()
        private var truncated = false

        init {
            var count = 0
            val all = zip.entries()
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                if (entry.isDirectory) continue
                if (++count > MAX_ENTRIES) TextUtil.fail(ImportError.TOO_LARGE, "Trop de fichiers dans l'archive")
                val name = normalize(entry.name)
                byName.putIfAbsent(name, entry)
                byLower.putIfAbsent(name.lowercase(), entry)
            }
        }

        fun read(): ParsedDocument {
            checkDrm()
            val opfPath = findOpf() ?: TextUtil.fail(ImportError.CORRUPTED, "Ce fichier n'est pas un EPUB lisible")
            val opfBytes = readBytes(byName.getValue(opfPath), MAX_XML_ENTRY) ?: TextUtil.fail(ImportError.CORRUPTED, "Fichier de paquet illisible")
            val opf = parseXml(opfBytes)
            val opfDir = opfPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

            val items = manifestItems(opf, opfDir)
            val byId = items.associateBy { it.id }
            val spine = spineItems(opf, byId)
            if (spine.isEmpty()) TextUtil.fail(ImportError.CORRUPTED, "Aucun contenu dans l'EPUB")

            val title = findTitle(opf)
            val author = findAuthors(opf)
            var language = TextUtil.normalizeLanguage(opf.all("language").firstOrNull()?.text())

            val coverPath = findCoverPath(opf, opfDir, items, byId)
            val cover = coverPath?.let { copyImage(it) }
            val toc = readToc(opf, opfDir, items, byId)
            val guideToc = guideReference(opf, opfDir, "toc")

            val parts = ArrayList<DocPart>()
            for (item in spine) {
                val path = item.path ?: continue
                if ("nav" in item.properties) continue
                val part = readSpineItem(item, path) ?: continue
                parts.add(part)
            }
            if (language == null) language = parts.firstNotNullOfOrNull { it.language }

            val tocByPath = HashMap<String, MutableList<TocEntry>>()
            for (entry in toc) tocByPath.getOrPut(entry.path) { ArrayList() }.add(entry)

            val blocks = ArrayList<RawBlock>()
            for (part in parts) {
                if (isTocPage(part, guideToc)) continue
                if (isCoverPage(part, coverPath)) continue
                val withHeadings = tocByPath[part.path]?.let { applyToc(part, it) } ?: part.blocks
                blocks.addAll(withHeadings)
            }
            val result = dropRepeatedHeadings(blocks)
            if (result.none { it.kind != BlockKind.IMAGE && it.text.isNotBlank() }) TextUtil.fail(ImportError.EMPTY_DOCUMENT, "Ce livre ne contient aucun texte")

            if (language == null) {
                val sample = result.filter { it.kind == BlockKind.PARAGRAPH }.joinToString(" ") { it.text }.take(20_000)
                language = Lang.detect(sample).takeIf { it != "und" }
            }
            return ParsedDocument(
                title = title,
                author = author,
                language = language,
                format = DocFormat.EPUB,
                blocks = result,
                cover = cover,
                pageCount = null,
                warnings = if (truncated) setOf(ImportWarning.TRUNCATED) else emptySet(),
            )
        }

        // --- archive access ---

        private fun normalize(raw: String): String {
            val parts = ArrayList<String>()
            for (segment in raw.replace('\\', '/').split('/')) {
                when (segment) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(segment)
                }
            }
            return parts.joinToString("/")
        }

        private fun find(path: String): String? {
            val n = normalize(path)
            if (n in byName) return n
            return byLower[n.lowercase()]?.let { normalize(it.name) }
        }

        /** The name of the archive entry that [href] (relative to [baseDir]) points to, or null when there is none. */
        private fun resolve(baseDir: String, href: String): String? {
            val bare = href.substringBefore('#').substringBefore('?').trim()
            if (bare.isEmpty()) return null
            if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(bare)) return null
            val decoded =
                try {
                    URLDecoder.decode(bare.replace("+", "%2B"), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    bare
                }
            val candidates = listOf(decoded, bare).distinct()
            for (candidate in candidates) {
                val joined = if (candidate.startsWith("/")) candidate.trimStart('/') else baseDir + candidate
                find(joined)?.let { return it }
            }
            return null
        }

        private fun readBytes(entry: ZipEntry, limit: Long): ByteArray? {
            if (entry.size > limit) return null
            val out = java.io.ByteArrayOutputStream(if (entry.size in 1..limit) entry.size.toInt() else 8192)
            try {
                zip.getInputStream(entry).use { input ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        total += n
                        if (total > limit) return null
                        spend(n)
                        out.write(buffer, 0, n)
                    }
                }
            } catch (e: ZipException) {
                return null
            } catch (e: IOException) {
                return null
            }
            return out.toByteArray()
        }

        private fun spend(n: Int) {
            consumed += n
            if (consumed > MAX_TOTAL) TextUtil.fail(ImportError.TOO_LARGE, "Le contenu décompressé est trop volumineux")
        }

        private fun readXml(path: String, limit: Long = MAX_XML_ENTRY): Document? {
            val entry = byName[find(path) ?: return null] ?: return null
            return readBytes(entry, limit)?.let { parseXml(it) }
        }

        // --- protection ---

        private fun checkDrm() {
            val locked = listOf("meta-inf/rights.xml", "meta-inf/license.lcpl", "meta-inf/sinf.xml")
            for (name in locked) {
                if (byLower.containsKey(name)) throw drm()
            }
            val encryption = readXml("META-INF/encryption.xml") ?: return
            for (data in encryption.all("encrypteddata")) {
                val algorithm = data.child("encryptionmethod")?.attr("Algorithm")?.trim()
                if (algorithm == null || algorithm !in FONT_ALGORITHMS) throw drm()
            }
        }

        private fun drm() = DocumentParseException(ImportError.DRM_PROTECTED, "Ce livre est protégé par un verrou numérique (DRM)")

        // --- package document ---

        private fun findOpf(): String? {
            val container = readXml("META-INF/container.xml")
            if (container != null) {
                val roots = container.all("rootfile")
                val chosen = roots.firstOrNull { it.attr("media-type").contains("oebps-package") } ?: roots.firstOrNull()
                val path = chosen?.attr("full-path")?.let { find(it) }
                if (path != null) return path
            }
            return byName.keys.firstOrNull { it.endsWith(".opf", ignoreCase = true) }
        }

        private fun manifestItems(opf: Document, opfDir: String): List<Item> {
            val manifest = opf.all("manifest").firstOrNull() ?: return emptyList()
            return manifest.children().filter { it.local() == "item" }.map { el ->
                val href = el.attr("href")
                Item(
                    id = el.attr("id"),
                    href = href,
                    path = resolve(opfDir, href),
                    type = el.attr("media-type").lowercase().trim(),
                    properties = el.attr("properties").lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet(),
                )
            }
        }

        private fun spineItems(opf: Document, byId: Map<String, Item>): List<Item> {
            val spine = opf.all("spine").firstOrNull() ?: return emptyList()
            return spine.children().filter { it.local() == "itemref" }.mapNotNull { byId[it.attr("idref")] }
        }

        private fun findTitle(opf: Document): String? {
            val metadata = opf.all("metadata").firstOrNull() ?: return null
            val titles = metadata.all("title").map { TextUtil.collapse(it.text()) }.filter { it.isNotEmpty() }
            return titles.firstOrNull()
        }

        private fun findAuthors(opf: Document): String? {
            val metadata = opf.all("metadata").firstOrNull() ?: return null
            val creators = metadata.all("creator")
            val authors =
                creators.filter {
                    val role = (it.attr("opf:role").ifEmpty { it.attr("role") }).lowercase()
                    role.isEmpty() || role == "aut"
                }.ifEmpty { creators }
            val names = authors.map { TextUtil.collapse(it.text()) }.filter { it.isNotEmpty() }.distinct()
            return names.joinToString(", ").ifEmpty { null }
        }

        private fun guideReference(opf: Document, opfDir: String, type: String): String? {
            val reference = opf.all("reference").firstOrNull { it.attr("type").equals(type, ignoreCase = true) } ?: return null
            return resolve(opfDir, reference.attr("href"))
        }

        // --- cover ---

        private fun isImageItem(item: Item): Boolean = item.type.startsWith("image/") && item.type != "image/svg+xml"

        private fun findCoverPath(opf: Document, opfDir: String, items: List<Item>, byId: Map<String, Item>): String? {
            items.firstOrNull { "cover-image" in it.properties && it.path != null }?.let { item ->
                if (isImageItem(item) || hasImageExtension(item.path)) return item.path
            }
            val metaCover = opf.all("meta").firstOrNull { it.attr("name").equals("cover", ignoreCase = true) }?.attr("content")
            if (!metaCover.isNullOrEmpty()) {
                val item = byId[metaCover]
                if (item?.path != null) {
                    if (isImageItem(item) || hasImageExtension(item.path)) return item.path
                    firstImageOf(item.path)?.let { return it }
                }
            }
            val guideCover = guideReference(opf, opfDir, "cover") ?: guideReference(opf, opfDir, "cover-image")
            if (guideCover != null) {
                if (hasImageExtension(guideCover)) return guideCover
                firstImageOf(guideCover)?.let { return it }
            }
            return items.firstOrNull { isImageItem(it) && it.path != null && (it.id.contains("cover", true) || it.href.contains("cover", true)) }?.path
        }

        private fun hasImageExtension(path: String?): Boolean = path != null && path.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS

        private fun firstImageOf(docPath: String): String? {
            val doc = readXml(docPath, MAX_TEXT_ENTRY) ?: return null
            val dir = docPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            for (el in doc.allElements) {
                val name = el.local()
                if (name != "img" && name != "image") continue
                val src = el.attr("src").ifEmpty { el.attr("xlink:href") }.ifEmpty { el.attr("href") }
                val resolved = resolve(dir, src) ?: continue
                if (hasImageExtension(resolved)) return resolved
            }
            return null
        }

        /** Copies a picture of the archive into the images directory under a name made here. Null when it cannot or should not be kept. */
        private fun copyImage(path: String): String? {
            imageNames[path]?.let { return it.ifEmpty { null } }
            imageNames[path] = ""
            val real = find(path) ?: return null
            val entry = byName[real] ?: return null
            val extension = real.substringAfterLast('.', "").lowercase()
            if (extension !in IMAGE_EXTENSIONS) return null
            if (entry.size > MAX_IMAGE) return null
            val name = "img_" + sha1(real).take(12) + "." + extension
            val target = File(imagesDir, name)
            try {
                imagesDir.mkdirs()
                if (!target.canonicalPath.startsWith(imagesDir.canonicalPath + File.separator)) return null
                var total = 0L
                var tooBig = false
                zip.getInputStream(entry).use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_IMAGE) {
                                tooBig = true
                                break
                            }
                            spend(n)
                            output.write(buffer, 0, n)
                        }
                    }
                }
                if (tooBig || total == 0L) {
                    target.delete()
                    return null
                }
            } catch (e: IOException) {
                target.delete()
                return null
            }
            imageNames[path] = name
            return name
        }

        private fun sha1(text: String): String =
            MessageDigest.getInstance("SHA-1").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        // --- table of contents ---

        private fun readToc(opf: Document, opfDir: String, items: List<Item>, byId: Map<String, Item>): List<TocEntry> {
            val navItem = items.firstOrNull { "nav" in it.properties && it.path != null }
            if (navItem?.path != null) {
                val entries = readNav(navItem.path)
                if (entries.isNotEmpty()) return entries
            }
            val spineToc = opf.all("spine").firstOrNull()?.attr("toc")?.let { byId[it] }
            val ncx = spineToc ?: items.firstOrNull { it.type == "application/x-dtbncx+xml" }
            if (ncx?.path != null) return readNcx(ncx.path)
            return emptyList()
        }

        private fun readNav(path: String): List<TocEntry> {
            val doc = readXml(path, MAX_TEXT_ENTRY) ?: return emptyList()
            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val navs = doc.allElements.filter { it.normalName() == "nav" }
            val nav = navs.firstOrNull { el -> el.attr("epub:type").split(' ').any { it == "toc" } } ?: navs.firstOrNull() ?: return emptyList()
            val root = nav.children().firstOrNull { it.normalName() == "ol" || it.normalName() == "ul" } ?: return emptyList()
            val out = ArrayList<TocEntry>()

            fun walk(list: Element, depth: Int) {
                for (li in list.children().filter { it.normalName() == "li" }) {
                    val head = li.children().firstOrNull { it.normalName() == "a" || it.normalName() == "span" }
                    if (head != null && head.normalName() == "a") {
                        val href = head.attr("href")
                        val target = if (href.startsWith("#")) path else resolve(dir, href)
                        val label = TextUtil.collapse(head.text())
                        if (target != null && label.isNotEmpty()) out.add(TocEntry(label, target, href.substringAfter('#', "").ifEmpty { null }, depth))
                    }
                    for (nested in li.children().filter { it.normalName() == "ol" || it.normalName() == "ul" }) walk(nested, depth + 1)
                }
            }
            walk(root, 1)
            return out
        }

        private fun readNcx(path: String): List<TocEntry> {
            val doc = readXml(path, MAX_TEXT_ENTRY) ?: return emptyList()
            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val map = doc.all("navmap").firstOrNull() ?: return emptyList()
            val out = ArrayList<TocEntry>()

            fun walk(parent: Element, depth: Int) {
                for (point in parent.children().filter { it.local() == "navpoint" }) {
                    val label = TextUtil.collapse(point.child("navlabel")?.text().orEmpty())
                    val src = point.child("content")?.attr("src").orEmpty()
                    val target = resolve(dir, src)
                    if (target != null && label.isNotEmpty()) out.add(TocEntry(label, target, src.substringAfter('#', "").ifEmpty { null }, depth))
                    walk(point, depth + 1)
                }
            }
            walk(map, 1)
            return out
        }

        // --- spine documents ---

        private fun readSpineItem(item: Item, path: String): DocPart? {
            val entry = byName[path] ?: return null
            val isImage = item.type.startsWith("image/")
            if (isImage) {
                val name = if (hasImageExtension(path)) copyImage(path) else null
                val blocks = if (name != null) listOf(RawBlock(BlockKind.IMAGE, "", image = name)) else emptyList()
                return DocPart(path, item, blocks, emptyMap(), 0, 0, path, null)
            }
            val isMarkup = item.type.contains("html") || item.type.contains("xml") || path.substringAfterLast('.', "").lowercase() in setOf("xhtml", "html", "htm", "xml")
            if (!isMarkup) return null
            val bytes = readBytes(entry, MAX_TEXT_ENTRY)
            if (bytes == null) {
                truncated = true
                return null
            }
            // A chapter too big for the phone's memory is left out, with a warning, rather than losing the whole book.
            val doc =
                try {
                    parseXml(bytes)
                } catch (e: OutOfMemoryError) {
                    truncated = true
                    return null
                }
            val dir = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            var firstImage: String? = null
            val options =
                WalkOptions(
                    imageFor = { el ->
                        val src = el.attr("src").ifEmpty { el.attr("xlink:href") }.ifEmpty { el.attr("href") }
                        val target = if (src.startsWith("data:")) null else resolve(dir, src)
                        if (target != null && firstImage == null) firstImage = target
                        target?.let { copyImage(it) }
                    },
                    linkFor = { href -> if (href.startsWith("http://") || href.startsWith("https://") || href.startsWith("mailto:")) href else null },
                    bytesOf = { el ->
                        val src = el.attr("src").ifEmpty { el.attr("xlink:href") }.ifEmpty { el.attr("href") }
                        val target = if (src.startsWith("data:")) null else resolve(dir, src)
                        target?.let { find(it) }?.let { byName[it] }?.size?.takeIf { it >= 0 }
                    },
                )
            val walker = BlockWalker(options)
            val body = doc.allElements.firstOrNull { it.normalName() == "body" } ?: doc
            walker.walk(body)
            val root = doc.allElements.firstOrNull { it.normalName() == "html" }
            val language = TextUtil.normalizeLanguage(root?.attr("xml:lang")?.ifEmpty { root.attr("lang") })
            return DocPart(path, item, walker.blocks, walker.anchors, walker.textChars, walker.linkChars, firstImage, language)
        }

        private fun isTocPage(part: DocPart, guideToc: String?): Boolean {
            if (part.textChars == 0) return false
            val ratio = part.linkChars.toFloat() / part.textChars
            // A page made of links and nothing else is a menu, whatever it is called.
            if (ratio >= 0.85f && part.blocks.count { it.kind != BlockKind.IMAGE } >= 6) return true
            if (ratio < 0.6f) return false
            if (part.path == guideToc) return true
            val firstHeading = part.blocks.firstOrNull { it.kind == BlockKind.HEADING }?.text ?: return false
            return TextUtil.fold(firstHeading) in TOC_TITLES
        }

        /** A page that holds nothing but the cover picture (already returned as the cover). */
        private fun isCoverPage(part: DocPart, coverPath: String?): Boolean {
            if (part.blocks.isEmpty()) return part.textChars == 0 && part.firstImage == null
            if (part.blocks.any { it.kind != BlockKind.IMAGE && it.text.isNotBlank() }) return false
            if (part.blocks.count { it.kind == BlockKind.IMAGE } != 1) return false
            val image = part.firstImage
            if (coverPath != null && image != null && find(image) == find(coverPath)) return true
            val named = part.path.substringAfterLast('/').lowercase()
            return named.contains("cover") || named.contains("couverture")
        }

        // --- headings from the table of contents ---

        private fun applyToc(part: DocPart, entries: List<TocEntry>): List<RawBlock> {
            val blocks = part.blocks.toMutableList()
            if (blocks.none { it.kind != BlockKind.IMAGE && it.text.isNotBlank() }) return blocks
            val inserts = TreeMap<Int, MutableList<RawBlock>>()
            val promoted = HashSet<Int>()
            val matched = HashSet<Int>()
            var shift: Int? = null
            var wholeDocumentUsed = false

            for (entry in entries) {
                val label = TextUtil.collapse(entry.label)
                if (label.isEmpty()) continue
                val depth = entry.depth.coerceIn(1, 6)
                val anchor = entry.fragment?.let { part.anchors[it] }
                val position: Int
                if (anchor == null) {
                    // No fragment, or one that points nowhere: the entry stands for the whole document, once.
                    if (wholeDocumentUsed) continue
                    wholeDocumentUsed = true
                    position = 0
                } else {
                    position = anchor
                }
                if (position >= blocks.size) continue
                val window = if (anchor == null) 3 else 2
                val heading = (position until minOf(blocks.size, position + window)).firstOrNull { blocks[it].kind == BlockKind.HEADING && it !in matched }
                if (heading != null) {
                    matched.add(heading)
                    if (shift == null) shift = depth - blocks[heading].level
                    continue
                }
                val paragraph =
                    (position until minOf(blocks.size, position + 3)).firstOrNull {
                        val b = blocks[it]
                        it !in promoted && (b.kind == BlockKind.PARAGRAPH || b.kind == BlockKind.CAPTION) && b.text.length <= 140 && sameLabel(b.text, label)
                    }
                if (paragraph != null) {
                    blocks[paragraph] = blocks[paragraph].copy(kind = BlockKind.HEADING, level = depth, spans = emptyList())
                    promoted.add(paragraph)
                    continue
                }
                inserts.getOrPut(position) { ArrayList() }.add(RawBlock(BlockKind.HEADING, label, level = depth))
            }

            // The document's own headings keep their relative depth, moved to where the table of contents puts the chapter.
            val delta = shift ?: 0
            if (delta != 0) {
                for (i in blocks.indices) {
                    if (blocks[i].kind == BlockKind.HEADING && i !in promoted) blocks[i] = blocks[i].copy(level = (blocks[i].level + delta).coerceIn(1, 6))
                }
            }
            if (inserts.isEmpty()) return blocks
            val result = ArrayList<RawBlock>(blocks.size + inserts.size)
            for (i in blocks.indices) {
                inserts[i]?.let { result.addAll(it) }
                result.add(blocks[i])
            }
            return result
        }

        private fun sameLabel(text: String, label: String): Boolean {
            val a = TextUtil.fold(text)
            val b = TextUtil.fold(label)
            if (a.isEmpty() || b.isEmpty()) return false
            if (a == b) return true
            val (short, long) = if (a.length <= b.length) a to b else b to a
            return short.length >= 6 && long.contains(short) && short.length * 10 >= long.length * 6
        }

        private fun dropRepeatedHeadings(blocks: List<RawBlock>): List<RawBlock> {
            val out = ArrayList<RawBlock>(blocks.size)
            for (b in blocks) {
                val previous = out.lastOrNull()
                if (b.kind == BlockKind.HEADING && previous != null && previous.kind == BlockKind.HEADING && TextUtil.fold(previous.text) == TextUtil.fold(b.text)) continue
                out.add(b)
            }
            return out
        }
    }
}
