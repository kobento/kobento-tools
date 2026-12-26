package dev.kobento.mermaid

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.creation.RemoteComposeWriter
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.sqrt

/** The colours a diagram is drawn in, by role (ARGB). */
class Theme(private val colors: Map<Ink, Int>, private val base: Theme? = null) {
    fun of(p: Paint): Int {
        val c = p.argb ?: colors[p.ink] ?: base?.of(Paint(p.ink)) ?: 0xFF000000.toInt()
        if (p.alpha >= 1f) return c
        val a = ((c ushr 24) * p.alpha.coerceIn(0f, 1f)).toInt()
        return (a shl 24) or (c and 0xFFFFFF)
    }

    companion object {
        private fun c(v: Long) = v.toInt()
        /** Families (solid, light ground, words on it), in the order of [Hue]: blue, teal, amber, purple, red, slate, cyan, pink. */
        private fun families(solid: LongArray, tint: LongArray, ink: LongArray, light: LongArray): Map<Ink, Int> = HashMap<Ink, Int>().also { m ->
            for (k in 0 until 8) { m[Ink.SERIES[k]] = c(solid[k]); m[Ink.TINTS[k]] = c(tint[k]); m[Ink.INKS[k]] = c(ink[k]); m[Ink.LIGHTS[k]] = c(light[k]) }
        }
        private val SOLID_LIGHT = longArrayOf(0xFF3856D4, 0xFF067D72, 0xFFB4530F, 0xFF7544BD, 0xFFBA3858, 0xFF526780, 0xFF0E7490, 0xFFB4337A)
        val LIGHT = Theme(families(SOLID_LIGHT,
            longArrayOf(0xFFEAF0FF, 0xFFDFF6EF, 0xFFFFF0D9, 0xFFF1EBFF, 0xFFFFE9EE, 0xFFF2F6FA, 0xFFDDF2F7, 0xFFFBE7F1),
            SOLID_LIGHT,
            longArrayOf(0xFFADBEFA, 0xFFA6E5D5, 0xFFFBD3A6, 0xFFDCCDF8, 0xFFF8C6D3, 0xFFD3DCE7, 0xFFB5E3EE, 0xFFF4C3DC)) + mapOf(
            Ink.BACK to c(0xFFFFFFFF), Ink.TEXT to c(0xFF142941), Ink.SOFT to c(0xFF526780), Ink.EDGE to c(0xFF526780),
            Ink.NODE to c(0xFFF2F6FA), Ink.NODE_LINE to c(0xFFDCE4EE),
            Ink.GROUP to c(0xFFF5F8FF), Ink.GROUP_LINE to c(0xFFC5D2F0), Ink.NOTE to c(0xFFFFF0D9), Ink.NOTE_LINE to c(0xFFB4530F),
            Ink.FRAME to c(0xFFA4B5CC), Ink.LABEL_BACK to c(0xFFFFFFFF), Ink.ACTOR to c(0xFFAABBD0), Ink.GRID to c(0xFFE3E9F1),
            Ink.ON_C to c(0xFFFFFFFF),
        ))
        val DARK = Theme(families(
            longArrayOf(0xFF4C68E0, 0xFF14937F, 0xFFC7661E, 0xFF8656CC, 0xFFC9476A, 0xFF5E6E86, 0xFF1590A8, 0xFFC23A7A),
            longArrayOf(0xFF26304F, 0xFF183B37, 0xFF3B2D1D, 0xFF2F2747, 0xFF40232F, 0xFF2A303B, 0xFF173742, 0xFF3D2234),
            longArrayOf(0xFFAFBEFF, 0xFF74D7C3, 0xFFF3B57C, 0xFFCBB2F6, 0xFFF29CB3, 0xFFB8C2D2, 0xFF7DD3E6, 0xFFF0A2C9),
            longArrayOf(0xFF34447A, 0xFF1E5A50, 0xFF5A4126, 0xFF433767, 0xFF5E2F41, 0xFF3A4352, 0xFF1F5262, 0xFF5A2F4B)) + mapOf(
            Ink.BACK to c(0xFF1E1F24), Ink.TEXT to c(0xFFE8ECF4), Ink.SOFT to c(0xFFA3ADC0), Ink.EDGE to c(0xFF8E9AB0),
            Ink.NODE to c(0xFF2A303B), Ink.NODE_LINE to c(0xFF3A4252),
            Ink.GROUP to c(0xFF232836), Ink.GROUP_LINE to c(0xFF3B4870), Ink.NOTE to c(0xFF3B2D1D), Ink.NOTE_LINE to c(0xFFF3B57C),
            Ink.FRAME to c(0xFF56627A), Ink.LABEL_BACK to c(0xFF1E1F24), Ink.ACTOR to c(0xFF4E5A70), Ink.GRID to c(0xFF323846),
            Ink.ON_C to c(0xFFFFFFFF),
        ))
    }
}

