package dev.kobento.pdf2rc

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.creation.RemoteComposeWriter

/** A 2D affine map: x' = a x + c y + e, y' = b x + d y + f (PDF's order of its six numbers). */
class Aff(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun x(x: Float, y: Float) = a * x + c * y + e
    fun y(x: Float, y: Float) = b * x + d * y + f
    /** This map after [o]: (this ∘ o)(p) = this(o(p)). */
    fun after(o: Aff) = Aff(
        a * o.a + c * o.b, b * o.a + d * o.b,
        a * o.c + c * o.d, b * o.c + d * o.d,
        a * o.e + c * o.f + e, b * o.e + d * o.f + f,
    )
    /** How much it scales lengths, about (the root of its area's scale). */
    val stretch get() = Math.sqrt(Math.abs(a * d - b * c).toDouble()).toFloat()
}

/** A path being built, in RemoteCompose's own form (floats, each segment led by its kind and its start). */
class PathBuf {
    private var v = FloatArray(64)
    private var n = 0
    private var x = 0f
    private var y = 0f
    private var x0 = 0f
    private var y0 = 0f
    val empty get() = n == 0

    private fun put(vararg f: Float) {
        if (n + f.size > v.size) v = v.copyOf(maxOf(v.size * 2, n + f.size))
        for (a in f) v[n++] = a
    }

    fun moveTo(px: Float, py: Float) { put(PathData.MOVE_NAN, px, py); x = px; y = py; x0 = px; y0 = py }
    fun lineTo(px: Float, py: Float) { put(PathData.LINE_NAN, x, y, px, py); x = px; y = py }
    fun quadTo(x1: Float, y1: Float, px: Float, py: Float) { put(PathData.QUADRATIC_NAN, x, y, x1, y1, px, py); x = px; y = py }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, px: Float, py: Float) { put(PathData.CUBIC_NAN, x, y, x1, y1, x2, y2, px, py); x = px; y = py }
    fun close() { put(PathData.CLOSE_NAN); x = x0; y = y0 }
    fun reset() { n = 0 }
    fun floats(): FloatArray = v.copyOf(n)

    /** This path's floats with every point mapped by [m] (the kinds are NaNs: left as they are). */
    fun mapped(m: Aff): FloatArray {
        val out = v.copyOf(n)
        var i = 0
        while (i < n) {
            val points = when (out[i].toRawBits()) {
                PathData.MOVE_NAN.toRawBits() -> 1
                PathData.LINE_NAN.toRawBits() -> 2
                PathData.QUADRATIC_NAN.toRawBits() -> 3
                PathData.CUBIC_NAN.toRawBits() -> 4
                else -> 0
            }
            i++
            repeat(points) { val px = out[i]; val py = out[i + 1]; out[i] = m.x(px, py); out[i + 1] = m.y(px, py); i += 2 }
        }
        return out
    }
}

/** What a conversion met: how much it drew, and what it left out (it does not draw everything a PDF can hold). */
class Stats {
    var pages = 0
    var glyphs = 0
    var outlines = 0
    var paths = 0
    var images = 0
    /** Left out, by what it was (a gradient, a mask, a pattern…), counted. */
    val skipped = sortedMapOf<String, Int>()
    fun skip(what: String) { skipped[what] = (skipped[what] ?: 0) + 1 }
    override fun toString() = "$pages page(s): $glyphs glyphs ($outlines outlines), $paths paths, $images images" +
        if (skipped.isEmpty()) "" else "; left out: " + skipped.entries.joinToString { "${it.value} ${it.key}" }
}

/**
 * Writes a page's drawing as RemoteCompose operations. Text is its glyphs' outlines: each outline
 * is written once, in its font's own units, and drawn wherever the glyph stands, by a scale and a
 * move; glyphs that follow one another on a line share one scale (a run).
 */
