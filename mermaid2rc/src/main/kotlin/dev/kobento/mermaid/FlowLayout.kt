package dev.kobento.mermaid

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A flowchart laid out in layers, deterministically: the same source gives the same picture.
 *
 * Worked out across and along the flow (along: from layer to layer; across: within a layer),
 * then turned to the direction asked. Cycles are broken by walking the graph in the order it was
 * written (an edge back to a node being walked is turned around for the layering, and drawn the
 * way it was written); each node in the layer after the deepest that points to it; an edge over
 * several layers goes through a point in each (where it bends). Within a layer, nodes ordered by
 * where their neighbours are, a few sweeps down and up, the order with the fewest crossings kept;
 * a subgraph's nodes kept together. Edges are smooth curves through their points; their labels
 * where they cross nothing else, if they can.
 */
internal class FlowLayout(private val f: Flowchart, private val em: Float, private val m: Metrics) {
    private val vertical = f.direction == Direction.TB || f.direction == Direction.BT
    private val textSize = em
    private val labelSize = em * 0.85f
    private val nodeSep = em * 1.4f
    private val groupPad = em * 0.9f
    private val titleH = em * 1.7f

    /** A box in the layering: a node, or a point an edge passes ([edge] ≥ 0). */
    private inner class V(val id: String, val node: Node?, var u: Float, var v: Float, val uSize: Float, val vSize: Float, val path: List<Group>) {
        var rank = 0
        var order = 0
        val ins = ArrayList<V>()
        val outs = ArrayList<V>()
        var lines: List<String> = emptyList()
        var w = 0f
        var h = 0f
    }

    private val vs = ArrayList<V>()
    private val byId = HashMap<String, V>()

    private fun groupsOf(n: Node?): List<Group> {
        val out = ArrayList<Group>()
        var g = n?.group
        while (g != null) { out.add(0, g); g = g.parent }
        return out
    }

    fun layout(): Scene {
        if (f.nodes.isEmpty()) return Scene(em * 4, em * 2, listOf(Words(listOf("(empty)"), em * 2, em * 0.35f, em, Paint(Ink.SOFT))), em)
        // Each node's size, from its words and its shape.
        for (n in f.nodes.values) {
            val lines = wrap(n.label, textSize, em * 14f, m)
            val tw = max(widest(lines, textSize, m), em * 1.2f)
            val th = lines.size * textSize * LINE
            var w = tw + em * 1.8f
            var h = th + em * 1.1f
            when (n.shape) {
                Shape.DIAMOND -> { w = tw * 1.5f + em * 2.2f; h = th * 1.5f + em * 1.8f }
                Shape.CIRCLE -> { val d = max(tw, th) + em * 2f; w = d; h = d }
                Shape.STADIUM -> w += h * 0.4f
                Shape.HEXAGON, Shape.PARALLELOGRAM -> w += em * 1.4f
                Shape.SUBROUTINE -> w += em * 0.8f
                Shape.CYLINDER -> h += em * 0.8f
                else -> {}
            }
            val v = V(n.id, n, 0f, 0f, if (vertical) w else h, if (vertical) h else w, groupsOf(n)).also { it.lines = lines; it.w = w; it.h = h }
            vs.add(v)
            byId[n.id] = v
        }
        // The edges to lay out (a node to itself: drawn beside it, not laid out).
        val loops = f.edges.filter { it.from == it.to }
        val edges = f.edges.filter { it.from != it.to }
        val reversed = breakCycles(edges)
        rank(edges, reversed)
        // An edge over several layers: a point in each layer between.
        val chains = HashMap<Edge, List<V>>()
        for (e in edges) {
            val back = e in reversed
            val a = byId[if (back) e.to else e.from]!!
            val b = byId[if (back) e.from else e.to]!!
            val chain = ArrayList<V>()
            chain.add(a)
            val common = a.path.zip(b.path).takeWhile { it.first === it.second }.map { it.first }
            for (r in a.rank + 1 until b.rank) {
                val d = V("~${vs.size}", null, 0f, 0f, em * 0.6f, em * 0.6f, common).also { it.rank = r }
                vs.add(d)
                chain.add(d)
            }
            chain.add(b)
            for (k in 0 until chain.size - 1) { chain[k].outs.add(chain[k + 1]); chain[k + 1].ins.add(chain[k]) }
            chains[e] = chain
        }
        val ranks = order()
        val labels = edges.filter { it.label.isNotEmpty() && it.line != Line.INVISIBLE }
        place(ranks, chains, labels)
        return draw(ranks, edges, loops, chains, reversed)
    }

