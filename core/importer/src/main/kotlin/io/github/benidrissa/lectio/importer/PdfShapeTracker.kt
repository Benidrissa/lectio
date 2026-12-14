package io.github.benidrissa.lectio.importer

import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.OperatorProcessor
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSObject
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import io.github.benidrissa.lectio.model.PdfShapes
import kotlin.math.abs

/**
 * Notes what a page draws besides its text while the text is being read: the box and the tone of every path that is filled or
 * stroked in a colour that shows on paper, and the box of every picture. A book that draws its formulas as shapes (the web-to-PDF
 * tools do) leaves no other trace of them, and a figure is nothing else in the file than what is drawn at its place.
 *
 * Only what can be seen is noted: a box is cut to the clipping in force (a picture shown through a window, a drawing placed in a
 * frame), and what falls outside it is left out.
 *
 * It rides on the text reader's own pass over the page: no second reading, no path is built, no picture is decoded and nothing here
 * throws, so the text comes out exactly as it did without it.
 */
internal class PdfShapeTracker(private val engine: PDFStreamEngine) {
    private var boxes = FloatArray(4 * 128)
    private var tones = ByteArray(128)
    private var kinds = ByteArray(128)
    private var count = 0
    private var names = IntArray(16)
    private var pictureCount = 0

    // For each picture, in their order: it is a stencil (one bit a pixel, painted in the colour in force).
    private var stencils = BooleanArray(16)
    private var inks = 0
    private var tints = 0
    private var crowded = false
    private var active = false

    // What could not be kept shape by shape, as one box: the rest of a drawing of thousands of strokes.
    private var spillLeft = Float.MAX_VALUE
    private var spillTop = Float.MAX_VALUE
    private var spillRight = -Float.MAX_VALUE
    private var spillBottom = -Float.MAX_VALUE

    // The clipping in force, as a box in page space (the y axis points up, as in the file). Saved and restored with the state.
    private var clipMinX = -Float.MAX_VALUE
    private var clipMinY = -Float.MAX_VALUE
    private var clipMaxX = Float.MAX_VALUE
    private var clipMaxY = Float.MAX_VALUE
    private var clipPending = false
    private val savedClips = ArrayList<FloatArray>()

    private var originX = 0f
    private var originY = 0f
    private var pageHeight = 0f
    private var pageWidth = 0f

    // The path being built, as its box in page space.
    private var minX = Float.MAX_VALUE
    private var minY = Float.MAX_VALUE
    private var maxX = -Float.MAX_VALUE
    private var maxY = -Float.MAX_VALUE
    private var lastX = Float.NaN
    private var lastY = Float.NaN
    private var startX = Float.NaN
    private var startY = Float.NaN
    private var straight = true

    private var fill = Tone()
    private var stroke = Tone()
    private val saved = ArrayList<Tone>()
    private val spaces = HashMap<COSName, Int>()

    /** The lightness of the colour in use, 0..1, and the kind of colour space its numbers are read in. */
    private class Tone(var light: Float = 0f, var space: Int = GRAY) {
        fun copy() = Tone(light, space)
    }

