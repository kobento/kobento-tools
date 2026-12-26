package dev.kobento.mermaid

import kotlin.math.max
import kotlin.math.min

/**
 * A sequence diagram laid out: its participants in evenly spaced columns, as far apart as their
 * names and the widest message between neighbours want (more, to fill [maxW]; less, its messages'
 * words wrapped, when that is all there is), each message a row as deep as its words, frames
 * (loop, alt…) around the rows in them, notes beside or over their participants.
 */
internal class SequenceLayout(private val d: Sequence, private val em: Float, private val m: Metrics, private val maxW: Float) {
    private val size = em
    private val msgSize = em * 0.9f
    private val ids = d.participants.keys.toList()
    private fun col(id: String) = ids.indexOf(id)

    fun layout(): Scene {
        if (ids.isEmpty()) return Scene(em * 4, em * 2, listOf(Words(listOf("(empty)"), em * 2, em * 0.35f, em, Paint(Ink.SOFT))), em)
        val n = ids.size
        val heads = ids.map { wrap(d.participants[it]!!.label, size, em * 10f, m) }
        val headW = heads.map { widest(it, size, m, true) + em * 2f }
        val headH = (heads.maxOf { it.size } * size * LINE + em * 1.2f).let { h -> if (d.participants.values.any { it.actor }) h + em * 2.6f else h }
        // How far apart neighbours must be: their names; what the messages between them say (on one line).
        val need = FloatArray(max(n - 1, 1))
        for (i in 0 until n - 1) need[i] = (headW[i] + headW[i + 1]) / 2 + em * 1.2f
        var numbered = 0
        fun text(s: String) = if (d.autonumber) "${++numbered}. $s" else s
        val minGap = if (n > 1) need.max() else 0f
        var spanWant = 0f
        var leftRoom = headW[0] / 2
        var rightRoom = headW[n - 1] / 2
        for (s in d.steps) when (s) {
            is Message -> {
                val a = col(s.from); val b = col(s.to)
                val w = m.width(s.text, msgSize, false) + em * 2.5f
                if (a == b) { if (a < n - 1) spanWant = max(spanWant, w + em * 2f) else rightRoom = max(rightRoom, w + em * 2.5f) }
                else spanWant = max(spanWant, w / abs(b - a))
            }
            is Note -> {
                val w = min(m.width(s.text, msgSize, false), em * 16f) + em * 1.6f
                val a = col(s.over.first())
                when (s.side) {
                    Side.LEFT -> if (a == 0) leftRoom = max(leftRoom, w + em * 0.6f) else spanWant = max(spanWant, w + em)
                    Side.RIGHT -> if (a == n - 1) rightRoom = max(rightRoom, w + em * 0.6f) else spanWant = max(spanWant, w + em)
                    Side.OVER -> if (s.over.size == 1) { if (a == 0) leftRoom = max(leftRoom, w / 2); if (a == n - 1) rightRoom = max(rightRoom, w / 2) }
                }
            }
            else -> {}
        }
        // One gap for all: what they want, within the width there is (their words wrapped to it).
        var gap = max(minGap, spanWant)
        if (maxW > 0f && n > 1) {
            val room = maxW - leftRoom - rightRoom - em * 2f
            gap = if (gap * (n - 1) > room) max(minGap, room / (n - 1)) else min(room / (n - 1), max(gap, minGap) * 1.5f)
        }
        val xs = FloatArray(n) { leftRoom + em + it * gap }
        numbered = 0
        val back = ArrayList<Mark>()
        val front = ArrayList<Mark>()
        // Heads, at the top and again at the foot.
        fun headsAt(y: Float) {
            for ((i, id) in ids.withIndex()) {
                val p = d.participants[id]!!
                val x = xs[i]
                if (p.actor) {
                    // (An actor: a figure above its name.)
                    val r = em * 0.45f
                    val cy = y + r + em * 0.1f
                    front.add(Figure(Shape.CIRCLE, x - r, cy - r, r * 2, r * 2, Paint(Ink.NODE), Paint(Ink.ACTOR), em * 0.08f))
                    front.add(Stroke(floatArrayOf(x, cy + r, x, cy + r + em * 1.0f), false, Paint(Ink.ACTOR), em * 0.08f, false, Head.NONE, Head.NONE))
                    front.add(Stroke(floatArrayOf(x - em * 0.7f, cy + r + em * 0.4f, x + em * 0.7f, cy + r + em * 0.4f), false, Paint(Ink.ACTOR), em * 0.08f, false, Head.NONE, Head.NONE))
                    front.add(Stroke(floatArrayOf(x - em * 0.6f, cy + r + em * 1.7f, x, cy + r + em * 1.0f, x + em * 0.6f, cy + r + em * 1.7f), false, Paint(Ink.ACTOR), em * 0.08f, false, Head.NONE, Head.NONE))
                    front.add(Words(heads[i], x, y + em * 2.7f, size, Paint(Ink.TEXT), bold = true))
                } else {
                    front.add(Figure(Shape.RECT, x - headW[i] / 2, y, headW[i], headH, Paint(Ink.NODE), Paint(Ink.NODE_LINE), em * 0.08f))
                    front.add(Words(heads[i], x, y + (headH - heads[i].size * size * LINE) / 2, size, Paint(Ink.TEXT), bold = true))
                }
            }
        }
        var y = em * 0.5f
        // (Boxes around participants: their titles over the heads.)
        if (d.boxes.isNotEmpty()) y += em * 1.7f
        val top = y
        // Activations: where each began, those still open (nested: each a little to the right).
        val active = HashMap<String, ArrayList<Float>>()
        val bars = ArrayList<Mark>()
        val barW = em * 0.7f
        fun depth(id: String) = active[id]?.size ?: 0
        fun activate(id: String, on: Boolean, at: Float) {
            val st = active.getOrPut(id) { ArrayList() }
            if (on) st.add(at) else if (st.isNotEmpty()) {
                val from = st.removeAt(st.size - 1)
                val x = xs[col(id)] - barW / 2 + st.size * barW * 0.45f
                bars.add(Figure(Shape.RECT, x, from, barW, max(at - from, em * 0.6f), Paint(Ink.NODE), Paint(Ink.NODE_LINE), em * 0.06f))
            }
        }
        /** Where a message meets a participant's lifeline: the side of its activation it comes from. */
        fun edgeX(i: Int, toward: Float): Float {
            val d = depth(ids[i])
            if (d == 0) return xs[i]
            val right = xs[i] + barW / 2 + (d - 1) * barW * 0.45f
            val left = xs[i] - barW / 2
            return if (toward > xs[i]) right else left
        }
        headsAt(top)
        y = top + headH + em * 1.2f
        // Frames open, each with what columns its rows touch.
        var lastMessageY = y
        class Open(val s: FrameStart, val top: Float, var lo: Int = Int.MAX_VALUE, var hi: Int = -1, var inner: Int = 0) { val parts = ArrayList<Pair<FramePart, Float>>() }
        val open = ArrayList<Open>()
        fun touch(a: Int, b: Int) { for (o in open) { o.lo = min(o.lo, min(a, b)); o.hi = max(o.hi, max(a, b)) } }
        for (s in d.steps) when (s) {
            is Message -> {
                val a = col(s.from); val b = col(s.to)
                touch(a, b)
                val said = text(s.text)
                val dashed = s.arrow == Arrow.DOTTED
                if (a == b) {
                    val x = edgeX(a, xs[a] + 1f)
                    val ls = wrap(said, msgSize, (if (a < n - 1) gap - em * 3f else rightRoom - em * 2.5f).coerceAtLeast(em * 4f), m)
                    val th = ls.size * msgSize * LINE
                    front.add(Words(ls, x + em * 2.6f, y, msgSize, Paint(Ink.TEXT), left = true))
                    val ly = y + max(th - em * 0.6f, 0f)
                    front.add(Stroke(floatArrayOf(x, ly, x + em * 2f, ly, x + em * 2f, ly + em * 1.3f, x + em * 0.15f, ly + em * 1.3f), false, Paint(Ink.EDGE), em * 0.075f, dashed, s.head, Head.NONE))
                    y = ly + em * 1.3f + em * 1.1f
                } else {
                    val x0 = edgeX(a, xs[b]); val x1 = edgeX(b, xs[a])
                    val ls = wrap(said, msgSize, (abs(x1 - x0) - em * 1.5f).coerceAtLeast(em * 4f), m)
                    val th = if (said.isEmpty()) 0f else ls.size * msgSize * LINE
                    if (said.isNotEmpty()) front.add(Words(ls, (x0 + x1) / 2, y, msgSize, Paint(Ink.TEXT)))
                    val ly = y + th + em * 0.35f
                    val end = if (x1 > x0) x1 - em * 0.1f else x1 + em * 0.1f
                    val start = if (s.tail == Head.NONE) x0 else if (x1 > x0) x0 + em * 0.1f else x0 - em * 0.1f
                    front.add(Stroke(floatArrayOf(start, ly, end, ly), false, Paint(Ink.EDGE), em * 0.075f, dashed, s.head, s.tail))
                    y = ly + em * 1.3f
                }
                lastMessageY = y - em * 1.3f
            }
            is Activation -> activate(s.who, s.on, if (s.on) lastMessageY else y - em * 0.6f)
            is Note -> {
                val a = col(s.over.first()); val b = col(s.over.last())
                touch(a, b)
                val maxNote = when {
                    s.side == Side.OVER && s.over.size == 2 -> abs(xs[b] - xs[a]) + em * 1.4f
                    else -> em * 16f
                }
                val ls = wrap(s.text, msgSize, maxNote - em * 1.2f, m)
                val w = max(widest(ls, msgSize, m) + em * 1.2f, if (s.over.size == 2) abs(xs[b] - xs[a]) + em * 1.4f else em * 4f)
                val h = ls.size * msgSize * LINE + em * 0.8f
                val x = when (s.side) {
                    Side.LEFT -> xs[a] - em * 0.6f - w
                    Side.RIGHT -> xs[a] + em * 0.6f
                    Side.OVER -> (xs[a] + xs[b]) / 2 - w / 2
                }
                front.add(Figure(Shape.RECT, x, y, w, h, Paint(Ink.NOTE), Paint(Ink.NOTE_LINE), em * 0.06f))
                front.add(Words(ls, x + w / 2, y + em * 0.4f, msgSize, Paint(Ink.TEXT)))
                y += h + em * 0.8f
            }
            is FrameStart -> {
                open.forEach { it.inner++ }
                open.add(Open(s, y))
                y += em * 2.0f
            }
            is FramePart -> {
                open.lastOrNull()?.parts?.add(s to y)
                y += em * 1.8f
            }
            is FrameEnd -> {
                val o = open.removeAt(open.size - 1)
                y += em * 0.3f
                val lo = if (o.hi < 0) 0 else o.lo
                val hi = if (o.hi < 0) n - 1 else o.hi
                // (Outer frames a little wider than those in them.)
                val pad = em * (1.4f + 0.5f * nestedBelow(o.s))
                val x0 = xs[lo] - pad - (if (lo == 0) 0f else 0f)
                val x1 = max(xs[hi] + pad, x0 + em * 8f)
                if (o.s.kind == "rect") {
                    back.add(0, Figure(Shape.RECT, x0, o.top, x1 - x0, y - o.top, Paint(Ink.GROUP, Mermaid.color(o.s.text)), Paint(Ink.GROUP, Mermaid.color(o.s.text)), 0f))
                } else {
                    back.add(Figure(Shape.RECT, x0, o.top, x1 - x0, y - o.top, Paint(Ink.BACK, 0), Paint(Ink.FRAME), em * 0.07f))
                    // Its kind in a tab at its corner, what it says beside.
                    val kw = m.width(o.s.kind, em * 0.8f, true) + em * 1.0f
                    back.add(Figure(Shape.RECT, x0, o.top, kw, em * 1.4f, Paint(Ink.FRAME), Paint(Ink.FRAME), 0f))
                    back.add(Words(listOf(o.s.kind), x0 + kw / 2, o.top + em * 0.2f, em * 0.8f, Paint(Ink.BACK), bold = true))
                    if (o.s.text.isNotEmpty()) back.add(Words(listOf("[${o.s.text}]"), x0 + kw + em * 0.5f, o.top + em * 0.2f, em * 0.8f, Paint(Ink.SOFT), italic = true, left = true))
                    for ((p, py) in o.parts) {
                        back.add(Stroke(floatArrayOf(x0, py, x1, py), false, Paint(Ink.FRAME), em * 0.06f, true, Head.NONE, Head.NONE))
                        if (p.text.isNotEmpty()) back.add(Words(listOf("[${p.text}]"), x0 + em * 0.6f, py + em * 0.25f, em * 0.8f, Paint(Ink.SOFT), italic = true, left = true))
                    }
                }
                y += em * 0.6f
            }
        }
        // Lifelines, behind everything: from the heads to the heads at the foot.
        val foot = y + em * 0.4f
        // (Activations still open: to the foot.)
        for (id in active.keys.toList()) while (depth(id) > 0) activate(id, false, foot - em * 0.2f)
        val lifelines = ids.indices.map { i -> Stroke(floatArrayOf(xs[i], top + headH, xs[i], foot), false, Paint(Ink.FRAME), em * 0.06f, true, Head.NONE, Head.NONE) }
        headsAt(foot)
        // Boxes: behind their participants, from over their heads to under those at the foot.
        val boxMarks = ArrayList<Mark>()
        for (b in d.boxes) {
            val cols = b.members.map { col(it) }.filter { it >= 0 }
            if (cols.isEmpty()) continue
            val lo = cols.min(); val hi = cols.max()
            val x0 = xs[lo] - headW[lo] / 2 - em * 0.6f
            val x1 = xs[hi] + headW[hi] / 2 + em * 0.6f
            val y0 = top - em * 1.6f
            val y1 = foot + headH + em * 0.6f
            boxMarks.add(Figure(Shape.RECT, x0, y0, x1 - x0, y1 - y0, Paint(Ink.GROUP, b.color), Paint(Ink.GROUP_LINE), em * 0.06f))
            if (b.title.isNotEmpty()) boxMarks.add(Words(listOf(b.title), (x0 + x1) / 2, y0 + em * 0.25f, em * 0.9f, Paint(Ink.TEXT), bold = true))
        }
        return normalized(boxMarks + lifelines + back + bars + front, em, m)
    }

    /** How many frames are in [s] (deepest), to make it wider than they are. */
    private fun nestedBelow(s: FrameStart): Int {
        var depth = 0
        var most = 0
        var inside = false
        for (x in d.steps) {
            if (x === s) { inside = true; continue }
            if (!inside) continue
            when (x) {
                is FrameStart -> { depth++; most = max(most, depth) }
                is FrameEnd -> { if (depth == 0) return most; depth-- }
                else -> {}
            }
        }
        return most
    }

    private fun abs(v: Int) = kotlin.math.abs(v)
    private fun abs(v: Float) = kotlin.math.abs(v)
}
