package dev.kobento.pdf2rc

import androidx.compose.remote.core.RcPlatformServices
import androidx.compose.remote.creation.RemoteComposeWriter
import org.apache.pdfbox.contentstream.PDFGraphicsStreamEngine
import org.apache.pdfbox.cos.COSName
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.font.PDCIDFontType2
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDSimpleFont
import org.apache.pdfbox.pdmodel.font.PDTrueTypeFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDVectorFont
import org.apache.pdfbox.pdmodel.graphics.color.PDColor
import org.apache.pdfbox.pdmodel.graphics.form.PDTransparencyGroup
import org.apache.pdfbox.pdmodel.graphics.image.PDImage
import org.apache.pdfbox.pdmodel.graphics.pattern.PDShadingPattern
import org.apache.pdfbox.pdmodel.graphics.shading.PDShading
import org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType2
import org.apache.pdfbox.pdmodel.graphics.shading.PDShadingType3
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.util.Matrix
import org.apache.pdfbox.util.Vector

/**
 * PDF to RemoteCompose: a PDF's pages as drawing operations, not pictures of them. Shapes are
 * paths; text is its glyphs' outlines, taken from the PDF's own fonts (so it looks as it does in
 * the PDF, and stays sharp at any size); pictures are carried as they are.
 *
 * Not drawn (counted in [Stats.skipped]): gradients other than along a line or between circles,
 * tiled patterns (filled grey), masks (stencil and soft), blend modes, dashes (drawn solid), and
 * text that is only a clip.
 */
object Pdf2Rc {
    /** How many colours a gradient is given as. */
    private const val STOPS = 9

    /** Where a page stands in a document of several: its top, and its size, in pixels. */
    class Placed(val top: Float, val width: Float, val height: Float)

    class Result(val bytes: ByteArray, val width: Int, val height: Int, val pages: List<Placed>, val stats: Stats)

    /**
     * A document of [pdf]'s pages (at most [maxPages], from [first]), one under the other,
     * [width] pixels across with [gap] pixels between two, each on white.
     */
    fun convert(pdf: PDDocument, width: Int, first: Int = 0, maxPages: Int = 50, gap: Int = 16, back: Int = 0xFF2A2D34.toInt()): Result {
        val stats = Stats()
        val last = minOf(pdf.numberOfPages, first + maxPages)
        val sizes = (first until last).map { size(pdf.getPage(it)) }
        var height = 0f
        val placed = sizes.map { (pw, ph) -> val k = width / pw; Placed(height, width.toFloat(), ph * k).also { height += ph * k + gap } }
        val total = Math.ceil((height - gap).coerceAtLeast(1f).toDouble()).toInt()
        val w = RemoteComposeWriter(width, total, "PDF", Services)
        w.rcPaint.setColor(back).setStyle(RcPage.FILL).commit()
        w.drawRect(0f, 0f, width.toFloat(), total.toFloat())
        val out = RcPage(w, stats)
        for ((i, p) in placed.withIndex()) page(w, out, pdf.getPage(first + i), 0f, p.top, p.width)
        return Result(w.encodeToByteArray(), width, total, placed, stats)
    }

    /** A page's size as it is shown (its crop box, turned as the page says), in points. */
    fun size(page: PDPage): Pair<Float, Float> {
        val box = page.cropBox
        return if (page.rotation % 180 == 0) box.width to box.height else box.height to box.width
    }