    fun install() {
        for (name in listOf("m", "l")) add(name) { point(it, 0, name == "m") }
        add("c") { curve(it, 6) }
        add("v") { curve(it, 4) }
        add("y") { curve(it, 4) }
        add("re") { rectangle(it) }
        add("h") { close() }
        for (name in listOf("f", "F", "f*")) add(name) { paint(fill.light) }
        for (name in listOf("B", "B*", "b", "b*")) add(name) { paint(minOf(fill.light, stroke.light)) }
        for (name in listOf("S", "s")) add(name) { paint(stroke.light) }
        add("n") { paint(NO_PAINT) }
        // The path being built becomes part of the clipping once it is painted (or dropped, with "n").
        for (name in listOf("W", "W*")) add(name) { clipPending = true }
        // A picture written inside the page's own content.
        add("BI") { pictureHere() }
        add("g") { device(it, fill, GRAY) }
        add("G") { device(it, stroke, GRAY) }
        add("rg") { device(it, fill, RGB) }
        add("RG") { device(it, stroke, RGB) }
        add("k") { device(it, fill, CMYK) }
        add("K") { device(it, stroke, CMYK) }
        add("cs") { space(it, fill) }
        add("CS") { space(it, stroke) }
        for (name in listOf("sc", "scn")) add(name) { colour(it, fill) }
        for (name in listOf("SC", "SCN")) add(name) { colour(it, stroke) }

        // The three operators the text reader already has are wrapped, not replaced: they do what they did, and the tones follow.
        val save = Save().also { it.setContext(engine) }
        val restore = Restore().also { it.setContext(engine) }
        val draw = DrawObject().also { it.setContext(engine) }
        engine.addOperator(
            Wrapped("q", save, before = {
                saved.add(fill.copy())
                saved.add(stroke.copy())
                savedClips.add(floatArrayOf(clipMinX, clipMinY, clipMaxX, clipMaxY))
            }),
        )
        engine.addOperator(
            Wrapped("Q", restore, before = {
                if (saved.size >= 2) {
                    stroke = saved.removeAt(saved.size - 1)
                    fill = saved.removeAt(saved.size - 1)
                }
                if (savedClips.isNotEmpty()) restoreClip(savedClips.removeAt(savedClips.size - 1))
            }),
        )
        engine.addOperator(
            object : OperatorProcessor() {
                override fun getName(): String = "Do"

                override fun process(operator: Operator, operands: MutableList<COSBase>) {
                    val keptFill = fill.copy()
                    val keptStroke = stroke.copy()
                    val keptClip = floatArrayOf(clipMinX, clipMinY, clipMaxX, clipMaxY)
                    val depth = saved.size
                    val clipDepth = savedClips.size
                    quietly { if (!picture(operands)) formFrame(operands) }
                    try {
                        draw.process(operator, operands)
                    } finally {
                        // A form has a graphics state of its own: what it set is gone when it ends.
                        fill = keptFill
                        stroke = keptStroke
                        while (saved.size > depth) saved.removeAt(saved.size - 1)
                        while (savedClips.size > clipDepth) savedClips.removeAt(savedClips.size - 1)
                        restoreClip(keptClip)
                        clipPending = false
                    }
                }
            },
        )
    }

    /** Starts a page. A page that is turned has its boxes left out: its text is read turned, and nothing would line up. */
    fun begin(page: PDPage?) {
        count = 0
        pictureCount = 0
        inks = 0
        tints = 0
        crowded = false
        spillLeft = Float.MAX_VALUE
        spillTop = Float.MAX_VALUE
        spillRight = -Float.MAX_VALUE
        spillBottom = -Float.MAX_VALUE
        clipMinX = -Float.MAX_VALUE
        clipMinY = -Float.MAX_VALUE
        clipMaxX = Float.MAX_VALUE
        clipMaxY = Float.MAX_VALUE
        clipPending = false
        savedClips.clear()
        saved.clear()
        spaces.clear()
        fill = Tone()
        stroke = Tone()
        reset()
        active = false
        if (page == null) return
        quietly {
            val box = page.cropBox
            originX = box.lowerLeftX
            originY = box.lowerLeftY
            pageHeight = box.height
            pageWidth = box.width
            active = page.rotation % 360 == 0 && pageHeight > 0f
        }
    }

    /**
     * What the page drew. A page that is one big drawing (thousands of strokes) is marked as crowded: its strokes say nothing about
     * formulas, and those that were not kept one by one come as a single box, which still says where the drawing is.
     */
    fun end(dropMasks: Boolean = false): PdfShapes {
        active = false
        if (dropMasks) dropScanMasks()
        val spilled = spillLeft <= spillRight && spillTop <= spillBottom
        if (count == 0 && !spilled) return PdfShapes.NONE
        val total = count + if (spilled) 1 else 0
        val outBoxes = boxes.copyOf(4 * total)
        val outTones = tones.copyOf(total)
        val outKinds = kinds.copyOf(total)
        if (spilled) {
            outBoxes[4 * count] = spillLeft
            outBoxes[4 * count + 1] = spillTop
            outBoxes[4 * count + 2] = spillRight - spillLeft
            outBoxes[4 * count + 3] = spillBottom - spillTop
            outTones[count] = SPILL_TONE
            outKinds[count] = PdfShapes.PATH
        }
        return PdfShapes(outBoxes, outTones, outKinds, crowded, names.copyOf(pictureCount))
    }