/**
 * A scene drawn into a RemoteCompose document with its own operations: shapes, lines (curves as
 * short lines; dashes as their pieces), arrowheads, words. Every paint is set here (a host that
 * keeps track of the paint should forget what it had after).
 */
object RcRender {
    fun draw(scene: Scene, w: RemoteComposeWriter, x: Float, y: Float, theme: Theme, metrics: Metrics) {
        for (mk in scene.marks) when (mk) {
            is Figure -> figure(mk, w, x, y, theme, scene.em)
            is Stroke -> stroke(mk, w, x, y, theme)
            is Words -> words(mk, w, x, y, theme, metrics)
            is Poly -> poly(mk, w, x, y, theme)
            is Sector -> sector(mk, w, x, y, theme)
        }
    }

    /** A closed path through [pts] (x, y, …), moved by ([ox], [oy]), filled or outlined with the paint set. */
    private fun path(w: RemoteComposeWriter, pts: FloatArray, ox: Float, oy: Float) {
        val n = pts.size / 2
        if (n < 2) return
        val out = ArrayList<Float>()
        out.add(PathData.MOVE_NAN); out.add(ox + pts[0]); out.add(oy + pts[1])
        for (i in 1 until n) { out.add(PathData.LINE_NAN); out.add(ox + pts[i * 2 - 2]); out.add(oy + pts[i * 2 - 1]); out.add(ox + pts[i * 2]); out.add(oy + pts[i * 2 + 1]) }
        out.add(PathData.CLOSE_NAN)
        w.drawPath(w.addPathData(out.toFloatArray()))
    }

    private fun poly(p: Poly, w: RemoteComposeWriter, ox: Float, oy: Float, theme: Theme) {
        val fill = theme.of(p.fill)
        val stroke = theme.of(p.stroke)
        if ((fill ushr 24) != 0) { fill(w, fill); path(w, p.points, ox, oy) }
        if (p.width > 0f && (stroke ushr 24) != 0) {
            line(w, stroke, p.width)
            if (p.dashed) dashes(w, p.points + floatArrayOf(p.points[0], p.points[1]), ox, oy, p.width) else path(w, p.points, ox, oy)
        }
    }

    private fun sector(s: Sector, w: RemoteComposeWriter, ox: Float, oy: Float, theme: Theme) {
        val l = ox + s.cx - s.r; val t = oy + s.cy - s.r; val r = ox + s.cx + s.r; val b = oy + s.cy + s.r
        val fill = theme.of(s.fill)
        if ((fill ushr 24) != 0) { fill(w, fill); w.drawSector(l, t, r, b, s.start, s.sweep) }
        val stroke = theme.of(s.stroke)
        if (s.width > 0f && (stroke ushr 24) != 0) {
            line(w, stroke, s.width)
            if (s.sweep < 360f) {
                val a0 = Math.toRadians(s.start.toDouble()); val a1 = Math.toRadians((s.start + s.sweep).toDouble())
                w.drawLine(ox + s.cx, oy + s.cy, ox + s.cx + s.r * cos(a0).toFloat(), oy + s.cy + s.r * sin(a0).toFloat())
                w.drawLine(ox + s.cx, oy + s.cy, ox + s.cx + s.r * cos(a1).toFloat(), oy + s.cy + s.r * sin(a1).toFloat())
            }
            w.drawArc(l, t, r, b, s.start, s.sweep)
        }
    }

    private fun fill(w: RemoteComposeWriter, color: Int) { w.rcPaint.setColor(color).setStyle(0).commit() }
    private fun line(w: RemoteComposeWriter, color: Int, width: Float) { w.rcPaint.setColor(color).setStyle(1).setStrokeWidth(width).commit() }

