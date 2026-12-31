package dev.kobento.svg

import androidx.compose.remote.core.operations.paint.PaintPathEffects
import androidx.compose.remote.creation.RcPaint
import androidx.compose.remote.creation.RemoteComposeWriter
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** A face, as SVG names it: its kind (sans serif, serif, monospace), its weight (100 to 900), italic or not. */
data class Font(val family: Int, val weight: Int, val italic: Boolean) {
    val bold get() = weight >= 600
    companion object {
        const val SANS = RcPaint.FONT_TYPE_SANS_SERIF
        const val SERIF = RcPaint.FONT_TYPE_SERIF
        const val MONO = RcPaint.FONT_TYPE_MONOSPACE
    }
}

/** How wide words are, in a face at a size: the host's own measures (the player's faces) are best. */
fun interface Metrics {
    fun width(text: String, size: Float, font: Font): Float

    companion object {
        /** Without fonts: widths by the kind of letter, about Helvetica's (monospace: 0.6 em each). */
        val ESTIMATE = Metrics { s, size, font ->
            if (font.family == Font.MONO) s.length * size * 0.6f else {
                var w = 0f
                for (c in s) w += when {
                    c in "il.,:;'|!" || c == 'j' || c == 'I' -> 0.26f
                    c in "frt()[]{}-\" /" -> 0.36f
                    c in "mwMW" -> 0.85f
                    c.isUpperCase() -> 0.68f
                    c.isDigit() -> 0.56f
                    else -> 0.53f
                }
                w * size * (if (font.bold) 1.06f else 1f)
            }
        }
    }
}

/** What a shape is painted with: a colour, or a gradient. */
sealed class Paint
class Solid(val argb: Int) : Paint()
/**
 * A gradient in its own space ([matrix] maps it to the user space it is drawn in): along a line from
 * (x1, y1) to (x2, y2), or out from (x1, y1) to a radius [r] ([linear] false); its colours at [stops];
 * [tile]: 0 pad, 1 repeat, 2 reflect.
 */
class Gradient(val linear: Boolean, val x1: Float, val y1: Float, val x2: Float, val y2: Float, val r: Float,
               val colors: IntArray, val stops: FloatArray, val tile: Int, val matrix: Aff) : Paint()

/** A stroke's shape: width, caps (0 butt, 1 round, 2 square), joins (0 miter, 1 round, 2 bevel), miter limit, dashes. */
data class Pen(val width: Float, val cap: Int, val join: Int, val miter: Float, val dash: FloatArray?, val dashOffset: Float)

/** What a picture does, in order: the operations it is drawn by, in its own units (CSS pixels). */
sealed class Op {
    object Save : Op()
    object Restore : Op()
    class Concat(val m: Aff) : Op()
    class Clip(val path: FloatArray, val evenOdd: Boolean) : Op()
    class Fill(val path: FloatArray, val evenOdd: Boolean, val paint: Paint) : Op()
    class Stroke(val path: FloatArray, val pen: Pen, val paint: Paint) : Op()
    /** Words, their baseline at [y]; [pan]: -1 they start at [x], 0 their middle, 1 they end there. */
    class Text(val s: String, val x: Float, val y: Float, val size: Float, val font: Font, val pan: Float, val fill: Paint?, val stroke: Paint?, val pen: Pen?) : Op()
}

/**
 * An SVG read: what it draws ([ops], in its own units, [width] by [height]), what it says it is
 * ([title]), and what it holds that is not drawn ([skipped]: what, and how many times).
 */
class Picture(val width: Float, val height: Float, val ops: List<Op>, val title: String?, val skipped: Map<String, Int>) {

    /** Drawn by [w], scaled to fill [dw] × [dh] with its top left at ([x], [y]). Sets the paint as it goes; leaves it plain (no shader, no dashes). */
    fun draw(w: RemoteComposeWriter, x: Float, y: Float, dw: Float, dh: Float) {
        if (width <= 0f || height <= 0f || dw <= 0f || dh <= 0f) return
        w.save()
        w.translate(x, y)
        w.scale(dw / width, dh / height)
        w.clipRect(0f, 0f, width, height)
        RcOut(w).play(ops)
        w.restore()
    }

    /** Drawn by [w] in its own units at (0, 0), without a scale or a clip: for a caller that places it. */
    fun drawRaw(w: RemoteComposeWriter) = RcOut(w).play(ops)

    /** Its own operations, counted: how much it draws. */
    fun stats(): String {
        val by = ops.groupingBy { it::class.simpleName }.eachCount()
        return listOf("Fill", "Stroke", "Text", "Clip").joinToString(", ") { "${by[it] ?: 0} ${it.lowercase()}" }
    }
}

/** Operations written by a RemoteCompose writer. */
internal class RcOut(private val w: RemoteComposeWriter) {
    private var shaded = false
    private var dashed = false

    fun play(ops: List<Op>) {
        for (op in ops) when (op) {
            Op.Save -> w.save()
            Op.Restore -> w.restore()
            is Op.Concat -> concat(op.m)
            is Op.Clip -> w.addClipPath(w.addPathData(op.path, if (op.evenOdd) EVEN_ODD else WINDING))
            is Op.Fill -> fill(op)
            is Op.Stroke -> stroke(op)
            is Op.Text -> text(op)
        }
        // (Left plain for whoever draws next.)
        val p = w.rcPaint.setColor(0xFF000000.toInt()).setStyle(FILL)
        if (shaded) p.setShader(0)
        if (dashed) p.setPathEffect(FloatArray(0))
        p.commit()
    }