    /**
     * A scanner that separates the ink from the paper writes a page as one picture of the sheet and, over it, stencils that paint
     * its text and its line work in their colours. Those stencils are the text of the page, not pictures set in it: taken for
     * pictures they make a figure of every paragraph. On a page that one picture covers they are left out. (Asked for only for a
     * page whose text is the unseen text of a scan: a mask drawn on a page born digital is a drawing in one colour.)
     */
    private fun dropScanMasks() {
        if (pictureCount < 2 || !(pageWidth > 0f) || !(pageHeight > 0f)) return
        var any = false
        var covered = false
        var picture = 0
        for (i in 0 until count) {
            if (kinds[i] != PdfShapes.PICTURE) continue
            if (stencils[picture]) {
                any = true
            } else if (boxes[4 * i + 2] >= WHOLE_PAGE * pageWidth && boxes[4 * i + 3] >= WHOLE_PAGE * pageHeight) {
                covered = true
            }
            picture++
        }
        if (!any || !covered) return
        var kept = 0
        var keptPictures = 0
        picture = 0
        for (i in 0 until count) {
            val isPicture = kinds[i] == PdfShapes.PICTURE
            val drop = isPicture && stencils[picture]
            if (!drop) {
                if (kept != i) {
                    System.arraycopy(boxes, 4 * i, boxes, 4 * kept, 4)
                    tones[kept] = tones[i]
                    kinds[kept] = kinds[i]
                }
                if (isPicture) {
                    names[keptPictures] = names[picture]
                    stencils[keptPictures] = false
                    keptPictures++
                }
                kept++
            }
            if (isPicture) picture++
        }
        count = kept
        pictureCount = keptPictures
    }

    // --- paths ---

    private fun point(operands: List<COSBase>, from: Int, move: Boolean) {
        val x = number(operands, from) ?: return
        val y = number(operands, from + 1) ?: return
        val px = transformedX(x, y)
        val py = transformedY(x, y)
        if (move) {
            startX = px
            startY = py
        } else if (!lastX.isNaN() && abs(px - lastX) > SLANT && abs(py - lastY) > SLANT) {
            straight = false
        }
        include(px, py)
        lastX = px
        lastY = py
    }

    private fun curve(operands: List<COSBase>, numbers: Int) {
        var i = 0
        while (i + 1 < numbers) {
            val x = number(operands, i) ?: return
            val y = number(operands, i + 1) ?: return
            val px = transformedX(x, y)
            val py = transformedY(x, y)
            include(px, py)
            lastX = px
            lastY = py
            i += 2
        }
        straight = false
    }

    private fun rectangle(operands: List<COSBase>) {
        val x = number(operands, 0) ?: return
        val y = number(operands, 1) ?: return
        val w = number(operands, 2) ?: return
        val h = number(operands, 3) ?: return
        val ax = transformedX(x, y)
        val ay = transformedY(x, y)
        val bx = transformedX(x + w, y)
        val by = transformedY(x + w, y)
        val cx = transformedX(x + w, y + h)
        val cy = transformedY(x + w, y + h)
        val dx = transformedX(x, y + h)
        val dy = transformedY(x, y + h)
        // Turned or sheared by the matrix in force, a rectangle is no longer a box.
        if (abs(ay - by) > SLANT && abs(ax - bx) > SLANT) straight = false
        include(ax, ay)
        include(bx, by)
        include(cx, cy)
        include(dx, dy)
        lastX = ax
        lastY = ay
        startX = ax
        startY = ay
    }

    private fun close() {
        if (!lastX.isNaN() && !startX.isNaN() && abs(startX - lastX) > SLANT && abs(startY - lastY) > SLANT) straight = false
        lastX = startX
        lastY = startY
    }

    private fun include(x: Float, y: Float) {
        if (!x.isFinite() || !y.isFinite()) return
        if (x < minX) minX = x
        if (x > maxX) maxX = x
        if (y < minY) minY = y
        if (y > maxY) maxY = y
    }