    private fun figure(f: Figure, w: RemoteComposeWriter, ox: Float, oy: Float, theme: Theme, em: Float) {
        val l = ox + f.x; val t = oy + f.y; val r = l + f.w; val b = t + f.h
        val cx = (l + r) / 2; val cy = (t + b) / 2
        val fill = theme.of(f.fill)
        val stroke = theme.of(f.stroke)
        val hasFill = (fill ushr 24) != 0
        val hasStroke = f.width > 0f && (stroke ushr 24) != 0
        // (Corners: rounded a little, the same on every box.)
        val rad = minOf(minOf(f.w, f.h) * 0.25f, em * 0.5f)
        if (f.dashed && f.shape in setOf(Shape.RECT, Shape.ROUND, Shape.NOTE)) {
            if (hasFill) { fill(w, fill); w.drawRoundRect(l, t, r, b, rad, rad) }
            if (hasStroke) { line(w, stroke, f.width); dashes(w, floatArrayOf(l, t, r, t, r, b, l, b, l, t), 0f, 0f, f.width) }
            return
        }
        when (f.shape) {
            Shape.START -> { fill(w, if (hasFill) fill else stroke); w.drawOval(l, t, r, b) }
            Shape.STOP -> {
                if (hasStroke) { line(w, stroke, f.width); w.drawOval(l, t, r, b) }
                fill(w, if (hasFill) fill else stroke); val k = f.w * 0.22f; w.drawOval(l + k, t + k, r - k, b - k)
            }
            Shape.FORK -> { fill(w, if (hasFill) fill else stroke); w.drawRoundRect(l, t, r, b, minOf(f.w, f.h) / 2, minOf(f.w, f.h) / 2) }
            Shape.NOTE -> {
                if (hasFill) { fill(w, fill); w.drawRoundRect(l, t, r, b, rad, rad) }
                if (hasStroke) { line(w, stroke, f.width); w.drawRoundRect(l, t, r, b, rad, rad) }
            }
            Shape.DOCUMENT -> {
                // (Its foot a wave.)
                val k = f.h * 0.12f
                val pts = ArrayList<Float>()
                pts.addAll(listOf(l, t, r, t, r, b - k))
                for (i in 0..16) { val x = r - (r - l) * i / 16f; pts.add(x); pts.add(b - k + k * sin(i / 16.0 * 2 * Math.PI).toFloat()) }
                val arr = pts.toFloatArray()
                if (hasFill) { fill(w, fill); path(w, arr, 0f, 0f) }
                if (hasStroke) { line(w, stroke, f.width); path(w, arr, 0f, 0f) }
            }
            Shape.PERSON -> {
                // (A head over a rounded body.)
                val hr = minOf(f.w, f.h) * 0.16f
                val bt = t + hr * 1.7f
                if (hasFill) { fill(w, fill); w.drawRoundRect(l, bt, r, b, f.w * 0.12f, f.w * 0.12f); w.drawOval(cx - hr, t, cx + hr, t + hr * 2) }
                if (hasStroke) { line(w, stroke, f.width); w.drawRoundRect(l, bt, r, b, f.w * 0.12f, f.w * 0.12f); w.drawOval(cx - hr, t, cx + hr, t + hr * 2) }
            }
            Shape.PARALLELOGRAM -> {
                val k = f.h * 0.3f
                val pts = floatArrayOf(l + k, t, r, t, r - k, b, l, b)
                if (hasFill) { fill(w, fill); path(w, pts, 0f, 0f) }
                if (hasStroke) { line(w, stroke, f.width); path(w, pts, 0f, 0f) }
            }
            Shape.RECT, Shape.SUBROUTINE, Shape.ROUND, Shape.STADIUM -> {
                if (hasFill) { fill(w, fill); w.drawRoundRect(l, t, r, b, rad, rad) }
                if (hasStroke) { line(w, stroke, f.width); w.drawRoundRect(l, t, r, b, rad, rad) }
            }
            Shape.CYLINDER -> {
                // (A store: a card, a curve across its top, its outline the curve only.)
                if (hasFill) { fill(w, fill); w.drawRoundRect(l, t, r, b, rad, rad) }
                if (hasStroke) {
                    line(w, stroke, f.width)
                    val dip = f.h * 0.14f; val ax = f.w * 0.04f
                    val pts = FloatArray(34)
                    for (i in 0..16) { val k = i / 16f; pts[i * 2] = l + ax + (f.w - ax * 2) * k; pts[i * 2 + 1] = t + f.h * 0.1f + dip * 4f * k * (1 - k) }
                    for (i in 0 until 16) w.drawLine(pts[i * 2], pts[i * 2 + 1], pts[i * 2 + 2], pts[i * 2 + 3])
                }
            }
            Shape.CIRCLE -> {
                if (hasFill) { fill(w, fill); w.drawOval(l, t, r, b) }
                if (hasStroke) { line(w, stroke, f.width); w.drawOval(l, t, r, b) }
            }
            Shape.DIAMOND -> {
                if (hasFill) { fill(w, fill); diamond(w, cx, cy, f.w, f.h) }
                if (hasStroke) { line(w, stroke, f.width); w.drawLine(cx, t, r, cy); w.drawLine(r, cy, cx, b); w.drawLine(cx, b, l, cy); w.drawLine(l, cy, cx, t) }
            }
            Shape.HEXAGON -> {
                val k = minOf(f.h * 0.5f, f.w * 0.25f)
                if (hasFill) { fill(w, fill); w.drawRect(l + k, t, r - k, b); diamond(w, l + k, cy, k * 2, f.h); diamond(w, r - k, cy, k * 2, f.h) }
                if (hasStroke) {
                    line(w, stroke, f.width)
                    w.drawLine(l + k, t, r - k, t); w.drawLine(r - k, t, r, cy); w.drawLine(r, cy, r - k, b)
                    w.drawLine(r - k, b, l + k, b); w.drawLine(l + k, b, l, cy); w.drawLine(l, cy, l + k, t)
                }
            }
        }
    }