    /** [m] as the writer's turn, slant and scale: m = move · turn · slant · scale. */
    fun concat(m: Aff) {
        if (m.isIdentity) return
        if (m.b == 0f && m.c == 0f) { w.translate(m.e, m.f); w.scale(m.a, m.d); return }
        val sx = hypot(m.a, m.b)
        if (sx == 0f) { w.scale(0f, 0f); return }
        val turn = atan2(m.b, m.a)
        val cs = cos(turn); val sn = sin(turn)
        val sy = -sn * m.c + cs * m.d
        val k = cs * m.c + sn * m.d
        w.translate(m.e, m.f)
        w.rotate(Math.toDegrees(turn.toDouble()).toFloat())
        if (sy != 0f && abs(k) > 1e-6f * abs(sy)) w.skew(k / sy, 0f)
        w.scale(sx, sy)
    }

    private fun paint(p: Paint, style: Int, pen: Pen?, space: Aff? = null): RcPaint {
        val rp = w.rcPaint
        when (p) {
            is Solid -> { rp.setColor(p.argb); if (shaded) { rp.setShader(0); shaded = false } }
            is Gradient -> {
                rp.setColor(0xFF000000.toInt())
                val m = space ?: p.matrix
                if (p.linear) {
                    val (q1, q2) = linearEnds(p, m)
                    rp.setLinearGradient(q1.first, q1.second, q2.first, q2.second, p.colors, p.stops, p.tile)
                } else {
                    rp.setRadialGradient(m.x(p.x1, p.y1), m.y(p.x1, p.y1), (p.r * m.stretch).coerceAtLeast(1e-3f), p.colors, p.stops, p.tile)
                }
                shaded = true
            }
        }
        rp.setStyle(style)
        if (pen != null) {
            rp.setStrokeWidth(pen.width).setStrokeCap(pen.cap).setStrokeJoin(pen.join).setStrokeMiter(pen.miter)
            if (pen.dash != null) { rp.setPathEffect(PaintPathEffects.dash(pen.dashOffset, *pen.dash)); dashed = true }
            else if (dashed) { rp.setPathEffect(FloatArray(0)); dashed = false }
        }
        return rp
    }

    private fun fill(op: Op.Fill) {
        val g = op.paint
        if (g is Gradient && !g.linear && !g.matrix.isSimilar) {
            // (A radial gradient stretched or slanted: drawn in its own space, the path brought into it.)
            val inv = g.matrix.inverse() ?: return
            w.save()
            concat(g.matrix)
            paint(g, FILL, null, Aff.ID).commit()
            w.drawPath(w.addPathData(PathBuf.mapped(op.path, inv), if (op.evenOdd) EVEN_ODD else WINDING))
            w.restore()
            return
        }
        paint(g, FILL, null).commit()
        w.drawPath(w.addPathData(op.path, if (op.evenOdd) EVEN_ODD else WINDING))
    }

    private fun stroke(op: Op.Stroke) {
        paint(op.paint, STROKE, op.pen).commit()
        w.drawPath(w.addPathData(op.path))
    }

    private fun text(op: Op.Text) {
        fun draw() {
            if (op.pan == -1f) w.drawTextRun(op.s, 0, op.s.length, 0, op.s.length, op.x, op.y, false)
            else w.drawTextAnchored(op.s, op.x, op.y, op.pan, Float.NaN, 0)
        }
        if (op.fill != null) {
            paint(op.fill, FILL, null).setTextSize(op.size).setTypeface(op.font.family, op.font.weight, op.font.italic).commit()
            draw()
        }
        if (op.stroke != null && op.pen != null) {
            paint(op.stroke, STROKE, op.pen).setTextSize(op.size).setTypeface(op.font.family, op.font.weight, op.font.italic).commit()
            draw()
        }
    }

    companion object {
        const val FILL = 0
        const val STROKE = 1
        const val WINDING = 0
        const val EVEN_ODD = 1

        /** A linear gradient's ends where [m] takes it: exact under any affine map (its lines of one colour stay parallel). */
        fun linearEnds(g: Gradient, m: Aff): Pair<Pair<Float, Float>, Pair<Float, Float>> {
            val vx = g.x2 - g.x1; val vy = g.y2 - g.y1
            val q1 = m.x(g.x1, g.y1) to m.y(g.x1, g.y1)
            val inv = m.inverse() ?: return q1 to (m.x(g.x2, g.y2) to m.y(g.x2, g.y2))
            val len2 = vx * vx + vy * vy
            if (len2 == 0f) return q1 to q1
            // (t(p) = (M⁻¹p − p1)·v / |v|²: its gradient n = (M⁻¹)ᵀ v / |v|²; the ends q1 and q1 + n / |n|².)
            val nx = (inv.a * vx + inv.b * vy) / len2
            val ny = (inv.c * vx + inv.d * vy) / len2
            val n2 = nx * nx + ny * ny
            if (n2 == 0f) return q1 to q1
            return q1 to ((q1.first + nx / n2) to (q1.second + ny / n2))
        }
    }
}