    /** The edges that close a cycle, walking in the order written: turned around to layer. */
    private fun breakCycles(edges: List<Edge>): Set<Edge> {
        val out = HashMap<String, MutableList<Edge>>()
        for (e in edges) out.getOrPut(e.from) { ArrayList() }.add(e)
        val back = HashSet<Edge>()
        val state = HashMap<String, Int>()
        // (Walked without recursion: a long chain cannot overflow the stack.)
        for (start in f.nodes.keys) {
            if (state[start] != null) continue
            val stack = ArrayList<Pair<String, Int>>()
            stack.add(start to 0)
            state[start] = 1
            while (stack.isNotEmpty()) {
                val (n, i) = stack.last()
                val list = out[n].orEmpty()
                if (i >= list.size) { state[n] = 2; stack.removeAt(stack.size - 1); continue }
                stack[stack.size - 1] = n to i + 1
                val e = list[i]
                when (state[e.to]) {
                    1 -> back.add(e)
                    null -> { state[e.to] = 1; stack.add(e.to to 0) }
                    else -> {}
                }
            }
        }
        return back
    }

    /** Each node's layer: after the deepest of those that point to it (by their edges' length). */
    private fun rank(edges: List<Edge>, reversed: Set<Edge>) {
        val ins = HashMap<String, MutableList<Pair<String, Int>>>()
        val indeg = HashMap<String, Int>()
        val outs = HashMap<String, MutableList<String>>()
        for (e in edges) {
            val (a, b) = if (e in reversed) e.to to e.from else e.from to e.to
            ins.getOrPut(b) { ArrayList() }.add(a to e.length)
            outs.getOrPut(a) { ArrayList() }.add(b)
            indeg[b] = (indeg[b] ?: 0) + 1
        }
        val queue = ArrayDeque(f.nodes.keys.filter { (indeg[it] ?: 0) == 0 })
        val left = HashMap(indeg)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val v = byId[n]!!
            v.rank = ins[n].orEmpty().maxOfOrNull { (a, len) -> byId[a]!!.rank + len } ?: 0
            for (b in outs[n].orEmpty()) { left[b] = left[b]!! - 1; if (left[b] == 0) queue.addLast(b) }
        }
    }

    /** The layers, each in its order: by where neighbours are, a subgraph's nodes together, the fewest crossings kept. */
    private fun order(): List<MutableList<V>> {
        val n = vs.maxOf { it.rank } + 1
        val ranks = List(n) { ArrayList<V>() }
        // At first: in the order met walking from the first layer (as written).
        val seen = HashSet<V>()
        val stack = ArrayList<V>()
        for (v in vs.filter { it.node != null && it.ins.isEmpty() } + vs) {
            if (v in seen) continue
            stack.add(v)
            while (stack.isNotEmpty()) {
                val x = stack.removeAt(stack.size - 1)
                if (!seen.add(x)) continue
                ranks[x.rank].add(x)
                for (o in x.outs.asReversed()) if (o !in seen) stack.add(o)
            }
        }
        for (r in ranks) r.forEachIndexed { i, v -> v.order = i }
        var best = ranks.map { ArrayList(it) }
        var bestX = crossings(ranks)
        for (sweep in 0 until 8) {
            val down = sweep % 2 == 0
            val idx = if (down) (1 until n) else (n - 2 downTo 0)
            for (r in idx) {
                val layer = ranks[r]
                val bc = HashMap<V, Float>()
                for (v in layer) {
                    val ns = if (down) v.ins else v.outs
                    bc[v] = if (ns.isEmpty()) v.order.toFloat() else ns.map { it.order.toFloat() }.average().toFloat()
                }
                sortClustered(layer, bc)
            }
            val x = crossings(ranks)
            if (x < bestX) { bestX = x; best = ranks.map { ArrayList(it) } }
        }
        for (r in best) r.forEachIndexed { i, v -> v.order = i }
        return best
    }

    /** [layer] sorted by [bc], each subgraph's nodes next to one another (the subgraph where its nodes' mean is). */
    private fun sortClustered(layer: MutableList<V>, bc: Map<V, Float>) {
        val depth = layer.maxOf { it.path.size }
        val mean = HashMap<Group, Float>()
        for (g in layer.flatMap { it.path }.distinct()) mean[g] = layer.filter { g in it.path }.map { bc[it]!! }.average().toFloat()
        val cmp = Comparator<V> { a, b ->
            for (d in 0 until depth) {
                val ga = a.path.getOrNull(d)
                val gb = b.path.getOrNull(d)
                if (ga === gb) continue
                val ka = ga?.let { mean[it] } ?: bc[a]!!
                val kb = gb?.let { mean[it] } ?: bc[b]!!
                if (ka != kb) return@Comparator ka.compareTo(kb)
                // (The same place: the group's first (as written) first, then a node before a group.)
                return@Comparator (ga?.line ?: Int.MAX_VALUE).compareTo(gb?.line ?: Int.MAX_VALUE)
            }
            val c = bc[a]!!.compareTo(bc[b]!!)
            if (c != 0) c else a.order.compareTo(b.order)
        }
        layer.sortWith(cmp)
        layer.forEachIndexed { i, v -> v.order = i }
    }

    private fun crossings(ranks: List<List<V>>): Int {
        var x = 0
        for (r in 0 until ranks.size - 1) {
            val es = ranks[r].flatMap { a -> a.outs.map { a.order to it.order } }
            for (i in es.indices) for (j in i + 1 until es.size) {
                val (a1, b1) = es[i]; val (a2, b2) = es[j]
                if ((a1 - a2) * (b1 - b2) < 0) x++
            }
            if (x > 100_000) return x
        }
        return x
    }

    /** How far apart two neighbours in a layer must be: their halves, a gap, more where a subgraph's edge is between. */
    private fun sep(a: V, b: V): Float {
        val common = a.path.zip(b.path).takeWhile { it.first === it.second }.size
        val edges = (a.path.size - common) + (b.path.size - common)
        // (Across, the side of a subgraph its title is on: room for it, when across is down the page.)
        val titles = if (vertical) 0 else b.path.drop(common).count { it.title.isNotEmpty() }
        val gap = if (a.node == null || b.node == null) em * 0.7f else nodeSep
        return a.uSize / 2 + b.uSize / 2 + gap + edges * groupPad + titles * titleH
    }

    private fun place(ranks: List<MutableList<V>>, chains: Map<Edge, List<V>>, labels: List<Edge>) {
        // Along: layer after layer, each as deep as its deepest node, with room between for labels and subgraphs' edges.
        val nR = ranks.size
        val starts = IntArray(nR); val ends = IntArray(nR)
        val firstRank = HashMap<Group, Int>(); val lastRank = HashMap<Group, Int>()
        for (v in vs) if (v.node != null) for (g in v.path) { firstRank[g] = min(firstRank[g] ?: v.rank, v.rank); lastRank[g] = max(lastRank[g] ?: v.rank, v.rank) }
        for (r in firstRank.values) starts[r]++
        for (r in lastRank.values) ends[r]++
        val labelAt = FloatArray(nR)
        for (e in labels) {
            val ch = chains[e] ?: continue
            val r = ch.first().rank
            val ls = wrap(e.label, labelSize, em * 12f, m)
            val need = if (vertical) ls.size * labelSize * LINE + em * 0.6f else widest(ls, labelSize, m) + em * 1.0f
            labelAt[r] = max(labelAt[r], need)
        }
        var at = em * 0.5f + starts[0] * (groupPad + if (vertical) titleH else 0f)
        for (r in 0 until nR) {
            val size = ranks[r].maxOfOrNull { it.vSize } ?: 0f
            for (v in ranks[r]) v.v = at + size / 2
            if (r < nR - 1) at += size + em * 2.4f + labelAt[r] + ends[r] * groupPad + starts[r + 1] * (groupPad + if (vertical) titleH else 0f)
        }
        // Across: packed in order, then drawn toward their neighbours, a few times, never closer than they may be.
        for (layer in ranks) {
            var x = 0f
            for ((i, v) in layer.withIndex()) { if (i > 0) x += sep(layer[i - 1], v); v.u = x }
        }
        for (pass in 0 until 12) {
            val down = pass % 2 == 0
            for (r in if (down) (0 until nR) else (nR - 1 downTo 0)) {
                val layer = ranks[r]
                val want = layer.map { v ->
                    val ns = v.ins + v.outs
                    if (ns.isEmpty()) v.u else (ns.sumOf { it.u.toDouble() } / ns.size).toFloat()
                }
                // (The nearest that keeps their order and their distances: from the left, from the right, the mean of the two.)
                val l = FloatArray(layer.size)
                for (i in layer.indices) l[i] = if (i == 0) want[i] else max(want[i], l[i - 1] + sep(layer[i - 1], layer[i]))
                val rr = FloatArray(layer.size)
                for (i in layer.indices.reversed()) rr[i] = if (i == layer.size - 1) want[i] else min(want[i], rr[i + 1] - sep(layer[i], layer[i + 1]))
                for (i in layer.indices) layer[i].u = (l[i] + rr[i]) / 2
            }
        }
    }

    // ── Drawn ──

    private fun xy(u: Float, v: Float): Pair<Float, Float> = when (f.direction) {
        Direction.TB -> u to v
        Direction.BT -> u to -v
        Direction.LR -> v to u
        Direction.RL -> -v to u
    }

    private class Box(val x: Float, val y: Float, val w: Float, val h: Float) {
        fun hits(o: Box, pad: Float = 0f) = x < o.x + o.w + pad && o.x < x + w + pad && y < o.y + o.h + pad && o.y < y + h + pad
    }

    private fun draw(ranks: List<List<V>>, edges: List<Edge>, loops: List<Edge>, chains: Map<Edge, List<V>>, reversed: Set<Edge>): Scene {
        val boxes = HashMap<V, Box>()
        for (v in vs) {
            val (cx, cy) = xy(v.u, v.v)
            boxes[v] = Box(cx - (if (vertical) v.uSize else v.vSize) / 2, cy - (if (vertical) v.vSize else v.uSize) / 2, if (vertical) v.uSize else v.vSize, if (vertical) v.vSize else v.uSize)
        }
        val marks = ArrayList<Mark>()
        // Subgraphs: around their nodes (and the subgraphs in them), outermost first.
        val groupBox = HashMap<Group, Box>()
        fun groupBox(g: Group): Box? {
            groupBox[g]?.let { return it }
            val inner = g.nodes.mapNotNull { byId[it]?.let { v -> boxes[v] } } + g.groups.mapNotNull { groupBox(it) }
            if (inner.isEmpty()) return null
            val x0 = inner.minOf { it.x } - groupPad; val y0 = inner.minOf { it.y } - groupPad - (if (g.title.isNotEmpty()) titleH else 0f)
            val x1 = inner.maxOf { it.x + it.w } + groupPad; val y1 = inner.maxOf { it.y + it.h } + groupPad
            val tw = if (g.title.isEmpty()) 0f else m.width(g.title, em * 0.9f, true) + groupPad * 2
            return Box(x0, y0, max(x1 - x0, tw), y1 - y0).also { groupBox[g] = it }
        }
        fun all(gs: List<Group>): List<Group> = gs.flatMap { listOf(it) + all(it.groups) }
        for (g in all(f.groups).sortedBy { it.depth }) {
            val b = groupBox(g) ?: continue
            marks.add(Figure(Shape.RECT, b.x, b.y, b.w, b.h, Paint(Ink.GROUP, g.style.fill), Paint(Ink.GROUP_LINE, g.style.stroke), em * 0.06f))
            if (g.title.isNotEmpty()) marks.add(Words(listOf(g.title), b.x + groupPad, b.y + groupPad * 0.5f, em * 0.9f, Paint(Ink.SOFT, g.style.color), bold = true, left = true))
        }
        // Edges: from the side of a node they leave by to the side they come in by, through their points.
        val taken = ArrayList<Box>()
        taken.addAll(vs.filter { it.node != null }.map { boxes[it]!! })
        val labelMarks = ArrayList<Mark>()
        // (Several edges on one side of a box: spread along it, each its own place, in the order of where they go.)
        val outPort = HashMap<Edge, Float>()
        val inPort = HashMap<Edge, Float>()
        val laid = edges.filter { it.line != Line.INVISIBLE && chains[it] != null }
        for (v in vs) {
            val n = v.node ?: continue
            val spread = n.shape !in setOf(Shape.DIAMOND, Shape.CIRCLE)
            fun ports(list: List<Pair<Edge, V>>, into: HashMap<Edge, Float>) {
                val sorted = list.sortedWith(compareBy({ it.second.u }, { it.first.src }))
                for ((i, pair) in sorted.withIndex())
                    into[pair.first] = if (!spread || sorted.size == 1) 0f else (i + 1f) / (sorted.size + 1f) * v.uSize * 0.7f - v.uSize * 0.35f
            }
            ports(laid.mapNotNull { e -> chains[e]!!.let { ch -> if (ch.first() === v) e to ch[1] else null } }, outPort)
            ports(laid.mapNotNull { e -> chains[e]!!.let { ch -> if (ch.last() === v) e to ch[ch.size - 2] else null } }, inPort)
        }
        for (e in laid) {
            val ch = chains[e]!!
            val a = ch.first(); val b = ch.last()
            // Its points along the flow: where it leaves, where it passes each layer between, where it comes in.
            val us = ArrayList<Float>(); val vv = ArrayList<Float>()
            us.add(a.u + (outPort[e] ?: 0f)); vv.add(a.v + a.vSize / 2)
            for (d in ch.subList(1, ch.size - 1)) { us.add(d.u); vv.add(d.v) }
            us.add(b.u + (inPort[e] ?: 0f)); vv.add(b.v - b.vSize / 2)
            // (Cubic curves between them, leaving and arriving along the flow: no overshoot, no knot.)
            val pts = ArrayList<Float>()
            fun add(u: Float, v: Float) { val (x, y) = xy(u, v); pts.add(x); pts.add(y) }
            // (An edge against the flow, or a second between the same two nodes: bowed out to one side, not over the other.)
            val pair = laid.count { o -> chains[o]!!.let { it.first() === a && it.last() === b } }
            val bow = if (e in reversed && pair > 1) -em * 2.2f else 0f
            add(us[0], vv[0])
            for (i in 0 until us.size - 1) {
                val dv = (vv[i + 1] - vv[i]) * 0.5f
                add(us[i] + (if (i == 0) bow else 0f), vv[i] + dv); add(us[i + 1] + (if (i == us.size - 2) bow else 0f), vv[i + 1] - dv); add(us[i + 1], vv[i + 1])
            }
            var p = pts.toFloatArray()
            if (e in reversed) p = reversePoints(p)
            val width = if (e.line == Line.THICK) em * 0.16f else em * 0.075f
            marks.add(Stroke(p, true, Paint(Ink.EDGE), width, e.line == Line.DOTTED, e.head, e.tail))
            if (e.label.isNotEmpty()) labelMarks.addAll(label(e.label, flatten(p, true), taken))
        }
        // A node's edge to itself: a loop on its side.
        for (e in loops) {
            if (e.line == Line.INVISIBLE) continue
            val b = boxes[byId[e.from]!!]!!
            val out = em * 1.6f
            // (On the side the flow does not use: right when it goes down, above when it goes across.)
            val r = if (vertical) b.x + b.w else b.x + b.w / 2
            val cy = if (vertical) b.y + b.h / 2 else b.y
            val p = if (vertical) floatArrayOf(r, cy - b.h * 0.22f, r + out, cy - b.h * 0.6f, r + out, cy + b.h * 0.6f, r, cy + b.h * 0.22f)
                else floatArrayOf(r + b.w * 0.18f, cy, r + b.w * 0.45f, cy - out, r - b.w * 0.45f, cy - out, r - b.w * 0.18f, cy)
            marks.add(Stroke(p, true, Paint(Ink.EDGE), if (e.line == Line.THICK) em * 0.16f else em * 0.075f, e.line == Line.DOTTED, e.head, e.tail))
            if (e.label.isNotEmpty()) {
                val ls = wrap(e.label, labelSize, em * 10f, m)
                val lw = widest(ls, labelSize, m)
                val lh = ls.size * labelSize * LINE
                val lx = if (vertical) r + out + em * 0.2f else r - lw / 2 - em * 0.25f
                val ly = if (vertical) cy - lh / 2 else cy - out * 0.75f - lh - em * 0.1f
                labelMarks.add(Figure(Shape.RECT, lx, ly, lw + em * 0.5f, lh, Paint(Ink.LABEL_BACK), Paint(Ink.LABEL_BACK), 0f))
                labelMarks.add(Words(ls, lx + em * 0.25f, ly, labelSize, Paint(Ink.SOFT), left = true))
            }
        }
        marks.addAll(labelMarks)
        // Nodes, over the edges.
        for (v in vs) {
            val n = v.node ?: continue
            val b = boxes[v]!!
            val sw = n.style.strokeWidth?.let { it * em / 16f } ?: em * 0.08f
            marks.add(Figure(n.shape, b.x, b.y, b.w, b.h, Paint(Ink.NODE, n.style.fill), Paint(Ink.NODE_LINE, n.style.stroke), sw))
            val th = v.lines.size * textSize * LINE
            marks.add(Words(v.lines, b.x + b.w / 2, b.y + (b.h - th) / 2, textSize, Paint(Ink.TEXT, n.style.color)))
        }
        return normalized(marks, em, m)
    }

    /** [text] on the line [p] (flattened): at its middle, or the nearest place along it where it covers no node or other label. */
    private fun label(text: String, p: FloatArray, taken: MutableList<Box>): List<Mark> {
        val ls = wrap(text, labelSize, em * 12f, m)
        val w = widest(ls, labelSize, m) + em * 0.6f
        val h = ls.size * labelSize * LINE + em * 0.2f
        // (Lengths along the line.)
        val n = p.size / 2
        val acc = FloatArray(n)
        for (i in 1 until n) acc[i] = acc[i - 1] + hypot(p[i * 2] - p[i * 2 - 2], p[i * 2 + 1] - p[i * 2 - 1])
        fun at(t: Float): Pair<Float, Float> {
            val target = acc[n - 1] * t
            var i = 1
            while (i < n - 1 && acc[i] < target) i++
            val seg = (acc[i] - acc[i - 1]).coerceAtLeast(1e-3f)
            val k = ((target - acc[i - 1]) / seg).coerceIn(0f, 1f)
            return (p[i * 2 - 2] + (p[i * 2] - p[i * 2 - 2]) * k) to (p[i * 2 - 1] + (p[i * 2 + 1] - p[i * 2 - 1]) * k)
        }
        var chosen: Box? = null
        for (t in floatArrayOf(0.5f, 0.42f, 0.58f, 0.34f, 0.66f, 0.26f, 0.74f)) {
            val (cx, cy) = at(t)
            val b = Box(cx - w / 2, cy - h / 2, w, h)
            if (taken.none { it.hits(b, em * 0.1f) }) { chosen = b; break }
        }
        // (Nowhere free along it: beside its middle, to the side, until it is.)
        if (chosen == null) {
            val (cx, cy) = at(0.5f)
            var dx = 0f
            var b = Box(cx - w / 2, cy - h / 2, w, h)
            var tries = 0
            while (taken.any { it.hits(b, em * 0.1f) } && tries < 40) { dx += em * 0.5f; b = Box(cx - w / 2 + (if (tries % 2 == 0) dx else -dx), cy - h / 2, w, h); tries++ }
            chosen = b
        }
        taken.add(chosen)
        return listOf(
            Figure(Shape.RECT, chosen.x, chosen.y, chosen.w, chosen.h, Paint(Ink.LABEL_BACK), Paint(Ink.LABEL_BACK), 0f),
            Words(ls, chosen.x + chosen.w / 2, chosen.y + em * 0.1f, labelSize, Paint(Ink.SOFT)),
        )
    }

    private fun reversePoints(p: FloatArray): FloatArray {
        val n = p.size / 2
        return FloatArray(p.size) { i -> val k = n - 1 - i / 2; p[k * 2 + i % 2] }
    }
}