    private fun paint(light: Float) {
        val drawn = minX <= maxX && minY <= maxY
        val left = maxOf(minX, clipMinX)
        val right = minOf(maxX, clipMaxX)
        val low = maxOf(minY, clipMinY)
        val high = minOf(maxY, clipMaxY)
        if (clipPending) {
            // The path is the new window, inside the one in force. Its box is what is kept of it: enough to cut a picture shown
            // through it, and never too small (a round window lets through less than its box, not more).
            clipPending = false
            if (drawn) {
                clipMinX = left
                clipMaxX = right
                clipMinY = low
                clipMaxY = high
            }
        }
        // What shows on paper is kept: ink, and the tints of a drawing. White grounds and knock-outs say nothing of what is drawn.
        if (active && drawn && light <= MAX_TINT && left <= right && low <= high) {
            add(left - originX, pageHeight - (high - originY), right - left, high - low, light, if (straight) PdfShapes.BOX else PdfShapes.PATH)
        }
        reset()
    }

    private fun restoreClip(box: FloatArray) {
        clipMinX = box[0]
        clipMinY = box[1]
        clipMaxX = box[2]
        clipMaxY = box[3]
    }

    private fun reset() {
        minX = Float.MAX_VALUE
        minY = Float.MAX_VALUE
        maxX = -Float.MAX_VALUE
        maxY = -Float.MAX_VALUE
        lastX = Float.NaN
        lastY = Float.NaN
        startX = Float.NaN
        startY = Float.NaN
        straight = true
    }

    /** Notes the picture that [operands] names, and says whether they name one. */
    private fun picture(operands: List<COSBase>): Boolean {
        val name = operands.firstOrNull() as? COSName ?: return false
        if (engine.resources?.isImageXObject(name) != true) return false
        pictureHere(numberOf(name), isStencil(name))
        return true
    }