    /** Draws [page] with [w], on white, its top left at ([x], [y]) and [width] pixels across. */
    fun page(w: RemoteComposeWriter, out: RcPage, page: PDPage, x: Float, y: Float, width: Float) {
        val box = page.cropBox
        val (pw, ph) = size(page)
        val k = width / pw
        // The page's own space (points, y up, its crop box's corner anywhere) to pixels, y down, turned as it says.
        val base = Aff(1f, 0f, 0f, 1f, -box.lowerLeftX, -box.lowerLeftY)
        val turned = when (((page.rotation % 360) + 360) % 360) {
            90 -> Aff(0f, -1f, 1f, 0f, 0f, box.width)
            180 -> Aff(-1f, 0f, 0f, -1f, box.width, box.height)
            270 -> Aff(0f, 1f, -1f, 0f, box.height, 0f)
            else -> Aff(1f, 0f, 0f, 1f, 0f, 0f)
        }
        val toPixels = Aff(k, 0f, 0f, -k, x, y + ph * k).after(turned).after(base)
        out.end()
        w.save()
        w.clipRect(x, y, x + width, y + ph * k)
        w.rcPaint.setColor(-1).setStyle(RcPage.FILL).commit()
        w.drawRect(x, y, x + width, y + ph * k)
        // (The paint was set behind the page writer's back: it sets its own before it draws.)
        out.forgetPaint()
        val engine = Engine(page, out, toPixels)
        try {
            engine.processPage(page)
        } catch (e: Exception) {
            out.stats.skip("of a page's end (${e.javaClass.simpleName})")
        }
        engine.close()
        w.restore()
        out.stats.pages++
    }

    /** Encoded pictures and float paths are given as they are: nothing of the platform's is asked. */
    internal val services: RcPlatformServices get() = Services

    private object Services : RcPlatformServices {
        override fun imageToByteArray(image: Any): ByteArray? = image as? ByteArray
        override fun getImageWidth(image: Any) = 0
        override fun getImageHeight(image: Any) = 0
        override fun isAlpha8Image(image: Any) = false
        override fun pathToFloatArray(path: Any): FloatArray? = path as? FloatArray
        override fun parsePath(pathData: String): Any = throw UnsupportedOperationException("paths are given as floats")
        override fun log(category: RcPlatformServices.LogCategory, message: String) {}
    }

    /** PDFBox walks the page's content and tells what to draw; this draws it. */
    private class Engine(page: PDPage, private val rc: RcPage, private val toPixels: Aff) : PDFGraphicsStreamEngine(page) {
        private val stats = rc.stats
        private val path = PathBuf()
        private var clip: Boolean? = null
        private var x = 0f
        private var y = 0f
        private var depth = 0
        /** The opacity of the groups being drawn, multiplied. */
        private var group = 1.0

        fun close() { rc.end(); while (depth > 0) { rc.restore(); depth-- } }

        override fun moveTo(x: Float, y: Float) { path.moveTo(toPixels.x(x, y), toPixels.y(x, y)); this.x = x; this.y = y }
        override fun lineTo(x: Float, y: Float) { path.lineTo(toPixels.x(x, y), toPixels.y(x, y)); this.x = x; this.y = y }
        override fun curveTo(x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
            path.cubicTo(toPixels.x(x1, y1), toPixels.y(x1, y1), toPixels.x(x2, y2), toPixels.y(x2, y2), toPixels.x(x3, y3), toPixels.y(x3, y3))
            x = x3; y = y3
        }
        override fun appendRectangle(p0: Pt, p1: Pt, p2: Pt, p3: Pt) {
            moveTo(Platform.x(p0), Platform.y(p0)); lineTo(Platform.x(p1), Platform.y(p1)); lineTo(Platform.x(p2), Platform.y(p2)); lineTo(Platform.x(p3), Platform.y(p3)); closePath()
        }
        override fun getCurrentPoint(): Pt = Platform.pt(x, y)
        override fun closePath() { path.close() }
        override fun clip(windingRule: Wind) { clip = Platform.evenOdd(windingRule) }

        /** The path is done with: it becomes the clip if it was to, and is forgotten. */
        private fun done() {
            clip?.let { if (!path.empty) rc.clip(path.floats(), it) }
            clip = null
            path.reset()
        }

        override fun endPath() = done()
        override fun strokePath() { stroke(); done() }
        override fun fillPath(windingRule: Wind) { fill(windingRule); done() }
        override fun fillAndStrokePath(windingRule: Wind) { fill(windingRule); stroke(); done() }