class RcPage(private val w: RemoteComposeWriter, val stats: Stats) {
    private var color = 0
    private var style = -1
    private var width = -1f
    private var cap = -1
    private var join = -1
    private var painted = false
    /** Each glyph's outline, written once a document: its path's id, by its font and code. */
    private val outlines = HashMap<Any, HashMap<Int, Int>>()

    // The run being written: its matrix's scale and its baseline, and where its pen is.
    private var run = false
    private var ra = 0f
    private var rd = 0f
    private var rf = 0f
    private var pen = 0f

    /** A gradient: along a line ([r0] negative) or between two circles; its colours at [stops] (0 to 1). */
    class Gradient(val x0: Float, val y0: Float, val r0: Float, val x1: Float, val y1: Float, val r1: Float, val colors: IntArray, val stops: FloatArray)

    private var shaded = false

    /** Fills [path] with [g] (its points already the page's pixels). */
    fun fill(path: FloatArray, evenOdd: Boolean, g: Gradient) {
        end()
        val p = w.rcPaint.setColor(-0x1000000).setStyle(FILL)
        if (g.r0 < 0f) p.setLinearGradient(g.x0, g.y0, g.x1, g.y1, g.colors, g.stops, CLAMP)
        else p.setRadialGradient(g.x1, g.y1, g.r1.coerceAtLeast(0.01f), g.colors, g.stops, CLAMP)
        p.commit()
        painted = false
        shaded = true
        w.drawPath(w.addPathData(path, if (evenOdd) EVEN_ODD else WINDING))
        stats.paths++
    }

    private fun paint(argb: Int, st: Int, wd: Float = 0f, cp: Int = 0, jn: Int = 0) {
        if (shaded) { w.rcPaint.setShader(0); shaded = false; painted = false }
        if (painted && argb == color && st == style && (st == FILL || (wd == width && cp == cap && jn == join))) return
        val p = w.rcPaint.setColor(argb).setStyle(st)
        if (st == STROKE) p.setStrokeWidth(wd).setStrokeCap(cp).setStrokeJoin(jn)
        p.commit()
        painted = true; color = argb; style = st
        if (st == STROKE) { width = wd; cap = cp; join = jn }
    }

    fun fill(path: FloatArray, evenOdd: Boolean, argb: Int) {
        end()
        paint(argb, FILL)
        w.drawPath(w.addPathData(path, if (evenOdd) EVEN_ODD else WINDING))
        stats.paths++
    }

    fun stroke(path: FloatArray, argb: Int, width: Float, cap: Int, join: Int) {
        end()
        paint(argb, STROKE, width, cap, join)
        w.drawPath(w.addPathData(path))
        stats.paths++
    }

    /** The paint was set by someone else: set again at the next thing drawn. */
    fun forgetPaint() { end(); painted = false }

    fun clip(path: FloatArray, evenOdd: Boolean) { end(); w.addClipPath(w.addPathData(path, if (evenOdd) EVEN_ODD else WINDING)) }
    fun save() { end(); w.save() }
    fun restore() { end(); w.restore() }

    /** The id of [font]'s glyph [code]'s outline, written the first time ([outline] gives it then; null: it has none). */
    fun outline(font: Any, code: Int, outline: () -> FloatArray?): Int {
        val of = outlines.getOrPut(font) { HashMap() }
        of[code]?.let { return it }
        val path = outline()
        // (Before any run is open: a path is not defined inside one's save.)
        val id = if (path == null || path.isEmpty()) -1 else { end(); stats.outlines++; w.addPathData(path) }
        of[code] = id
        return id
    }