    /** A diamond's inside, [dw] × [dh] around (cx, cy): a square turned and stretched. */
    private fun diamond(w: RemoteComposeWriter, cx: Float, cy: Float, dw: Float, dh: Float) {
        val s = dh / sqrt(2f)
        w.save()
        w.translate(cx, cy)
        w.scale(dw / dh, 1f)
        w.rotate(45f)
        w.drawRect(-s / 2, -s / 2, s / 2, s / 2)
        w.restore()
    }

    private fun stroke(s: Stroke, w: RemoteComposeWriter, ox: Float, oy: Float, theme: Theme) {
        val p = flatten(s.points, s.curved)
        val n = p.size / 2
        if (n < 2) return
        val color = theme.of(s.paint)
        line(w, color, s.width)
        if (!s.dashed) for (i in 0 until n - 1) w.drawLine(ox + p[i * 2], oy + p[i * 2 + 1], ox + p[i * 2 + 2], oy + p[i * 2 + 3])
        else dashes(w, p, ox, oy, s.width)
        head(w, s.head, p, n - 1, n - 2, ox, oy, s.width, color, theme)
        head(w, s.tail, p, 0, 1, ox, oy, s.width, color, theme)
    }

    /** Dashes along the whole of [p] (a line through its points, across its bends), with the paint set. */
    private fun dashes(w: RemoteComposeWriter, p: FloatArray, ox: Float, oy: Float, width: Float) {
        val n = p.size / 2
        val on = width * 4f + 2f
        val off = width * 3f + 2f
        var phase = 0f
        var drawing = true
        for (i in 0 until n - 1) {
            var x0 = p[i * 2]; var y0 = p[i * 2 + 1]
            val x1 = p[i * 2 + 2]; val y1 = p[i * 2 + 3]
            var left = hypot(x1 - x0, y1 - y0)
            if (left <= 0f) continue
            val ux = (x1 - x0) / left; val uy = (y1 - y0) / left
            while (left > 0f) {
                val want = (if (drawing) on else off) - phase
                val step = minOf(want, left)
                if (drawing) w.drawLine(ox + x0, oy + y0, ox + x0 + ux * step, oy + y0 + uy * step)
                x0 += ux * step; y0 += uy * step
                left -= step
                if (step >= want) { phase = 0f; drawing = !drawing } else phase += step
            }
        }
    }