    /** True when the picture called [name] is a stencil: a mask of one bit a pixel, through which the colour in force is painted. */
    private fun isStencil(name: COSName): Boolean {
        var stencil = false
        quietly {
            val all = resolve(engine.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT)) as? COSDictionary
            val picture = resolve(all?.getItem(name)) as? COSDictionary
            stencil = picture?.getBoolean(IMAGE_MASK, false) == true
        }
        return stencil
    }

    /**
     * The number under which the file keeps the picture called [name] on this page: the same on every page that draws it, which
     * is how a logo or an ornament repeated through a book is told from its figures. 0 when the picture is not kept that way.
     */
    private fun numberOf(name: COSName): Int {
        var number = 0
        quietly {
            val all = resolve(engine.resources?.cosObject?.getDictionaryObject(COSName.XOBJECT)) as? COSDictionary
            val item = all?.getItem(name)
            if (item is COSObject) number = (item.objectNumber and 0x7FFFFFFF).toInt()
        }
        return number
    }

    /** A picture fills the unit square of the matrix in force; what the clipping lets through of it is noted. */
    private fun pictureHere(number: Int = 0, stencil: Boolean = false) {
        if (!active) return
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (corner in 0 until 4) {
            val x = (corner and 1).toFloat()
            val y = (corner shr 1).toFloat()
            val px = transformedX(x, y)
            val py = transformedY(x, y)
            if (!px.isFinite() || !py.isFinite()) return
            left = minOf(left, px)
            right = maxOf(right, px)
            low = minOf(low, py)
            high = maxOf(high, py)
        }
        left = maxOf(left, clipMinX)
        right = minOf(right, clipMaxX)
        low = maxOf(low, clipMinY)
        high = minOf(high, clipMaxY)
        if (left >= right || low >= high) return
        val before = count
        add(left - originX, pageHeight - (high - originY), right - left, high - low, 1f, PdfShapes.PICTURE)
        if (count > before) {
            if (pictureCount == names.size) {
                names = names.copyOf(names.size * 2)
                stencils = stencils.copyOf(stencils.size * 2)
            }
            stencils[pictureCount] = stencil
            names[pictureCount++] = number
        }
    }

    /**
     * A form (a drawing placed on the page as one object) shows only what falls inside its own frame: the frame joins the clipping
     * for as long as the form is drawn.
     */
    private fun formFrame(operands: List<COSBase>) {
        val name = operands.firstOrNull() as? COSName ?: return
        val form = engine.resources?.getXObject(name) as? PDFormXObject ?: return
        val frame = form.bBox ?: return
        val matrix = form.matrix
        var left = Float.MAX_VALUE
        var right = -Float.MAX_VALUE
        var low = Float.MAX_VALUE
        var high = -Float.MAX_VALUE
        for (corner in 0 until 4) {
            val x = if (corner and 1 == 0) frame.lowerLeftX else frame.upperRightX
            val y = if (corner shr 1 == 0) frame.lowerLeftY else frame.upperRightY
            // The form's own matrix first, then the one in force.
            val fx = if (matrix == null) x else x * matrix.scaleX + y * matrix.shearX + matrix.translateX
            val fy = if (matrix == null) y else x * matrix.shearY + y * matrix.scaleY + matrix.translateY
            val px = transformedX(fx, fy)
            val py = transformedY(fx, fy)
            if (!px.isFinite() || !py.isFinite()) return
            left = minOf(left, px)
            right = maxOf(right, px)
            low = minOf(low, py)
            high = maxOf(high, py)
        }
        clipMinX = maxOf(clipMinX, left)
        clipMaxX = minOf(clipMaxX, right)
        clipMinY = maxOf(clipMinY, low)
        clipMaxY = minOf(clipMaxY, high)
    }

    private fun add(x: Float, y: Float, width: Float, height: Float, light: Float, kind: Byte) {
        val ink = kind != PdfShapes.PICTURE && light <= MAX_LIGHT
        val tint = kind != PdfShapes.PICTURE && !ink
        if ((ink && inks >= MAX_SHAPES) || (tint && tints >= MAX_TINTS) || count >= MAX_SHAPES + MAX_TINTS) {
            // Too many to keep one by one: the page is a drawing. Its ink says nothing about formulas any more.
            if (!tint) crowded = true
            if (x < spillLeft) spillLeft = x
            if (y < spillTop) spillTop = y
            if (x + width > spillRight) spillRight = x + width
            if (y + height > spillBottom) spillBottom = y + height
            return
        }
        if (ink) inks++ else if (tint) tints++
        if (count == tones.size) {
            boxes = boxes.copyOf(boxes.size * 2)
            tones = tones.copyOf(tones.size * 2)
            kinds = kinds.copyOf(kinds.size * 2)
        }
        boxes[4 * count] = x
        boxes[4 * count + 1] = y
        boxes[4 * count + 2] = width
        boxes[4 * count + 3] = height
        tones[count] = (light.coerceIn(0f, 1f) * 100f + 0.5f).toInt().toByte()
        kinds[count] = kind
        count++
    }

    private fun transformedX(x: Float, y: Float): Float {
        val m = engine.graphicsState.currentTransformationMatrix
        return x * m.scaleX + y * m.shearX + m.translateX
    }

    private fun transformedY(x: Float, y: Float): Float {
        val m = engine.graphicsState.currentTransformationMatrix
        return x * m.shearY + y * m.scaleY + m.translateY
    }

    // --- colours ---

    private fun device(operands: List<COSBase>, tone: Tone, space: Int) {
        tone.space = space
        tone.light = lightness(operands, space)
    }

    private fun space(operands: List<COSBase>, tone: Tone) {
        val name = operands.firstOrNull() as? COSName ?: return
        tone.space = spaces.getOrPut(name) { kindOf(name) }
        // Choosing a colour space also chooses its first colour: black, or, for a pattern, something that is not ink.
        tone.light = if (tone.space == PATTERN) PATTERN_LIGHT else 0f
    }

    private fun colour(operands: List<COSBase>, tone: Tone) {
        // A name among the numbers is a pattern (a hatching, a gradient): not ink of one colour.
        if (operands.lastOrNull() is COSName || tone.space == PATTERN) {
            tone.light = PATTERN_LIGHT
            return
        }
        tone.light = lightness(operands, tone.space)
    }

    private fun lightness(operands: List<COSBase>, space: Int): Float {
        val n = operands.count { it is COSNumber }
        fun at(i: Int): Float = (number(operands, i) ?: 0f).coerceIn(0f, 1f)
        return when {
            n == 0 -> 0f
            space == TINT -> {
                // Separation and DeviceN: each number is an amount of ink.
                var most = 0f
                for (i in 0 until n) most = maxOf(most, at(i))
                1f - most
            }
            space == LAB -> ((number(operands, 0) ?: 0f) / 100f).coerceIn(0f, 1f)
            space == INDEXED -> 0f
            n == 1 -> at(0)
            n == 3 -> 0.299f * at(0) + 0.587f * at(1) + 0.114f * at(2)
            n >= 4 -> (1f - at(3)) * (1f - (0.299f * at(0) + 0.587f * at(1) + 0.114f * at(2)))
            else -> at(0)
        }
    }

    /** The kind of a colour space, read from the page's own dictionary without building the colour space. */
    private fun kindOf(name: COSName): Int {
        when (name.name) {
            "DeviceGray", "G", "CalGray" -> return GRAY
            "DeviceRGB", "RGB", "CalRGB" -> return RGB
            "DeviceCMYK", "CMYK" -> return CMYK
            "Pattern" -> return PATTERN
        }
        var found = GRAY
        quietly {
            val all = resolve(engine.resources?.cosObject?.getDictionaryObject(COSName.COLORSPACE)) as? COSDictionary
            var entry = resolve(all?.getDictionaryObject(name))
            if (entry is COSArray) entry = resolve(entry.get(0))
            found =
                when ((entry as? COSName)?.name) {
                    "Separation", "DeviceN" -> TINT
                    "Pattern" -> PATTERN
                    "Lab" -> LAB
                    "Indexed", "I" -> INDEXED
                    "DeviceCMYK" -> CMYK
                    "DeviceRGB", "CalRGB" -> RGB
                    else -> GRAY
                }
        }
        return found
    }

    private fun resolve(base: COSBase?): COSBase? = if (base is COSObject) base.`object` else base

    private fun number(operands: List<COSBase>, index: Int): Float? = (operands.getOrNull(index) as? COSNumber)?.floatValue()

    private fun add(name: String, action: (List<COSBase>) -> Unit) {
        engine.addOperator(
            object : OperatorProcessor() {
                override fun getName(): String = name

                override fun process(operator: Operator, operands: MutableList<COSBase>) = quietly { action(operands) }
            },
        )
    }

    private inner class Wrapped(private val operatorName: String, private val inner: OperatorProcessor, private val before: () -> Unit) : OperatorProcessor() {
        override fun getName(): String = operatorName

        override fun process(operator: Operator, operands: MutableList<COSBase>) {
            quietly(before)
            inner.process(operator, operands)
        }
    }

    private inline fun quietly(action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            // A malformed operand or resource: this shape is not noted, the text goes on.
        }
    }

    private companion object {
        val IMAGE_MASK: COSName = COSName.getPDFName("ImageMask")

        /** The share of a page that the picture of a scanned sheet covers. */
        const val WHOLE_PAGE = 0.9f
        const val GRAY = 0
        const val RGB = 1
        const val CMYK = 2
        const val TINT = 3
        const val PATTERN = 4
        const val LAB = 5
        const val INDEXED = 6

        /** Beyond this many shapes in ink a page is a drawing (a map, a plot of thousands of points), and noting more would only cost memory. */
        const val MAX_SHAPES = 6000

        /** The most tinted shapes kept for one page: enough for the bars and the areas of any chart. */
        const val MAX_TINTS = 1500

        /** The lightest a shape may be and still be ink (0 black, 1 white): the grey of a secondary text, the colour of a link. */
        const val MAX_LIGHT = 0.62f

        /** The lightest a shape may be and still show on paper: beyond it, it is a white ground or a knock-out. */
        const val MAX_TINT = 0.965f

        /** A hatching or a gradient shows on paper, in no single colour: it counts as a tint. */
        const val PATTERN_LIGHT = 0.8f

        /** Stands for "nothing is painted": the path is only dropped, or only becomes the clipping. */
        const val NO_PAINT = 2f

        /** The tone given to the box of what was not kept one by one: a tint, so that it is never taken for the ink of a formula. */
        const val SPILL_TONE: Byte = 80

        /** Two points this close on one axis are on one horizontal or vertical edge. */
        const val SLANT = 0.05f
    }
}