    /** Draws the outline [id] through [m] (its font's units to the page's pixels). */
    fun glyph(id: Int, m: Aff, argb: Int) {
        if (id < 0) return
        stats.glyphs++
        if (Math.abs(m.b) > 1e-4f * Math.abs(m.a) || Math.abs(m.c) > 1e-4f * Math.abs(m.d) || m.a == 0f || m.d == 0f) {
            // Turned or slanted: on its own, by a turn, a slant and a scale (m = move · turn · slant · scale).
            end()
            paint(argb, FILL)
            val sx = Math.hypot(m.a.toDouble(), m.b.toDouble()).toFloat()
            val turn = Math.atan2(m.b.toDouble(), m.a.toDouble())
            val cos = Math.cos(turn).toFloat()
            val sin = Math.sin(turn).toFloat()
            // What is left once the turn is undone: [sx, k; 0, sy].
            val k = cos * m.c + sin * m.d
            val sy = -sin * m.c + cos * m.d
            w.save()
            w.translate(m.e, m.f)
            w.rotate(Math.toDegrees(turn).toFloat())
            if (Math.abs(k) > 1e-6f * Math.abs(sy)) w.skew(k / sy, 0f)
            w.scale(sx, sy)
            w.drawPath(id)
            w.restore()
            return
        }
        if (!(run && argb == color && style == FILL && m.a == ra && m.d == rd && m.f == rf)) {
            end()
            paint(argb, FILL)
            w.save()
            w.translate(m.e, m.f)
            w.scale(m.a, m.d)
            run = true; ra = m.a; rd = m.d; rf = m.f; pen = m.e
        } else if (m.e != pen) {
            w.translate((m.e - pen) / ra, 0f)
            pen = m.e
        }
        w.drawPath(id)
    }

    /** A picture ([bytes]: a PNG or JPEG file's, [pw] by [ph] pixels) on the unit square as [m] maps it (its top at y = 1). */
    fun image(bytes: ByteArray, pw: Int, ph: Int, m: Aff, alpha: Float = 1f) {
        end()
        // (A picture is drawn with the paint's own opacity.)
        w.rcPaint.setColor((Math.round(alpha.coerceIn(0f, 1f) * 255) shl 24)).setStyle(FILL).commit()
        painted = false
        val id = w.addBitmap(pw, ph, bytes)
        stats.images++
        if (Math.abs(m.b) < 1e-4f * Math.abs(m.a) && Math.abs(m.c) < 1e-4f * Math.abs(m.d)) {
            // Upright: straight into its rectangle (its top is the unit square's y = 1).
            val x0 = m.e; val x1 = m.e + m.a; val top = m.f + m.d; val bottom = m.f
            if (x1 > x0 && bottom > top) { w.drawScaledBitmap(id, 0f, 0f, pw.toFloat(), ph.toFloat(), x0, top, x1, bottom, FILL_BOUNDS, 1f, null); return }
        }
        // Turned or mirrored: its pixels' own square mapped as the unit square is.
        val turn = Math.atan2(m.b.toDouble(), m.a.toDouble())
        val cos = Math.cos(turn).toFloat()
        val sin = Math.sin(turn).toFloat()
        val sx = Math.hypot(m.a.toDouble(), m.b.toDouble()).toFloat()
        val k = cos * m.c + sin * m.d
        val sy = -sin * m.c + cos * m.d
        w.save()
        w.translate(m.e, m.f)
        w.rotate(Math.toDegrees(turn).toFloat())
        if (Math.abs(k) > 1e-6f * Math.abs(sy)) w.skew(k / sy, 0f)
        w.scale(sx, sy)
        // (The unit square, its y up: the picture's rows run down from y = 1.)
        w.translate(0f, 1f)
        w.scale(1f / pw, -1f / ph)
        w.drawScaledBitmap(id, 0f, 0f, pw.toFloat(), ph.toFloat(), 0f, 0f, pw.toFloat(), ph.toFloat(), FILL_BOUNDS, 1f, null)
        w.restore()
    }

    /** Closes the run being written, if any. */
    fun end() { if (run) { w.restore(); run = false } }

    companion object {
        const val FILL = 0
        const val STROKE = 1
        const val WINDING = 0
        const val EVEN_ODD = 1
        const val CLAMP = 0
        /** A picture stretched to the rectangle it is given (ImageScaling.SCALE_FILL_BOUNDS). */
        const val FILL_BOUNDS = 6
    }
}