        private fun fill(windingRule: Wind) {
            if (path.empty) return
            val gs = graphicsState
            val color = gs.nonStrokingColor
            // A pattern that is a gradient: the gradient, through the pattern's own matrix.
            if (color?.patternName != null) try {
                val pattern = resources.getPattern(color.patternName) as? PDShadingPattern
                val g = pattern?.shading?.let { gradient(it, toPixels.after(aff(initialMatrix)).after(aff(pattern.matrix))) }
                if (g != null) { rc.fill(path.floats(), Platform.evenOdd(windingRule), g); return }
            } catch (e: Exception) {
            }
            rc.fill(path.floats(), Platform.evenOdd(windingRule), argb(color, gs.nonStrokeAlphaConstant))
        }

        /** [shading] as a gradient of [STOPS] colours, its points mapped by [m]; null if it is not along a line or between circles. */
        private fun gradient(shading: PDShading, m: Aff): RcPage.Gradient? {
            val s = shading as? PDShadingType2 ?: return null
            val c = s.coords?.toFloatArray() ?: return null
            val radial = shading is PDShadingType3
            if (c.size < (if (radial) 6 else 4)) return null
            val domain = s.domain?.toFloatArray()?.takeIf { it.size >= 2 } ?: floatArrayOf(0f, 1f)
            val colors = IntArray(STOPS)
            val stops = FloatArray(STOPS)
            for (i in 0 until STOPS) {
                val t = i / (STOPS - 1f)
                val rgb = s.colorSpace.toRGB(s.evalFunction(domain[0] + t * (domain[1] - domain[0])))
                colors[i] = 0xFF shl 24 or (Math.round(rgb[0] * 255) shl 16) or (Math.round(rgb[1] * 255) shl 8) or Math.round(rgb[2] * 255)
                stops[i] = t
            }
            return if (radial) RcPage.Gradient(m.x(c[0], c[1]), m.y(c[0], c[1]), c[2] * m.stretch, m.x(c[3], c[4]), m.y(c[3], c[4]), c[5] * m.stretch, colors, stops)
            else RcPage.Gradient(m.x(c[0], c[1]), m.y(c[0], c[1]), -1f, m.x(c[2], c[3]), m.y(c[2], c[3]), 0f, colors, stops)
        }

        private fun stroke() {
            if (path.empty) return
            val gs = graphicsState
            if (gs.lineDashPattern?.dashArray?.isNotEmpty() == true) stats.skip("dashes (drawn solid)")
            // Its width, as the page's matrix and ours scale it; never thinner than a hairline.
            val width = (gs.lineWidth * aff(gs.currentTransformationMatrix).stretch * toPixels.stretch).coerceAtLeast(0.5f)
            rc.stroke(path.floats(), argb(gs.strokingColor, gs.alphaConstant), width, ordinal(gs.lineCap), ordinal(gs.lineJoin))
        }

        private fun argb(color: PDColor?, alpha: Double): Int {
            val rgb = try {
                if (color == null || color.colorSpace == null || color.components.isEmpty()) { if (color?.patternName != null) { stats.skip("patterns (filled grey)"); 0x808080 } else 0 }
                else color.toRGB()
            } catch (e: Exception) {
                stats.skip("colours not understood (drawn grey)"); 0x808080
            }
            return (Math.round((alpha * group).coerceIn(0.0, 1.0) * 255).toInt() shl 24) or (rgb and 0xFFFFFF)
        }

        /** The gradient itself, over all the clip lets through: the page, clipped as it is. */
        override fun shadingFill(shadingName: COSName) {
            val g = try { resources.getShading(shadingName)?.let { gradient(it, toPixels.after(aff(graphicsState.currentTransformationMatrix))) } } catch (e: Exception) { null }
            if (g == null) { stats.skip("gradients not along a line or between circles"); return }
            val all = PathBuf().apply { moveTo(-1e5f, -1e5f); lineTo(1e5f, -1e5f); lineTo(1e5f, 1e5f); lineTo(-1e5f, 1e5f); close() }
            rc.fill(all.floats(), false, g)
        }