    /** A head at point [at] of [p], pointing from the nearest point back toward [from]'s side. */
    private fun head(w: RemoteComposeWriter, h: Head, p: FloatArray, at: Int, from: Int, ox: Float, oy: Float, width: Float, color: Int, theme: Theme) {
        if (h == Head.NONE) return
        val tx = ox + p[at * 2]; val ty = oy + p[at * 2 + 1]
        // (The direction from a point far enough back: a curve's last pieces are short.)
        var k = from
        val step = if (from < at) 1 else -1
        while (k in 0 until p.size / 2 && k != at && hypot(p[at * 2] - p[k * 2], p[at * 2 + 1] - p[k * 2 + 1]) < width * 6f) k -= step
        k = k.coerceIn(0, p.size / 2 - 1)
        val dx = p[at * 2] - p[k * 2]; val dy = p[at * 2 + 1] - p[k * 2 + 1]
        val len = hypot(dx, dy).coerceAtLeast(1e-3f)
        val ux = dx / len; val uy = dy / len
        val size = width * 5.5f + 3f
        val bx = tx - ux * size; val by = ty - uy * size
        val nx = -uy * size * 0.5f; val ny = ux * size * 0.5f
        val bg = theme.of(Paint(Ink.LABEL_BACK))
        // (A shape at the end: filled with [inside], outlined.)
        fun shape(pts: FloatArray, inside: Int) { fill(w, inside); path(w, pts, 0f, 0f); line(w, color, width); path(w, pts, 0f, 0f) }
        // (Across the line, [d] back from the tip, half as wide as [half].)
        fun bar(d: Float, half: Float) { line(w, color, width * 1.1f); val mx = tx - ux * d; val my = ty - uy * d; w.drawLine(mx - uy * half, my + ux * half, mx + uy * half, my - ux * half) }
        fun ring(d: Float, r: Float) { val mx = tx - ux * d; val my = ty - uy * d; fill(w, bg); w.drawCircle(mx, my, r); line(w, color, width); w.drawCircle(mx, my, r) }
        // (A crow's foot: three lines from a point [d] back, spreading to the end.)
        fun crow(d: Float, half: Float) {
            line(w, color, width * 1.1f)
            val mx = tx - ux * d; val my = ty - uy * d
            w.drawLine(mx, my, tx - uy * half, ty + ux * half); w.drawLine(mx, my, tx, ty); w.drawLine(mx, my, tx + uy * half, ty - ux * half)
        }
        when (h) {
            Head.ARROW -> {
                fill(w, color)
                path(w, floatArrayOf(tx, ty, bx + nx, by + ny, bx - nx, by - ny), 0f, 0f)
            }
            Head.TRIANGLE -> { val s2 = size * 1.3f; val bx2 = tx - ux * s2; val by2 = ty - uy * s2; shape(floatArrayOf(tx, ty, bx2 + nx * 1.3f, by2 + ny * 1.3f, bx2 - nx * 1.3f, by2 - ny * 1.3f), bg) }
            Head.DIAMOND, Head.DIAMOND_OPEN -> {
                val s2 = size * 1.6f
                val mx = tx - ux * s2 / 2; val my = ty - uy * s2 / 2
                shape(floatArrayOf(tx, ty, mx + nx * 0.9f, my + ny * 0.9f, tx - ux * s2, ty - uy * s2, mx - nx * 0.9f, my - ny * 0.9f), if (h == Head.DIAMOND) color else bg)
            }
            Head.ONE -> { bar(size * 0.6f, size * 0.55f); bar(size * 1.0f, size * 0.55f) }
            Head.ZERO_ONE -> { bar(size * 0.6f, size * 0.55f); ring(size * 1.35f, size * 0.33f) }
            Head.MANY -> { crow(size * 0.9f, size * 0.55f); bar(size * 1.25f, size * 0.55f) }
            Head.ZERO_MANY -> { crow(size * 0.9f, size * 0.55f); ring(size * 1.55f, size * 0.33f) }
            Head.OPEN -> { line(w, color, width); w.drawLine(tx, ty, bx + nx, by + ny); w.drawLine(tx, ty, bx - nx, by - ny) }
            Head.CROSS -> {
                line(w, color, width * 1.2f)
                val c = size * 0.45f
                val mx = tx - ux * c; val my = ty - uy * c
                w.drawLine(mx - c * (ux + uy) * 0.7f, my - c * (uy - ux) * 0.7f, mx + c * (ux + uy) * 0.7f, my + c * (uy - ux) * 0.7f)
                w.drawLine(mx - c * (ux - uy) * 0.7f, my - c * (uy + ux) * 0.7f, mx + c * (ux - uy) * 0.7f, my + c * (uy + ux) * 0.7f)
            }
            Head.CIRCLE -> { fill(w, color); val r = size * 0.3f; w.drawCircle(tx - ux * r, ty - uy * r, r) }
            Head.NONE -> {}
        }
    }

    private fun words(t: Words, w: RemoteComposeWriter, ox: Float, oy: Float, theme: Theme, metrics: Metrics) {
        w.rcPaint.setColor(theme.of(t.paint)).setStyle(0).setTextSize(t.size).setTypeface(1, if (t.bold) 700 else 400, t.italic).commit()
        if (t.turned) {
            // (Turned a quarter, reading upward, about its middle.)
            val s = t.lines.firstOrNull() ?: return
            val cx = ox + t.x; val cy = oy + t.y
            w.save(); w.rotate(-90f, cx, cy)
            w.drawTextRun(s, 0, s.length, 0, s.length, cx - metrics.width(s, t.size, t.bold) / 2, cy + t.size * 0.35f, false)
            w.restore()
            return
        }
        for ((i, s) in t.lines.withIndex()) {
            if (s.isEmpty()) continue
            val lw = metrics.width(s, t.size, t.bold)
            val x = ox + if (t.left) t.x else t.x - lw / 2
            val base = oy + t.y + i * t.lineH + t.size * 0.97f
            w.drawTextRun(s, 0, s.length, 0, s.length, x, base, false)
        }
    }
}
