package dev.kobento.svg

import androidx.compose.remote.core.operations.PathData
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A 2D affine map, SVG's matrix(a b c d e f): x' = a x + c y + e, y' = b x + d y + f. */
data class Aff(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float) {
    fun x(x: Float, y: Float) = a * x + c * y + e
    fun y(x: Float, y: Float) = b * x + d * y + f
    /** This map after [o]: (this · o)(p) = this(o(p)). */
    fun times(o: Aff) = Aff(
        a * o.a + c * o.b, b * o.a + d * o.b,
        a * o.c + c * o.d, b * o.c + d * o.d,
        a * o.e + c * o.f + e, b * o.e + d * o.f + f,
    )
    val det get() = a * d - b * c
    fun inverse(): Aff? {
        val k = det
        if (abs(k) < 1e-12f || !k.isFinite()) return null
        return Aff(d / k, -b / k, -c / k, a / k, (c * f - d * e) / k, (b * e - a * f) / k)
    }
    val isIdentity get() = a == 1f && b == 0f && c == 0f && d == 1f && e == 0f && f == 0f
    /** Turns and an even scale only (lengths all scaled alike): a circle stays a circle. */
    val isSimilar get() = abs(a - d) <= 1e-4f * (abs(a) + abs(d) + 1e-6f) && abs(b + c) <= 1e-4f * (abs(b) + abs(c) + abs(a) + 1e-6f) ||
        abs(a + d) <= 1e-4f * (abs(a) + abs(d) + 1e-6f) && abs(b - c) <= 1e-4f * (abs(b) + abs(c) + abs(a) + 1e-6f)
    /** How much it scales lengths, about (the root of its area's scale). */
    val stretch get() = sqrt(abs(det))
    val finite get() = a.isFinite() && b.isFinite() && c.isFinite() && d.isFinite() && e.isFinite() && f.isFinite()

    companion object {
        val ID = Aff(1f, 0f, 0f, 1f, 0f, 0f)
        fun translate(x: Float, y: Float) = Aff(1f, 0f, 0f, 1f, x, y)
        fun scale(x: Float, y: Float) = Aff(x, 0f, 0f, y, 0f, 0f)
        fun rotate(deg: Float): Aff { val r = deg * PI / 180; val c = cos(r).toFloat(); val s = sin(r).toFloat(); return Aff(c, s, -s, c, 0f, 0f) }
        fun skewX(deg: Float) = Aff(1f, 0f, tan(deg * PI / 180).toFloat(), 1f, 0f, 0f)
        fun skewY(deg: Float) = Aff(1f, tan(deg * PI / 180).toFloat(), 0f, 1f, 0f, 0f)
    }
}

/** A box: left, top, right, bottom. */
data class Box(val l: Float, val t: Float, val r: Float, val b: Float) {
    val w get() = r - l
    val h get() = b - t
}

/**
 * A path in RemoteCompose's own form (floats, each segment led by its kind and its start), built
 * with absolute points; its box kept (its points', control points included: a little more than its
 * outline's, as browsers too take for a gradient's box only when curves bulge past their ends).
 */
class PathBuf {
    private var v = FloatArray(32)
    private var n = 0
    var x = 0f; private set
    var y = 0f; private set
    private var x0 = 0f
    private var y0 = 0f
    private var open = false
    private var l = Float.POSITIVE_INFINITY
    private var t = Float.POSITIVE_INFINITY
    private var r = Float.NEGATIVE_INFINITY
    private var bt = Float.NEGATIVE_INFINITY
    val empty get() = n == 0
    val size get() = n

    private fun put(f: Float) { if (n == v.size) v = v.copyOf(v.size * 2); v[n++] = f }
    private fun see(px: Float, py: Float) { l = min(l, px); t = min(t, py); r = max(r, px); bt = max(bt, py) }

    fun moveTo(px: Float, py: Float) { put(PathData.MOVE_NAN); put(px); put(py); x = px; y = py; x0 = px; y0 = py; open = true; see(px, py) }
    private fun start() { if (!open) moveTo(x, y) }
    fun lineTo(px: Float, py: Float) { start(); put(PathData.LINE_NAN); put(x); put(y); put(px); put(py); x = px; y = py; see(px, py) }
    fun quadTo(x1: Float, y1: Float, px: Float, py: Float) {
        start()
        put(PathData.QUADRATIC_NAN); put(x); put(y); put(x1); put(y1); put(px); put(py)
        quadBox(x, y, x1, y1, px, py)
        x = px; y = py
    }
    fun cubicTo(x1: Float, y1: Float, x2: Float, y2: Float, px: Float, py: Float) {
        start()
        put(PathData.CUBIC_NAN); put(x); put(y); put(x1); put(y1); put(x2); put(y2); put(px); put(py)
        cubicBox(x, y, x1, y1, x2, y2, px, py)
        x = px; y = py
    }
    fun close() { if (open) { put(PathData.CLOSE_NAN); x = x0; y = y0; open = false } }