        override fun drawImage(pdImage: PDImage) {
            if (pdImage.isStencil) { stats.skip("masks (stencil pictures)"); return }
            val m = toPixels.after(aff(graphicsState.currentTransformationMatrix))
            try {
                val x = pdImage as? PDImageXObject
                // A JPEG in RGB or grey with no mask: its file's bytes, as they are.
                val plain = x != null && pdImage.suffix == "jpg" && x.cosObject.getDictionaryObject(COSName.SMASK) == null && x.cosObject.getDictionaryObject(COSName.MASK) == null &&
                    pdImage.colorSpace.numberOfComponents.let { it == 3 || it == 1 } && x.cosObject.getDictionaryObject(COSName.DECODE) == null
                if (plain) {
                    val bytes = pdImage.createInputStream(listOf(COSName.DCT_DECODE.name)).use { it.readBytes() }
                    rc.image(bytes, pdImage.width, pdImage.height, m, (graphicsState.nonStrokeAlphaConstant * group).toFloat())
                    return
                }
                val png = Platform.png(pdImage) ?: run { stats.skip("pictures not read"); return }
                rc.image(png.first, png.second, png.third, m, (graphicsState.nonStrokeAlphaConstant * group).toFloat())
            } catch (e: Exception) {
                stats.skip("pictures not read")
            }
        }

        override fun showFontGlyph(textRenderingMatrix: Matrix, font: PDFont, code: Int, unicode: String?, displacement: Vector) {
            val gs = graphicsState
            val mode = gs.textState.renderingMode
            if (!mode.isFill && !mode.isStroke) { if (mode.isClip) stats.skip("text used as a clip"); return } // invisible: a scan's text layer
            val id = rc.outline(font, code) {
                try {
                    when (font) {
                        // By its code where the font goes by codes; by its name (as its encoding names the code) otherwise.
                        is PDVectorFont -> font.getPath(code)
                        is PDSimpleFont -> font.getPath(font.encoding?.getName(code) ?: ".notdef")
                        else -> { stats.skip("glyphs of fonts without outlines (${font.javaClass.simpleName})"); null }
                    }?.let { Platform.outline(it).floats() }
                } catch (e: Exception) { stats.skip("glyphs not read"); null }
            }
            // Its font's units to text space: the font's matrix; a TrueType outline is in its own units an em.
            val fm = aff(font.fontMatrix)
            val k = unitsPerEm(font).let { if (it > 0 && it != 1000) 1000f / it else 1f }
            val glyph = Aff(fm.a * k, fm.b * k, fm.c * k, fm.d * k, fm.e, fm.f)
            val m = toPixels.after(aff(textRenderingMatrix)).after(glyph)
            // (Text only stroked is filled: an outline of an outline is rarely what shows.)
            rc.glyph(id, m, argb(if (mode.isFill) gs.nonStrokingColor else gs.strokingColor, if (mode.isFill) gs.nonStrokeAlphaConstant else gs.alphaConstant))
        }

        private val ems = HashMap<PDFont, Int>()
        private fun unitsPerEm(font: PDFont): Int = ems.getOrPut(font) {
            try {
                when (font) {
                    is PDTrueTypeFont -> font.trueTypeFont.unitsPerEm
                    is PDType0Font -> (font.descendantFont as? PDCIDFontType2)?.trueTypeFont?.takeIf { it.tableMap.containsKey("glyf") }?.unitsPerEm ?: 0
                    else -> 0
                }
            } catch (e: Exception) { 0 }
        }

        /** A group drawn as one, with an opacity: each thing in it is given it (where they overlap, they show through one another). */
        override fun showTransparencyGroup(form: PDTransparencyGroup) {
            val before = group
            group *= graphicsState.nonStrokeAlphaConstant
            if (graphicsState.softMask != null) stats.skip("masks (soft)")
            try { super.showTransparencyGroup(form) } finally { group = before }
        }

        override fun saveGraphicsState() { super.saveGraphicsState(); rc.save(); depth++ }
        override fun restoreGraphicsState() { super.restoreGraphicsState(); if (depth > 0) { rc.restore(); depth-- } }

        /** A line's cap or join as its number in PDF (PDFBox gives the number; PdfBox-Android, Android's own name for it, in the same order). */
        private fun ordinal(v: Any?): Int = when (v) { is Int -> v; is Enum<*> -> v.ordinal; else -> 0 }.coerceIn(0, 2)

        private fun aff(m: Matrix) = Aff(m.scaleX, m.shearY, m.shearX, m.scaleY, m.translateX, m.translateY)
    }
}
