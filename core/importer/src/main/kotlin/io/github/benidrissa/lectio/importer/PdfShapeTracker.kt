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
import io.github.benidrissa.lectio.model.PdfShapes
import kotlin.math.abs

/**
 * Notes what a page draws in ink besides its text while the text is being read: the box and the tone of every dark path that is
 * filled or stroked, and the box of every picture. A book that draws its formulas as shapes (the web-to-PDF tools do) leaves no other trace of them.
 *
 * It rides on the text reader's own pass over the page: no second reading, no path is built, no picture is decoded and nothing here
 * throws, so the text comes out exactly as it did without it.
 */
internal class PdfShapeTracker(private val engine: PDFStreamEngine) {
    private var boxes = FloatArray(4 * 128)
    private var tones = ByteArray(128)
    private var kinds = ByteArray(128)
    private var count = 0
    private var overflow = false
    private var active = false

    private var originX = 0f
    private var originY = 0f
    private var pageHeight = 0f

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
        add("n") { reset() }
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
        engine.addOperator(Wrapped("q", save, before = { saved.add(fill.copy()); saved.add(stroke.copy()) }))
        engine.addOperator(
            Wrapped("Q", restore, before = {
                if (saved.size >= 2) {
                    stroke = saved.removeAt(saved.size - 1)
                    fill = saved.removeAt(saved.size - 1)
                }
            }),
        )
        engine.addOperator(
            object : OperatorProcessor() {
                override fun getName(): String = "Do"

                override fun process(operator: Operator, operands: MutableList<COSBase>) {
                    val keptFill = fill.copy()
                    val keptStroke = stroke.copy()
                    val depth = saved.size
                    quietly { picture(operands) }
                    try {
                        draw.process(operator, operands)
                    } finally {
                        // A form has a graphics state of its own: what it set is gone when it ends.
                        fill = keptFill
                        stroke = keptStroke
                        while (saved.size > depth) saved.removeAt(saved.size - 1)
                    }
                }
            },
        )
    }

    /** Starts a page. A page that is turned has its boxes left out: its text is read turned, and nothing would line up. */
    fun begin(page: PDPage?) {
        count = 0
        overflow = false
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
            active = page.rotation % 360 == 0 && pageHeight > 0f
        }
    }

    /** What the page drew. Nothing for a page that is one big drawing: its thousands of strokes say nothing about formulas. */
    fun end(): PdfShapes {
        active = false
        if (count == 0 || overflow) return PdfShapes.NONE
        return PdfShapes(boxes.copyOf(4 * count), tones.copyOf(count), kinds.copyOf(count))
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
        // Only ink is kept. Tinted boxes, white grounds and shadows are most of what a page paints, and say nothing of a formula.
        if (active && light <= MAX_LIGHT && minX <= maxX && minY <= maxY) {
            add(minX - originX, pageHeight - (maxY - originY), maxX - minX, maxY - minY, light, if (straight) PdfShapes.BOX else PdfShapes.PATH)
        }
        reset()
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

    private fun picture(operands: List<COSBase>) {
        if (!active) return
        val name = operands.firstOrNull() as? COSName ?: return
        if (engine.resources?.isImageXObject(name) != true) return
        // A picture fills the unit square of the matrix in force.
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
        add(left - originX, pageHeight - (high - originY), right - left, high - low, 1f, PdfShapes.PICTURE)
    }

    private fun add(x: Float, y: Float, width: Float, height: Float, light: Float, kind: Byte) {
        if (count >= MAX_SHAPES) {
            overflow = true
            return
        }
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
        // Choosing a colour space also chooses its first colour: black, or "no ink" for a pattern.
        tone.light = if (tone.space == PATTERN) 1f else 0f
    }

    private fun colour(operands: List<COSBase>, tone: Tone) {
        // A name among the numbers is a pattern (a hatching, a gradient): not ink of one colour.
        if (operands.lastOrNull() is COSName || tone.space == PATTERN) {
            tone.light = 1f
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
        const val GRAY = 0
        const val RGB = 1
        const val CMYK = 2
        const val TINT = 3
        const val PATTERN = 4
        const val LAB = 5
        const val INDEXED = 6

        /** Beyond this many shapes a page is a drawing (a map, a plot of thousands of points), and noting more would only cost memory. */
        const val MAX_SHAPES = 6000

        /** The lightest a shape may be and still be ink (0 black, 1 white): the grey of a secondary text, the colour of a link. */
        const val MAX_LIGHT = 0.62f

        /** Two points this close on one axis are on one horizontal or vertical edge. */
        const val SLANT = 0.05f
    }
}