    /** Its box: its outline's (curves by their extremes); null when it has no point. */
    fun box(): Box? = if (l > r) null else Box(l, t, r, bt)

    fun floats(): FloatArray = v.copyOf(n)

    private fun quadBox(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float) {
        see(x2, y2)
        fun ext(a: Float, b: Float, c: Float, put: (Float) -> Unit) {
            val den = a - 2 * b + c
            if (den != 0f) { val s = (a - b) / den; if (s > 0f && s < 1f) put((1 - s) * (1 - s) * a + 2 * (1 - s) * s * b + s * s * c) }
        }
        ext(x0, x1, x2) { l = min(l, it); r = max(r, it) }
        ext(y0, y1, y2) { t = min(t, it); bt = max(bt, it) }
    }

    private fun cubicBox(x0: Float, y0: Float, x1: Float, y1: Float, x2: Float, y2: Float, x3: Float, y3: Float) {
        see(x3, y3)
        fun roots(p0: Float, p1: Float, p2: Float, p3: Float, put: (Float) -> Unit) {
            // (B'(s) = 3[(p1-p0)(1-s)² + 2(p2-p1)(1-s)s + (p3-p2)s²]: its zeros between the ends.)
            val a = -p0 + 3 * p1 - 3 * p2 + p3
            val b = 2 * (p0 - 2 * p1 + p2)
            val c = p1 - p0
            fun at(s: Float) { if (s > 0f && s < 1f) { val m = 1 - s; put(m * m * m * p0 + 3 * m * m * s * p1 + 3 * m * s * s * p2 + s * s * s * p3) } }
            if (abs(a) < 1e-9f) { if (abs(b) > 1e-9f) at(-c / b); return }
            val disc = b * b - 4 * a * c
            if (disc < 0) return
            val q = sqrt(disc)
            at((-b + q) / (2 * a)); at((-b - q) / (2 * a))
        }
        roots(x0, x1, x2, x3) { l = min(l, it); r = max(r, it) }
        roots(y0, y1, y2, y3) { t = min(t, it); bt = max(bt, it) }
    }

    companion object {
        /** [p]'s floats with every point mapped by [m] (the kinds are NaNs: left as they are). */
        fun mapped(p: FloatArray, m: Aff): FloatArray {
            val out = p.copyOf()
            var i = 0
            while (i < out.size) {
                val points = when (out[i].toRawBits()) {
                    PathData.MOVE_NAN.toRawBits() -> 1
                    PathData.LINE_NAN.toRawBits() -> 2
                    PathData.QUADRATIC_NAN.toRawBits() -> 3
                    PathData.CUBIC_NAN.toRawBits() -> 4
                    else -> 0
                }
                i++
                repeat(points) { if (i + 1 < out.size) { val px = out[i]; val py = out[i + 1]; out[i] = m.x(px, py); out[i + 1] = m.y(px, py) }; i += 2 }
            }
            return out
        }

        /** The box of [p] (its points', control points included); null when none. */
        fun bounds(p: FloatArray): Box? {
            var l = Float.POSITIVE_INFINITY; var t = Float.POSITIVE_INFINITY; var r = Float.NEGATIVE_INFINITY; var b = Float.NEGATIVE_INFINITY
            var i = 0
            while (i < p.size) {
                if (p[i].isNaN()) { i++; continue }
                if (i + 1 < p.size) { l = min(l, p[i]); r = max(r, p[i]); t = min(t, p[i + 1]); b = max(b, p[i + 1]) }
                i += 2
            }
            return if (l > r) null else Box(l, t, r, b)
        }
    }
}

/** SVG's shapes and path data, made [PathBuf]s. */
object Shapes {
    private const val K = 0.5522848f // (a quarter circle's control points, as a part of its radius)

    fun rect(x: Float, y: Float, w: Float, h: Float, rx0: Float, ry0: Float): PathBuf {
        val p = PathBuf()
        val rx = min(rx0, w / 2); val ry = min(ry0, h / 2)
        if (rx <= 0f || ry <= 0f) { p.moveTo(x, y); p.lineTo(x + w, y); p.lineTo(x + w, y + h); p.lineTo(x, y + h); p.close(); return p }
        val kx = rx * K; val ky = ry * K
        p.moveTo(x + rx, y)
        p.lineTo(x + w - rx, y); p.cubicTo(x + w - rx + kx, y, x + w, y + ry - ky, x + w, y + ry)
        p.lineTo(x + w, y + h - ry); p.cubicTo(x + w, y + h - ry + ky, x + w - rx + kx, y + h, x + w - rx, y + h)
        p.lineTo(x + rx, y + h); p.cubicTo(x + rx - kx, y + h, x, y + h - ry + ky, x, y + h - ry)
        p.lineTo(x, y + ry); p.cubicTo(x, y + ry - ky, x + rx - kx, y, x + rx, y)
        p.close()
        return p
    }

    fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float): PathBuf {
        val p = PathBuf()
        val kx = rx * K; val ky = ry * K
        p.moveTo(cx + rx, cy)
        p.cubicTo(cx + rx, cy + ky, cx + kx, cy + ry, cx, cy + ry)
        p.cubicTo(cx - kx, cy + ry, cx - rx, cy + ky, cx - rx, cy)
        p.cubicTo(cx - rx, cy - ky, cx - kx, cy - ry, cx, cy - ry)
        p.cubicTo(cx + kx, cy - ry, cx + rx, cy - ky, cx + rx, cy)
        p.close()
        return p
    }

    fun poly(pts: FloatArray, closed: Boolean): PathBuf? {
        if (pts.size < 2) return null
        val p = PathBuf()
        p.moveTo(pts[0], pts[1])
        var k = 2
        while (k + 1 < pts.size) { p.lineTo(pts[k], pts[k + 1]); k += 2 }
        if (closed) p.close()
        return p
    }

    /**
     * Path data ("M10 10 L20 20 A…") as a path: every command, relative and absolute, arcs made
     * cubic curves. An error stops it where it is, the rest drawn as far as it went (as SVG says).
     */
    fun path(d: String): PathBuf? {
        val p = PathBuf()
        val s = Scan(d)
        var cmd = ' '
        var x = 0f; var y = 0f; var sx = 0f; var sy = 0f
        var cx = 0f; var cy = 0f
        var last = ' '
        s.spaces()
        while (!s.end()) {
            val c = s.peek()
            if (c.isLetter()) { cmd = c; s.next() } else if (cmd == ' ' || cmd == 'Z' || cmd == 'z') break
            if (p.empty && cmd != 'M' && cmd != 'm') break
            val rel = cmd.isLowerCase()
            val ox = if (rel) x else 0f
            val oy = if (rel) y else 0f
            try {
                when (cmd.uppercaseChar()) {
                    'M' -> { x = ox + s.num(); y = oy + s.num(); p.moveTo(x, y); sx = x; sy = y; cmd = if (rel) 'l' else 'L' }
                    'L' -> { x = ox + s.num(); y = oy + s.num(); p.lineTo(x, y) }
                    'H' -> { x = ox + s.num(); p.lineTo(x, y) }
                    'V' -> { y = oy + s.num(); p.lineTo(x, y) }
                    'C' -> { val x1 = ox + s.num(); val y1 = oy + s.num(); cx = ox + s.num(); cy = oy + s.num(); x = ox + s.num(); y = oy + s.num(); p.cubicTo(x1, y1, cx, cy, x, y) }
                    'S' -> {
                        val x1: Float; val y1: Float
                        if (last.uppercaseChar() in "CS") { x1 = 2 * x - cx; y1 = 2 * y - cy } else { x1 = x; y1 = y }
                        cx = ox + s.num(); cy = oy + s.num(); x = ox + s.num(); y = oy + s.num(); p.cubicTo(x1, y1, cx, cy, x, y)
                    }
                    'Q' -> { cx = ox + s.num(); cy = oy + s.num(); x = ox + s.num(); y = oy + s.num(); p.quadTo(cx, cy, x, y) }
                    'T' -> {
                        if (last.uppercaseChar() in "QT") { cx = 2 * x - cx; cy = 2 * y - cy } else { cx = x; cy = y }
                        x = ox + s.num(); y = oy + s.num(); p.quadTo(cx, cy, x, y)
                    }
                    'A' -> {
                        val rx = abs(s.num()); val ry = abs(s.num()); val rot = s.num()
                        val large = s.flag(); val sweep = s.flag()
                        val nx = ox + s.num(); val ny = oy + s.num()
                        arc(p, x, y, rx, ry, rot, large, sweep, nx, ny)
                        x = nx; y = ny
                    }
                    'Z' -> { p.close(); x = sx; y = sy }
                    else -> break
                }
            } catch (e: NumberFormatException) { break }
            last = cmd
            s.spaces()
        }
        return if (p.empty) null else p
    }

    /** An elliptical arc from (x0, y0) to (x, y), as SVG says one, added to [p] as cubic curves. */
    fun arc(p: PathBuf, x0f: Float, y0f: Float, rx0: Float, ry0: Float, deg: Float, large: Boolean, sweep: Boolean, xf: Float, yf: Float) {
        if (x0f == xf && y0f == yf) return
        if (rx0 == 0f || ry0 == 0f) { p.lineTo(xf, yf); return }
        val x0 = x0f.toDouble(); val y0 = y0f.toDouble(); val x = xf.toDouble(); val y = yf.toDouble()
        val phi = (deg % 360) * PI / 180
        val cosP = cos(phi); val sinP = sin(phi)
        val dx = (x0 - x) / 2; val dy = (y0 - y) / 2
        val x1 = cosP * dx + sinP * dy
        val y1 = -sinP * dx + cosP * dy
        var rx = rx0.toDouble(); var ry = ry0.toDouble()
        val lambda = (x1 * x1) / (rx * rx) + (y1 * y1) / (ry * ry)
        if (lambda > 1) { val k = sqrt(lambda); rx *= k; ry *= k }
        val sign = if (large == sweep) -1.0 else 1.0
        val num = rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1
        val den = rx * rx * y1 * y1 + ry * ry * x1 * x1
        val coef = if (den == 0.0) 0.0 else sign * sqrt(max(0.0, num / den))
        val cxp = coef * (rx * y1 / ry)
        val cyp = coef * -(ry * x1 / rx)
        val cx = cosP * cxp - sinP * cyp + (x0 + x) / 2
        val cy = sinP * cxp + cosP * cyp + (y0 + y) / 2
        fun angle(ux: Double, uy: Double, vx: Double, vy: Double): Double {
            val dot = ux * vx + uy * vy
            val len = hypot(ux, uy) * hypot(vx, vy)
            val a = acos((dot / len).coerceIn(-1.0, 1.0))
            return if (ux * vy - uy * vx < 0) -a else a
        }
        val t1 = angle(1.0, 0.0, (x1 - cxp) / rx, (y1 - cyp) / ry)
        var dt = angle((x1 - cxp) / rx, (y1 - cyp) / ry, (-x1 - cxp) / rx, (-y1 - cyp) / ry)
        if (!sweep && dt > 0) dt -= 2 * PI else if (sweep && dt < 0) dt += 2 * PI
        if (dt.isNaN()) { p.lineTo(xf, yf); return }
        val segs = ceil(abs(dt) / (PI / 2)).toInt().coerceIn(1, 8)
        val step = dt / segs
        val k = 4.0 / 3.0 * tan(step / 4)
        var a = t1
        for (seg in 0 until segs) {
            val a2 = a + step
            val c1 = cos(a); val s1 = sin(a); val c2 = cos(a2); val s2 = sin(a2)
            fun px(ux: Double, uy: Double) = (cx + rx * ux * cosP - ry * uy * sinP).toFloat()
            fun py(ux: Double, uy: Double) = (cy + rx * ux * sinP + ry * uy * cosP).toFloat()
            val ex = if (seg == segs - 1) xf else px(c2, s2)
            val ey = if (seg == segs - 1) yf else py(c2, s2)
            p.cubicTo(px(c1 - k * s1, s1 + k * c1), py(c1 - k * s1, s1 + k * c1), px(c2 + k * s2, s2 - k * c2), py(c2 + k * s2, s2 - k * c2), ex, ey)
            a = a2
        }
    }

    /** Numbers as SVG writes them in path data and lists: "1.5-2", ".5.5", "1e3", commas or spaces between. */
    class Scan(private val s: String) {
        var i = 0
        fun end() = i >= s.length
        fun peek() = s[i]
        fun next() { i++ }
        fun spaces() { while (i < s.length && (s[i].isWhitespace() || s[i] == ',')) i++ }
        fun num(): Float {
            spaces()
            val st = i
            if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
            var digits = false
            while (i < s.length && s[i].isDigit()) { i++; digits = true }
            if (i < s.length && s[i] == '.') { i++; while (i < s.length && s[i].isDigit()) { i++; digits = true } }
            if (!digits) { i = st; throw NumberFormatException("a number expected at $st") }
            if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                val e = i
                i++
                if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                if (i < s.length && s[i].isDigit()) { while (i < s.length && s[i].isDigit()) i++ } else i = e
            }
            return s.substring(st, i).toFloat()
        }
        /** An arc's flag: one character, 0 or 1 (written together with what follows, "01"). */
        fun flag(): Boolean {
            spaces()
            if (i >= s.length) throw NumberFormatException("a flag expected")
            return when (s[i]) { '0' -> { i++; false }; '1' -> { i++; true }; else -> throw NumberFormatException("a flag expected at $i") }
        }
        /** Every number left. */
        fun all(): FloatArray {
            val out = ArrayList<Float>()
            spaces()
            while (!end()) { try { out.add(num()) } catch (e: NumberFormatException) { break }; spaces() }
            return out.toFloatArray()
        }
    }
}
