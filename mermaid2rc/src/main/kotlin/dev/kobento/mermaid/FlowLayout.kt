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
/** Words that say no (a failure, a refusal), and yes: what an edge's label or a state's name says. */
private val NEG = Regex("""(?i)(^|[^a-z])(no|not|false|fail\w*|error\w*|reject\w*|invalid|den(y|ied)|timeout|abort\w*|cancel\w*)([^a-z]|$)""")
private val POS = Regex("""(?i)(^|[^a-z])(yes|true|ok|success\w*|succeed\w*|done|complete\w*|pass\w*|approved?|accept\w*)([^a-z]|$)""")

internal class FlowLayout(private val f: Flowchart, private val em: Float, private val m: Metrics) {
    private val vertical = f.direction == Direction.TB || f.direction == Direction.BT
    private val textSize = em
    private val labelSize get() = if (f.kind == GraphKind.ER) em else em * 0.85f
    private val nodeSep get() = when (f.kind) { GraphKind.STATE -> em * 3.4f; GraphKind.REQUIREMENT -> em * 3.6f; GraphKind.FLOW -> if (vertical) em * 2.2f else em * 3.4f; else -> em * 2.2f }
    private val groupPad get() = if (f.kind == GraphKind.STATE) em * 1.6f else em * 0.9f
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
        /** A sectioned box's columns' widths (per section line's cells). */
        var cols = FloatArray(0)
    }

    // (A subgraph named as an edge's end: the edge laid out to a node in it, drawn to its border.)
    private val groupIds: Map<String, Group> = HashMap<String, Group>().also { map -> fun walk(gs: List<Group>) { for (g in gs) { map[g.id] = g; walk(g.groups) } }; walk(f.groups) }
    private val nodes = f.nodes.values.filter { it.id !in groupIds || it.label != it.id || it.shape != Shape.RECT }
    private val intoGroup = HashMap<Edge, Group>()
    /** Links not to be straightened: edges back, and those to or from a subgraph (they meet its border, not the node). */
    private val loose = HashSet<Pair<V, V>>()
    /** Edges back: drawn in a lane at the side, so they pull nothing toward them. */
    private val backPairs = HashSet<Pair<V, V>>()
    /** Pairs joined by an edge out of a subgraph. */
    private val groupPairs = HashSet<Pair<V, V>>()
    /** Pairs joined by an edge (or a piece of one) going forward. */
    private val forwardPairs = HashSet<Pair<V, V>>()
    private val fromGroup = HashMap<Edge, Group>()
    private fun allNodes(g: Group): List<String> = g.nodes.filter { byIdOk(it) } + g.groups.flatMap { allNodes(it) }
    private fun byIdOk(id: String) = nodes.any { it.id == id }
    private val sectionSize get() = if (f.kind == GraphKind.ER) em * 1.08f else em
    /** Between a card's columns. */
    private val colGap get() = if (f.kind == GraphKind.ER) em * 3.7f else em * 2.2f
    /** Before an entity's key column (narrower: it is set at the right). */
    private val keyGap get() = if (f.kind == GraphKind.ER) em * 1.9f else colGap
    private val er get() = f.kind == GraphKind.ER
    private val captionSize = em * 0.78f

    private val vs = ArrayList<V>()
    private val byId = HashMap<String, V>()

    private fun groupsOf(n: Node?): List<Group> {
        val out = ArrayList<Group>()
        var g = n?.group
        while (g != null) { out.add(0, g); g = g.parent }
        return out
    }

    fun layout(): Scene {
        if (nodes.isEmpty()) return emptyScene(em)
        // Each node's size, from its words and its shape.
        for (n in nodes) {
            val sectioned = n.sections.isNotEmpty()
            val lines = if (n.label.isEmpty()) emptyList() else wrap(n.label, textSize, em * 14f, m, true)
            var tw = max(widest(lines, textSize, m, true), em * 1.2f)
            var th = lines.size * textSize * LINE
            // (A class's stereotype is over its box, not in it.)
            if (n.caption.isNotEmpty() && f.kind != GraphKind.CLASS) { tw = max(tw, m.width(n.caption, captionSize, false)); th += captionSize * LINE }
            var cols = FloatArray(0)
            val plain = n.shape in setOf(Shape.RECT, Shape.ROUND, Shape.STADIUM, Shape.SUBROUTINE, Shape.CYLINDER, Shape.PERSON, Shape.DOCUMENT)
            val state = f.kind == GraphKind.STATE
            var w = if (state) max(tw + em * 4.9f, if (plain) em * 7.9f else 0f) else max(tw + em * 2.6f, if (plain) em * 7f else 0f)
            var h = th + em * 1.7f
            // (An entity with no rows: its head alone.)
            if (er && !sectioned) h = headH(n, lines)
            if (sectioned) {
                // (A card: its name on a coloured head, its rows under it, in columns.)
                val cells = n.sections.flatten().map { cellsOf(it) }
                cols = if (cells.isEmpty()) FloatArray(0) else FloatArray(cells.maxOf { it.size }) { c -> cells.maxOf { r -> r.getOrNull(c)?.let { m.width(it, sectionSize, false) } ?: 0f } }
                val rowW = cols.sum() + (cols.size - 1).coerceAtLeast(0) * colGap - (if (er && cols.size >= 3) colGap - keyGap else 0f)
                w = max(w, rowW + em * 2.35f)
                // (A requirement: roomy, never narrow.)
                if (f.kind == GraphKind.REQUIREMENT) w = max(w, max(rowW + em * 6.5f, em * 13.8f))
                h = headH(n, lines) + (if (er) em * 0.6f else em * 0.9f) + cells.size.coerceAtLeast(1) * rowStep + (if (er) em * 0.45f else em * 0.7f)
            }
            when (n.shape) {
                Shape.START -> { w = em * 1.1f; h = w }
                Shape.STOP -> { w = em * 1.35f; h = w }
                Shape.FORK -> { w = if (vertical) em * 5f else em * 0.45f; h = if (vertical) em * 0.45f else em * 5f }
                Shape.DOCUMENT -> h += em * 0.5f
                Shape.PERSON -> h += em * 1.8f
                Shape.DIAMOND -> if (state && n.label.isBlank()) { w = em * 4.7f; h = em * 2.8f } else { w = tw * 1.5f + em * 2.6f; h = (th * 1.5f + em * 1.8f) * (if (vertical) 1.5f else 1f) }
                Shape.CIRCLE -> { val d = max(tw, th) + em * 2f; w = d; h = d }
                Shape.HEXAGON, Shape.PARALLELOGRAM -> w += em * 1.4f
                Shape.CYLINDER -> h += em * 0.5f
                Shape.NOTE -> { w = tw + em * 2f; h = th + em * 1.3f }
                else -> {}
            }
            val v = V(n.id, n, 0f, 0f, if (vertical) w else h, if (vertical) h else w, groupsOf(n)).also { it.lines = lines; it.w = w; it.h = h; it.cols = cols }
            vs.add(v)
            byId[n.id] = v
        }
        // (Entities all as wide as the widest: a column of cards.)
        if (f.kind == GraphKind.ER) {
            // (Their columns too: each as wide as in the widest.)
            val n = vs.maxOf { it.cols.size }
            val shared = FloatArray(n) { c -> vs.maxOf { it.cols.getOrElse(c) { 0f } } }
            val sharedW = if (n == 0) 0f else shared.sum() + (n - 1) * colGap - (if (n >= 3) colGap - keyGap else 0f) + em * 2.9f
            val wide = max(sharedW, vs.filter { it.node?.shape != Shape.NOTE }.maxOfOrNull { it.w } ?: 0f)
            for ((i, v) in vs.withIndex()) if (v.node?.shape != Shape.NOTE) vs[i] = V(v.id, v.node, 0f, 0f, if (vertical) wide else v.h, if (vertical) v.h else wide, v.path).also { c -> c.lines = v.lines; c.w = wide; c.h = v.h; c.cols = if (v.cols.isEmpty()) v.cols else shared; byId[v.id] = c }
        }
        // (A C4 diagram with boundaries: a grid, as Mermaid lays it out.)
        if (f.kind == GraphKind.ARCHITECTURE && f.edges.any { it.sides.isNotEmpty() }) return archGrid()
        if (f.kind == GraphKind.C4 && f.groups.any { g -> vs.any { it.node != null && g in it.path } }) return c4Grid()
        // An edge to or from a subgraph: to the first node in it, from the last (drawn to its border).
        val mapped = f.edges.mapNotNull { e ->
            val gt = groupIds[e.to]?.takeIf { e.to !in byId }
            val gf = groupIds[e.from]?.takeIf { e.from !in byId }
            if (gt == null && gf == null) return@mapNotNull e
            val to = gt?.let { allNodes(it).firstOrNull() } ?: e.to
            val from = gf?.let { allNodes(it).lastOrNull() } ?: e.from
            if (to !in byId || from !in byId) return@mapNotNull null
            Edge(from, to, e.label, e.line, e.head, e.tail, e.length, e.src, e.startText, e.endText).also { c ->
                c.style = e.style
                if (gt != null) intoGroup[c] = gt
                if (gf != null) fromGroup[c] = gf
            }
        }
        // The edges to lay out (a node to itself: drawn beside it, not laid out).
        val loops = mapped.filter { it.from == it.to && it !in intoGroup && it !in fromGroup }
        val edges = mapped.filter { it.from != it.to }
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
            // (An edge back: drawn around the side, in a lane of its own, not through the layers.)
            if (!back) for (r in a.rank + 1 until b.rank) {
                val d = V("~${vs.size}", null, 0f, 0f, em * 0.6f, em * 0.6f, common).also { it.rank = r }
                vs.add(d)
                chain.add(d)
            }
            chain.add(b)
            for (k in 0 until chain.size - 1) { chain[k].outs.add(chain[k + 1]); chain[k + 1].ins.add(chain[k]); if (!back) forwardPairs.add(chain[k] to chain[k + 1]) }
            chains[e] = chain
            if (back || e in fromGroup) loose.add(a to b)
            if (e in fromGroup) groupPairs.add(a to b)
            if (back) backPairs.add(a to b)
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
        for (start in nodes.map { it.id }) {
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
        val queue = ArrayDeque(nodes.map { it.id }.filter { (indeg[it] ?: 0) == 0 })
        val left = HashMap(indeg)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val v = byId[n]!!
            v.rank = ins[n].orEmpty().maxOfOrNull { (a, len) -> byId[a]!!.rank + len } ?: 0
            for (b in outs[n].orEmpty()) { left[b] = left[b]!! - 1; if (left[b] == 0) queue.addLast(b) }
        }
    }

    /** The layers, each in its order: by where neighbours are, a subgraph's nodes together, the fewest crossings kept. */
    /** How much of the graph [v] leads on to (forward), counted once. */
    private val reach = HashMap<V, Int>()
    private fun reachOf(v: V, on: HashSet<V> = HashSet()): Int = reach[v] ?: if (!on.add(v)) 0 else (v.outs.filter { it.rank > v.rank }.sumOf { 1 + reachOf(it, on) }).also { reach[v] = it }

    private fun order(): List<MutableList<V>> {
        val n = vs.maxOf { it.rank } + 1
        val ranks = List(n) { ArrayList<V>() }
        // At first: in the order met walking from the first layer, what leads on further first (else as written).
        val seen = HashSet<V>()
        val stack = ArrayList<V>()
        for (v in vs.filter { it.node != null && it.ins.isEmpty() } + vs) {
            if (v in seen) continue
            stack.add(v)
            while (stack.isNotEmpty()) {
                val x = stack.removeAt(stack.size - 1)
                if (!seen.add(x)) continue
                ranks[x.rank].add(x)
                for (o in x.outs.sortedByDescending { reachOf(it) }.asReversed()) if (o !in seen) stack.add(o)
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

    /** A layer of nothing but start and end dots (and edges passing). */
    private fun dots(layer: List<V>) = layer.all { it.node == null || it.node.shape == Shape.START || it.node.shape == Shape.STOP } && layer.any { it.node != null }

    private fun place(ranks: List<MutableList<V>>, chains: Map<Edge, List<V>>, labels: List<Edge>) {
        // Along: layer after layer, each as deep as its deepest node, with room between for labels and subgraphs' edges.
        val nR = ranks.size
        val starts = IntArray(nR); val ends = IntArray(nR)
        val firstRank = HashMap<Group, Int>(); val lastRank = HashMap<Group, Int>()
        for (v in vs) if (v.node != null) for (g in v.path) { firstRank[g] = min(firstRank[g] ?: v.rank, v.rank); lastRank[g] = max(lastRank[g] ?: v.rank, v.rank) }
        for (r in firstRank.values) starts[r]++
        for (r in lastRank.values) ends[r]++
        val labelAt = FloatArray(nR)
        // (Down a flowchart, a gap with one label needs less room than one with two side by side.)
        val labelsIn = IntArray(nR)
        for (e in labels) chains[e]?.let { labelsIn[it.first().rank]++ }
        for (e in labels) {
            val ch = chains[e] ?: continue
            val r = ch.first().rank
            val ls = wrap(e.label, labelSize, em * 12f, m)
            val need = if (vertical) ls.size * labelSize * LINE + (if (f.kind == GraphKind.STATE) em * 1.7f else (if (f.kind == GraphKind.FLOW && vertical && labelsIn[r] < 2) 0f else em * 0.6f)) else widest(ls, labelSize, m) + em * 1.0f
            labelAt[r] = max(labelAt[r], need)
        }
        // (Entities: a card with no rows that leads nowhere, a lookup, hangs closer under the one it belongs to.)
        var at = em * 0.5f + starts[0] * (groupPad + if (vertical) titleH else 0f)
        for (r in 0 until nR) {
            val size = ranks[r].maxOfOrNull { it.vSize } ?: 0f
            // (Requirements: a rank's cards hung from one line, their tops; others centred on it.)
            for (v in ranks[r]) v.v = at + if (f.kind == GraphKind.REQUIREMENT && v.node != null) v.vSize / 2 else size / 2
            // (Down the page, a decision that parts in two: its ways leave its side tips, halfway down
            // it, so below them only the tip's lower part is in the way, not its whole half.)
            val split = { v: V -> vertical && f.kind == GraphKind.FLOW && v.node?.shape == Shape.DIAMOND && v.outs.count { it.rank > v.rank } >= 2 }
            // (A store that will hang under its reader's side, not in this row: not counted.)
            val hung = { v: V -> v.node?.shape == Shape.CYLINDER && v.outs.isEmpty() && v.ins.size == 1 }
            val below = if (ranks[r].any(split)) ranks[r].filter { !hung(it) }.maxOfOrNull { if (split(it)) it.vSize * 0.15f else it.vSize / 2 } ?: 0f else size / 2
            if (r < nR - 1) at -= size / 2 - below
            if (r < nR - 1) at += size + em * (if (f.kind == GraphKind.ER) (if (ranks[r + 1].all { it.node != null && it.node.sections.isEmpty() && it.outs.isEmpty() }) 3.2f else 4.6f) else if (f.kind == GraphKind.REQUIREMENT) 1.4f else if (f.kind == GraphKind.STATE) (if (dots(ranks[r]) || dots(ranks[r + 1])) 1.6f else 2.1f) else (if (vertical) (if (f.kind == GraphKind.FLOW) 2.6f else 3.0f) else 2.2f)) + labelAt[r] + ends[r] * groupPad + starts[r + 1] * (groupPad + if (vertical) titleH else 0f)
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
                    val ns = v.ins.filter { (it to v) !in backPairs } + v.outs.filter { (v to it) !in backPairs }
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
        straighten(ranks)
        keepOut(ranks)
        // (Down the page, an end beside where it comes from (a store read on the way): hung just
        // under that one's side, not a whole layer down, where nothing else is there.)
        if (vertical && f.kind == GraphKind.FLOW) for (v in vs) {
            val n = v.node ?: continue
            if (n.shape != Shape.CYLINDER || v.outs.isNotEmpty() || v.ins.size != 1 || n.group != null) continue
            val p = v.ins.single()
            if (p.node == null || p.rank != v.rank - 1 || p.outs.size < 2) continue
            if (kotlin.math.abs(v.u - p.u) <= (p.uSize + v.uSize) / 2) continue
            val nv = p.v + p.vSize / 2 + em * 0.25f + v.vSize / 2
            val free = vs.none { o -> o !== v && o !== p && o.node != null &&
                kotlin.math.abs(o.u - v.u) < (o.uSize + v.uSize) / 2 + em * 0.5f && o.v + o.vSize / 2 > nv - v.vSize / 2 - em * 0.5f && o.v - o.vSize / 2 < v.v + v.vSize / 2 }
            if (free) v.v = nv
        }
    }

    /**
     * Links made straight: a node with one way in put right under it (a node with one way out
     * right over it), where its neighbours in its layer leave room; one child of a parent with
     * several, the first that fits. A few times over, down then up.
     */
    private fun straighten(ranks: List<MutableList<V>>) {
        /** A decision with two ways on, side by side, both somewhere (not an end): centred between them, they are not pulled under it. */
        fun fork(v: V): List<V>? {
            if (v.node?.shape != Shape.DIAMOND) return null
            val kids = v.outs.filter { (v to it) in forwardPairs && (v to it) !in groupPairs && it.rank == v.rank + 1 }.distinct()
            if (kids.size != 2 || !kids.all { k -> k.node != null && k.node.shape != Shape.START && k.node.shape != Shape.STOP }) return null
            val next = ranks[v.rank + 1]
            return kids.takeIf { kotlin.math.abs(next.indexOf(it[0]) - next.indexOf(it[1])) == 1 }
        }
        fun fits(v: V, u: Float): Boolean {
            val layer = ranks[v.rank]; val i = layer.indexOf(v)
            val prev = layer.getOrNull(i - 1); val next = layer.getOrNull(i + 1)
            return (prev == null || u - prev.u >= sep(prev, v) - 0.01f) && (next == null || next.u - u >= sep(v, next) - 0.01f)
        }
        /** [v] moved to [u], those beyond it in its layer pushed on as far as they must be; false (nothing moved) if those before it are in the way. */
        fun push(v: V, u: Float): Boolean {
            val layer = ranks[v.rank]; val i = layer.indexOf(v)
            if (u > v.u) {
                val prev = layer.getOrNull(i - 1)
                if (prev != null && u - prev.u < sep(prev, v) - 0.01f) return false
                var at = u
                for (j in i + 1 until layer.size) { at = max(layer[j].u, at + sep(layer[j - 1], layer[j])); layer[j].u = at }
            } else {
                val next = layer.getOrNull(i + 1)
                if (next != null && next.u - u < sep(v, next) - 0.01f) return false
                var at = u
                for (j in i - 1 downTo 0) { at = min(layer[j].u, at - sep(layer[j], layer[j + 1])); layer[j].u = at }
            }
            return true
        }
        // (The ways forward: an edge back between the same two does not hide one forward.)
        fun ins(v: V) = v.ins.filter { (it to v) in forwardPairs }.distinct()
        fun outs(v: V) = v.outs.filter { (v to it) in forwardPairs }.distinct()
        // (Pulled into line: what an edge forward joins, not out of a subgraph.)
        val ok = { a: V, b: V -> (a to b) in forwardPairs && (a to b) !in groupPairs && b.rank == a.rank + 1 }
        repeat(3) {
            // (A subgraph's ways out: balanced under it, where they can move together.)
            for (layer in ranks) for (p in layer) {
                val kids = outs(p).filter { (p to it) in groupPairs && it.rank == p.rank + 1 && ins(it).size == 1 }
                if (kids.size < 2) continue
                val next = ranks[p.rank + 1]
                val idx = kids.map { next.indexOf(it) }.sorted()
                if (idx.last() - idx.first() != kids.size - 1) continue
                val d = p.u - kids.map { it.u }.average().toFloat()
                val before = next.getOrNull(idx.first() - 1); val after = next.getOrNull(idx.last() + 1)
                val first = next[idx.first()]; val last = next[idx.last()]
                if ((before == null || first.u + d - before.u >= sep(before, first) - 0.01f) && (after == null || after.u - (last.u + d) >= sep(last, after) - 0.01f))
                    for (k in kids) k.u += d
            }
            val done = HashSet<V>()
            for (layer in ranks) for (v in layer) {
                val p = ins(v).singleOrNull()?.takeIf { ok(it, v) } ?: continue
                if (fork(p) != null) continue
                if (p in done) continue
                if (kotlin.math.abs(p.u - v.u) < 0.01f) { done.add(p); continue }
                // (A centred decision stays where its branches put it: what leads to it comes over it.)
                if (fork(v) != null) { if (outs(p).size == 1 || outs(p).filter { ok(p, it) }.maxByOrNull { reachOf(it) } === v) { if (fits(p, v.u) || push(p, v.u)) p.u = v.u }; done.add(p); continue }
                if (fits(v, p.u) || push(v, p.u)) { v.u = p.u; done.add(p) }
                else if (outs(p).size == 1 && fits(p, v.u)) { p.u = v.u; done.add(p) }
            }
            // (What leads straight down to a centred decision: in line over it, up the chain.)
            val anchored = HashSet<V>()
            for (layer in ranks.reversed()) for (v in layer) {
                val kids = outs(v).filter { ok(v, it) }
                val forked = fork(v)
                if (forked != null) {
                    // (Each way out past its corner, so it leaves the corner across, then turns.)
                    val (a, b) = forked.sortedBy { it.u }
                    val reach = if (vertical) v.uSize / 2 + em * 3f else v.uSize / 2 + em * 1.5f
                    if (b.u - a.u < reach * 2) { val c = (a.u + b.u) / 2; push(a, c - reach); push(b, c + reach); a.u = min(a.u, c - reach); b.u = max(b.u, c + reach) }
                    val mid = (a.u + b.u) / 2
                    if (fits(v, mid) || push(v, mid)) { v.u = mid; anchored.add(v); continue }
                }
                // (Else in line with the way on that leads furthest, the first written of those.)
                // (An end leads nowhere: never the one to follow when there is another.)
                val c = (if (kids.size == 1) kids.single() else kids.filter { it.node?.shape != Shape.STOP }.ifEmpty { kids }.maxByOrNull { reachOf(it) }) ?: continue
                if (kotlin.math.abs(c.u - v.u) < 0.01f) continue
                // (The child under its parent, where it can go; else the parent over it.)
                if (c in anchored) { if (fits(v, c.u) || push(v, c.u)) { v.u = c.u; anchored.add(v) } }
                else if (ins(c).size == 1 && fits(c, v.u)) c.u = v.u else if (fits(v, c.u)) v.u = c.u
            }
        }
        // (A node in line with none of its own, left where the first placing put it: drawn toward
        // where its edges come from, as near as its neighbours in its layer let it.)
        for (layer in ranks) for (v in layer) {
            if (v.node == null) continue
            val near = ins(v) + outs(v)
            if (near.isEmpty() || near.any { kotlin.math.abs(it.u - v.u) < 0.01f }) continue
            if (ins(v).any { fork(it)?.contains(v) == true }) continue
            val want = (ins(v).ifEmpty { outs(v) }).map { it.u }.average().toFloat()
            val i = layer.indexOf(v)
            val lo = layer.getOrNull(i - 1)?.let { it.u + sep(it, v) } ?: Float.NEGATIVE_INFINITY
            val hi = layer.getOrNull(i + 1)?.let { it.u - sep(v, it) } ?: Float.POSITIVE_INFINITY
            if (lo <= hi) v.u = want.coerceIn(lo, hi)
        }
        // (Down the page, a leaf beside a parent with another child under it: in a column already
        // made above (the nearest one out on its side, not too far), not just packed close.)
        if (vertical && f.kind == GraphKind.FLOW) for (layer in ranks) for (v in layer) {
            if (v.node == null || outs(v).isNotEmpty() || ins(v).size != 1) continue
            val p = ins(v).single()
            val side = kotlin.math.sign(v.u - p.u)
            if (side == 0f || outs(p).none { it !== v && kotlin.math.abs(it.u - p.u) < 0.01f }) continue
            val cols = vs.filter { it.node != null && it.rank < v.rank && it !== p && (it.u - v.u) * side > 0f && kotlin.math.abs(it.u - v.u) < v.uSize * 1.6f }
                .map { it.u }.sortedBy { kotlin.math.abs(it - v.u) }
            cols.firstOrNull { fits(v, it) }?.let { v.u = it }
        }

    }

    /**
     * Nodes not in a subgraph kept out of its box: in each layer its box spans, one before the
     * subgraph's nodes (or left of its middle, where it has none) is moved before the box, with
     * all before it; one after, after it. Innermost subgraphs first, a few times over.
     */
    private fun keepOut(ranks: List<MutableList<V>>) {
        fun all(gs: List<Group>): List<Group> = gs.flatMap { listOf(it) + all(it.groups) }
        val groups = all(f.groups).sortedByDescending { it.depth }
        if (groups.isEmpty()) return
        fun under(g: Group): Int = g.groups.maxOfOrNull { under(it) + 1 } ?: 0
        repeat(4) {
            var moved = false
            for (g in groups) {
                val members = vs.filter { g in it.path }
                if (members.isEmpty()) continue
                val pad = groupPad * (under(g) + 1) + em * 0.6f
                val lo = members.minOf { it.u - it.uSize / 2 } - pad
                val hi = members.maxOf { it.u + it.uSize / 2 } + pad
                val r0 = members.minOf { it.rank }; val r1 = members.maxOf { it.rank }
                for (r in r0..r1) {
                    val layer = ranks[r]
                    val inside = layer.indices.filter { g in layer[it].path }
                    val first = inside.minOrNull(); val last = inside.maxOrNull()
                    for ((i, v) in layer.withIndex()) {
                        if (g in v.path) continue
                        val left = if (first != null) i < first else v.u < (lo + hi) / 2
                        if (left) {
                            val over = v.u + v.uSize / 2 - lo
                            if (over > 0f) { for (k in 0..i) layer[k].u -= over; moved = true }
                        } else {
                            val over = hi - (v.u - v.uSize / 2)
                            if (over > 0f) { for (k in i until layer.size) layer[k].u += over; moved = true }
                        }
                    }
                }
            }
            if (!moved) return
        }
    }

    // ── Drawn ──

    private fun xy(u: Float, v: Float): Pair<Float, Float> = when (f.direction) {
        Direction.TB -> u to v
        Direction.BT -> u to -v
        Direction.LR -> v to u
        Direction.RL -> -v to u
    }

    /** [b] across and along the flow: its least and most u, its least and most v. */
    private fun uv(b: Box): FloatArray = when (f.direction) {
        Direction.TB -> floatArrayOf(b.x, b.x + b.w, b.y, b.y + b.h)
        Direction.BT -> floatArrayOf(b.x, b.x + b.w, -(b.y + b.h), -b.y)
        Direction.LR -> floatArrayOf(b.y, b.y + b.h, b.x, b.x + b.w)
        Direction.RL -> floatArrayOf(b.y, b.y + b.h, -(b.x + b.w), -b.x)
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
        // (Classes side by side: on one line by their names, the edges along it; hung from there, kept apart.)
        if (f.kind == GraphKind.CLASS && !vertical) {
            for (rank in ranks) {
                var floor = Float.NEGATIVE_INFINITY
                for (v in rank.filter { it.node != null }.sortedBy { it.u }) {
                    val n = v.node!!; val b = boxes[v]!!
                    val hh = if (n.sections.flatten().isEmpty()) b.h else headH(n, v.lines)
                    val y = max(b.y + b.h / 2 - hh / 2, floor)
                    boxes[v] = Box(b.x, y, b.w, b.h)
                    floor = y + b.h + nodeSep
                }
            }
        }
        val marks = ArrayList<Mark>()
        // Subgraphs: around their nodes (and the subgraphs in them), outermost first.
        val groupBox = HashMap<Group, Box>()
        fun groupBox(g: Group): Box? {
            groupBox[g]?.let { return it }
            val inner = g.nodes.mapNotNull { byId[it]?.let { v -> boxes[v] } } + g.groups.mapNotNull { groupBox(it) }
            if (inner.isEmpty()) return null
            var x0 = inner.minOf { it.x } - groupPad; val y0 = inner.minOf { it.y } - groupPad - (if (g.title.isNotEmpty()) titleH else 0f)
            var x1 = inner.maxOf { it.x + it.w } + groupPad; val y1 = inner.maxOf { it.y + it.h } + groupPad
            // (Down the page: wide enough for its ways out to leave it straight down.)
            if (vertical) for ((e, gr) in fromGroup) if (gr === g) byId[e.to]?.let { boxes[it] }?.let { b -> x0 = min(x0, b.x + b.w / 2 - em * 1.9f); x1 = max(x1, b.x + b.w / 2 + em * 1.9f) }
            val tw = if (g.title.isEmpty()) 0f else m.width(g.title, em * 0.9f, true) + groupPad * 2
            return Box(x0, y0, max(x1 - x0, tw), y1 - y0).also { groupBox[g] = it }
        }
        fun all(gs: List<Group>): List<Group> = gs.flatMap { listOf(it) + all(it.groups) }
        val look = looks(edges, boxes)
        for (g in all(f.groups).sortedBy { it.depth }) {
            val b = groupBox(g) ?: continue
            marks.add(Figure(Shape.ROUND, b.x, b.y, b.w, b.h, Paint(Ink.GROUP, g.style.fill), Paint(Ink.GROUP_LINE, g.style.stroke), if (g.dashed) em * 0.08f else em * 0.06f, g.dashed))
            if (g.title.isEmpty()) continue
            // (A composite state: its name over it, in the main colour; any other group: its title at its corner.)
            if (f.kind == GraphKind.STATE) marks.add(Words(listOf(g.title), b.x + b.w / 2, b.y + groupPad * 0.55f, em * 1.2f, Paint(Ink.K0, g.style.color), bold = true))
            else marks.add(Words(listOf(g.title), b.x + groupPad, b.y + groupPad * 0.55f, em * 0.95f, Paint(if (f.kind == GraphKind.C4) Ink.SOFT else Ink.TEXT, g.style.color), bold = true, left = true))
        }
        // Edges: from the side of a node they leave by to the side they come in by, through their points.
        val taken = ArrayList<Box>()
        taken.addAll(vs.filter { it.node != null }.map { boxes[it]!! })
        val labelMarks = ArrayList<Mark>()
        // (Several edges on one side of a box: spread along it, each its own place, in the order of where they go.)
        val outPort = HashMap<Edge, Float>()
        val inPort = HashMap<Edge, Float>()
        val laid = edges.filter { it.line != Line.INVISIBLE && chains[it] != null && it !in reversed }
        // (An edge to a node well to the side: out of the side of its box, across, then along into it; a decision's, out of its corner.)
        val sideOut = HashSet<Edge>()
        val cornerOut = HashSet<Edge>()
        for (e in laid) {
            val ch = chains[e]!!; val a = ch.first(); val next = ch[1]
            val du = next.u - a.u
            val far = if (a.node?.shape == Shape.DIAMOND) kotlin.math.abs(du) > a.uSize * 0.2f else kotlin.math.abs(du) > a.uSize / 2 + em * 0.3f
            if (!far || a.node?.shape in setOf(Shape.START, Shape.STOP, Shape.FORK) || e in fromGroup) continue
            // (Across the page, a decision's ways leave its far tip together, and part after.)
            if (!vertical && a.node?.shape == Shape.DIAMOND) continue
            // (Where an edge back already leaves its side: out of its foot instead, beside the others.)
            if (vertical && edges.any { it in reversed && it.from == a.id }) continue
            val side = kotlin.math.sign(du)
            val clear = vs.none { o -> o !== a && o.node != null && o.rank == a.rank && kotlin.math.abs(o.v - a.v) < (o.vSize + a.vSize) / 2 && (o.u - a.u) * side > 0f && kotlin.math.abs(o.u - a.u) < kotlin.math.abs(du) + o.uSize / 2 }
            if (clear) sideOut.add(e)
            // (Something in the way across: out of the corner, a step to the side, then down and across below it.)
            else if (a.node?.shape == Shape.DIAMOND) cornerOut.add(e)
        }
        for (v in vs) {
            val n = v.node ?: continue
            val spread = n.shape !in setOf(Shape.DIAMOND, Shape.CIRCLE, Shape.START, Shape.STOP)
            fun ports(list: List<Pair<Edge, V>>, into: HashMap<Edge, Float>) {
                val sorted = list.sortedWith(compareBy({ it.second.u }, { it.first.src }))
                // (Two ways out, one to a box right under it: that one from its middle, the other a quarter over toward its own.)
                val under = sorted.filter { kotlin.math.abs(it.second.u - v.u) < 0.01f }
                if (spread && sorted.size == 2 && under.size == 1) {
                    val other = sorted.single { it !== under[0] }
                    into[under[0].first] = 0f
                    into[other.first] = kotlin.math.sign(other.second.u - v.u) * v.uSize * 0.25f
                    return
                }
                for ((i, pair) in sorted.withIndex())
                    into[pair.first] = if (!spread || sorted.size == 1) 0f else (i + 1f) / (sorted.size + 1f) * v.uSize * 0.7f - v.uSize * 0.35f
            }
            ports(laid.filter { it !in sideOut && it !in cornerOut }.mapNotNull { e -> chains[e]!!.let { ch -> if (ch.first() === v) e to ch[1] else null } }, outPort)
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
            // (Out of a subgraph: from its border, in line with where it goes if it can; into one: to its border, in line with where it comes from.)
            val gOut = fromGroup[e]?.let { groupBox(it) }?.let { uv(it) }
            val gIn = intoGroup[e]?.let { groupBox(it) }?.let { uv(it) }
            if (gOut != null) { us[0] = us[1].coerceIn(gOut[0] + em, gOut[1] - em); vv[0] = gOut[3] }
            if (gIn != null) { val k = us.size - 1; us[k] = us[k - 1].coerceIn(gIn[0] + em, gIn[1] - em); vv[k] = gIn[2] }
            // (Square bends between them: along the flow to halfway, across, then along again.)
            val pts = ArrayList<Float>()
            fun add(u: Float, v: Float) { val (x, y) = xy(u, v); pts.add(x); pts.add(y) }
            var from = 0
            // (From a decision to a side: out of its corner on that side, across, then along.)
            if (e in sideOut) {
                add(a.u + kotlin.math.sign(us[1] - a.u) * a.uSize / 2, a.v); add(us[1], a.v); add(us[1], vv[1]); from = 1
            } else if (e in cornerOut) {
                val s = kotlin.math.sign(us[1] - a.u)
                add(a.u + s * a.uSize / 2, a.v)
                us[0] = a.u + s * (a.uSize / 2 + em * 1.6f); vv[0] = a.v
                add(us[0], vv[0])
            } else add(us[0], vv[0])
            // (Ends nearly in line: one straight line, where it fits both boxes, not a little step.)
            if (us.size == 2 && from == 0 && e !in cornerOut && gIn == null && gOut == null && kotlin.math.abs(us[1] - us[0]) < em * 1.6f) {
                val lo = max(a.u - a.uSize / 2, b.u - b.uSize / 2) + em * 0.4f; val hi = min(a.u + a.uSize / 2, b.u + b.uSize / 2) - em * 0.4f
                if (lo <= hi) { val u = ((us[0] + us[1]) / 2).coerceIn(lo, hi); us[0] = u; us[1] = u; pts.clear(); add(u, vv[0]) }
            }
            for (i in from until us.size - 1) {
                if (kotlin.math.abs(us[i + 1] - us[i]) < em * 0.05f) { add(us[i + 1], vv[i + 1]); continue }
                val mid = (vv[i] + vv[i + 1]) / 2
                add(us[i], mid); add(us[i + 1], mid); add(us[i + 1], vv[i + 1])
            }
            var p = pts.toFloatArray()
            if (e in reversed) p = reversePoints(p)
            // (To or from a subgraph: cut where it crosses the subgraph's border.)
            val gi = intoGroup[e]?.let { groupBox(it) }
            val go = fromGroup[e]?.let { groupBox(it) }
            if (go != null && gOut == null) p = reversePoints(clipAt(reversePoints(p), go))
            if (gi != null && gIn == null) p = clipAt(p, gi)
            val width = e.style.strokeWidth?.let { it * em / 16f } ?: if (e.line == Line.THICK) em * 0.16f else em * 0.105f
            val hue = edgeHue(e, e in reversed, look)
            val ink = if (hue >= 0) Ink.ink(hue) else Ink.EDGE
            // (An entity's ends: how many, in words, not in feet.)
            val er = f.kind == GraphKind.ER
            val head = if (er) Head.NONE else e.head; val tail = if (er) Head.NONE else e.tail
            marks.add(Stroke(p, false, Paint(ink, e.style.stroke), width, e.line == Line.DOTTED, head, tail, connector = true))
            val lh = labelHue(e.label).takeIf { it >= 0 } ?: hue
            if (e.label.isNotEmpty()) labelMarks.addAll(label(e.label, p, taken, if (lh >= 0) Ink.ink(lh) else if (er) Ink.TEXT else Ink.SOFT, beside = er))
            val startText = if (er) many(e.tail) else e.startText
            val endText = if (er) many(e.head) else e.endText
            if (startText.isNotEmpty()) labelMarks.add(endText(startText, p, false))
            if (endText.isNotEmpty()) labelMarks.add(endText(endText, p, true))
        }
        // Edges back: out of the side of where they start, along a lane beside the layers between, into the side of where they end.
        val backs = edges.filter { it in reversed && it.line != Line.INVISIBLE }
        val lanes = ArrayList<Triple<Float, Float, Float>>()
        val nodeVs = vs.filter { it.node != null }
        for ((k, e) in backs.withIndex()) {
            val s = byId[e.from]!!; val t = byId[e.to]!!
            val lo = min(s.rank, t.rank); val hi = max(s.rank, t.rank)
            val between = nodeVs.filter { it.rank in lo..hi }
            // (On the side where it starts at the edge of its layer: across nothing on its way out.)
            fun first(v: V) = nodeVs.filter { it.rank == v.rank }.minByOrNull { it.u } === v
            fun last(v: V) = nodeVs.filter { it.rank == v.rank }.maxByOrNull { it.u } === v
            val sd = if (first(s) && !last(s) || !last(s) && !first(s) && first(t)) -1f else 1f
            // (The nearest lane that crosses no box: beside the two, else beside everything between.)
            fun clear(l: Float): Boolean {
                val v0 = min(s.v, t.v); val v1 = max(s.v, t.v)
                return between.none { o ->
                    if (o === s || o === t) return@none false
                    val inU = l > o.u - o.uSize / 2 - em * 0.6f && l < o.u + o.uSize / 2 + em * 0.6f
                    val inV = o.v + o.vSize / 2 > v0 && o.v - o.vSize / 2 < v1
                    // (Or in the way of its pieces across, at either end.)
                    val across = listOf(s, t).any { e -> kotlin.math.abs(o.v - e.v) < (o.vSize + e.vSize) / 2 && (o.u - e.u) * sd > 0 && (o.u - o.uSize / 2 - l) * sd < 0 }
                    inU && inV || across
                } && lanes.none { (lu, lv0, lv1) -> kotlin.math.abs(lu - l) < em * 1.2f && lv1 > v0 && lv0 < v1 }
            }
            val near = if (sd > 0) max(s.u + s.uSize / 2, t.u + t.uSize / 2) + em * 1.6f else min(s.u - s.uSize / 2, t.u - t.uSize / 2) - em * 1.6f
            val far = if (sd > 0) between.maxOf { it.u + it.uSize / 2 } + em * 1.6f else between.minOf { it.u - it.uSize / 2 } - em * 1.6f
            var lane = near
            while (!clear(lane) && (lane - far) * sd < 0) lane += sd * em * 0.6f
            if (!clear(lane)) { lane = far; while (lanes.any { (lu, _, _) -> kotlin.math.abs(lu - lane) < em * 1.2f }) lane += sd * em * 1.3f }
            lanes.add(Triple(lane, min(s.v, t.v), max(s.v, t.v)))
            val pts = ArrayList<Float>()
            fun add(u: Float, v: Float) { val (x, y) = xy(u, v); pts.add(x); pts.add(y) }
            // (Across the page, back along its own row where that row is clear to under the one it
            // comes back to: out of its near end, along, and up (or down) into that one's side.)
            val du = s.u - t.u
            val rowClear = !vertical && kotlin.math.abs(du) > t.uSize / 2 + em * 0.3f && nodeVs.none { o ->
                o !== s && o !== t && o.v > t.v && o.v < s.v && kotlin.math.abs(o.u - s.u) < o.uSize / 2 + em * 0.6f }
            if (rowClear) {
                val tv = t.v + t.vSize * 0.15f
                val tu = t.u + kotlin.math.sign(du) * t.uSize / 2
                add(s.u, s.v - s.vSize / 2); add(s.u, tv); add(tu, tv)
                lanes.add(Triple(s.u, t.v, s.v))
                val p = pts.toFloatArray()
                val width = e.style.strokeWidth?.let { it * em / 16f } ?: if (e.line == Line.THICK) em * 0.16f else em * 0.105f
                val hue = edgeHue(e, true, look)
                marks.add(Stroke(p, false, Paint(if (hue >= 0) Ink.ink(hue) else Ink.EDGE, e.style.stroke), width, e.line == Line.DOTTED, e.head, e.tail, connector = true))
                val lh = hue.takeIf { it >= 0 } ?: labelHue(e.label)
                if (e.label.isNotEmpty()) labelMarks.addAll(label(e.label, p, taken, if (lh >= 0) Ink.ink(lh) else Ink.SOFT))
                continue
            }
            add(s.u + sd * s.uSize / 2, s.v); add(lane, s.v)
            // (Into its side; or, where an edge already leaves that side, over it and down into its top.)
            val busy = laid.any { o -> o in sideOut && chains[o]!!.first() === t && (chains[o]!![1].u - t.u) * sd > 0 }
            var top: FloatArray? = null
            if (busy) {
                val over = t.v - t.vSize / 2 - em * 1.4f; val tu = t.u + sd * t.uSize * 0.28f
                add(lane, over); add(tu, over); add(tu, t.v - t.vSize / 2)
                // (Its words on its run across, over the one it comes back to.)
                top = pts.subList(pts.size - 6, pts.size - 2).toFloatArray()
            }
            else { add(lane, t.v); add(t.u + sd * t.uSize / 2, t.v) }
            val p = pts.toFloatArray()
            val width = e.style.strokeWidth?.let { it * em / 16f } ?: if (e.line == Line.THICK) em * 0.16f else em * 0.105f
            val hue = edgeHue(e, true, look)
            marks.add(Stroke(p, false, Paint(if (hue >= 0) Ink.ink(hue) else Ink.EDGE, e.style.stroke), width, e.line == Line.DOTTED, e.head, e.tail, connector = true))
            val lh = hue.takeIf { it >= 0 } ?: labelHue(e.label)
            if (e.label.isNotEmpty()) labelMarks.addAll(label(e.label, top ?: p, taken, if (lh >= 0) Ink.ink(lh) else Ink.SOFT))
        }
        // A node's edge to itself: a loop on its side.
        for (e in loops) {
            if (e.line == Line.INVISIBLE) continue
            val b = boxes[byId[e.from]!!]!!
            val out = em * 1.6f
            // (On the side the flow does not use: right when it goes down, above when it goes across.)
            val r = if (vertical) b.x + b.w else b.x + b.w / 2
            val cy = if (vertical) b.y + b.h / 2 else b.y
            val p = if (vertical) floatArrayOf(r, cy - b.h * 0.22f, r + out, cy - b.h * 0.22f, r + out, cy + b.h * 0.22f, r, cy + b.h * 0.22f)
                else floatArrayOf(r + b.w * 0.18f, cy, r + b.w * 0.18f, cy - out, r - b.w * 0.18f, cy - out, r - b.w * 0.18f, cy)
            marks.add(Stroke(p, false, Paint(Ink.EDGE), if (e.line == Line.THICK) em * 0.16f else em * 0.105f, e.line == Line.DOTTED, e.head, e.tail, connector = true))
            if (e.label.isNotEmpty()) {
                val ls = wrap(e.label, labelSize, em * 10f, m)
                val lw = widest(ls, labelSize, m)
                val lh = ls.size * labelSize * LINE
                val lx = if (vertical) r + out + em * 0.2f else r - lw / 2 - em * 0.25f
                val ly = if (vertical) cy - lh / 2 else cy - out - lh - em * 0.1f
                labelMarks.add(Words(ls, lx + em * 0.25f, ly, labelSize, Paint(Ink.SOFT), left = true))
            }
        }
        marks.addAll(labelMarks)
        // Nodes, over the edges.
        for (v in vs) {
            val n = v.node ?: continue
            val b = boxes[v]!!
            val sw = n.style.strokeWidth?.let { it * em / 16f } ?: em * 0.08f
            when (n.shape) {
                Shape.START, Shape.STOP, Shape.FORK -> { marks.add(Figure(n.shape, b.x, b.y, b.w, b.h, Paint(Ink.TEXT, n.style.fill), Paint(Ink.TEXT, n.style.stroke), em * 0.12f)); continue }
                Shape.NOTE -> {
                    marks.add(Figure(Shape.NOTE, b.x, b.y, b.w, b.h, Paint(Ink.NOTE, n.style.fill), Paint(Ink.NOTE, n.style.stroke), 0f))
                    val th = v.lines.size * textSize * LINE
                    marks.add(Words(v.lines, b.x + b.w / 2, b.y + (b.h - th) / 2, textSize, Paint(Ink.NOTE_LINE, n.style.color), bold = true))
                    continue
                }
                else -> {}
            }
            val lk = look[n.id] ?: Look(Hue.SLATE, false)
            val h = lk.hue
            if (n.sections.isNotEmpty() || f.kind == GraphKind.CLASS || f.kind == GraphKind.ER || f.kind == GraphKind.REQUIREMENT) { card(marks, n, v, b, h); continue }
            if (f.kind == GraphKind.C4 && n.caption.isNotEmpty()) { c4(marks, n, v, b, h); continue }
            plain(marks, n, v, b, lk)
        }
        return normalized(marks, em, m)
    }

    /** A node as most are drawn: filled with its colour (or its tint), its words in it. */
    private fun plain(marks: MutableList<Mark>, n: Node, v: V, b: Box, lk: Look) {
        val h = lk.hue
        val sw = n.style.strokeWidth?.let { it * em / 16f } ?: em * 0.08f
        val fill = if (lk.solid) Ink.series(h) else Ink.tint(h)
        val text = if (lk.solid) Ink.ON_C else Ink.ink(h)
        // (A decision: outlined in its colour; a store: the curve over it.)
        val outline = n.shape in setOf(Shape.DIAMOND, Shape.HEXAGON, Shape.CYLINDER, Shape.PARALLELOGRAM, Shape.DOCUMENT) || n.style.stroke != null || n.dashed
        marks.add(Figure(n.shape, b.x, b.y, b.w, b.h, Paint(fill, n.style.fill), Paint(Ink.ink(h), n.style.stroke), if (outline) sw else 0f, n.dashed))
        var th = v.lines.size * textSize * LINE
        if (n.caption.isNotEmpty()) th += captionSize * LINE
        // (A person: its words in its body, under its head; a store: under its curve.)
        val above = when (n.shape) { Shape.PERSON -> min(b.w, b.h) * 0.16f * 1.7f; Shape.CYLINDER -> b.h * 0.16f; else -> 0f }
        var y = b.y + above + (b.h - above - th) / 2
        if (n.caption.isNotEmpty()) { marks.add(Words(listOf(n.caption), b.x + b.w / 2, y, captionSize, Paint(text, n.style.color))); y += captionSize * LINE }
        marks.add(Words(v.lines, b.x + b.w / 2, y, textSize, Paint(text, n.style.color), bold = true))
    }

    /** A node's family of colour, and whether it is filled with it. */
    private class Look(val hue: Int, val solid: Boolean)

    /**
     * Each node's colour, from what it is: what the source says (its own), else its shape and its
     * place in the graph: a decision amber, a store teal, a queue purple, what only a “no” leads to
     * red, a start blue; in a state diagram what succeeded teal and what failed red; cards (classes,
     * entities) in turn, by where they are.
     */
    private fun looks(edges: List<Edge>, boxes: Map<V, Box>): Map<String, Look> {
        val out = HashMap<String, Look>()
        val ins = edges.groupBy { it.to }
        val degree = HashMap<String, Int>()
        for (e in edges) { degree[e.from] = (degree[e.from] ?: 0) + 1; degree[e.to] = (degree[e.to] ?: 0) + 1 }
        val hub = nodes.filter { it.shape == Shape.RECT || it.shape == Shape.ROUND }.maxByOrNull { degree[it.id] ?: 0 }?.id
        val starts = nodes.filter { it.shape == Shape.START && it.group == null }.map { it.id }.toSet()
        // (Cards in the order they are seen: along the flow, then across.)
        val seen = vs.filter { it.node != null }.sortedWith(compareBy({ it.v }, { it.u })).mapNotNull { it.node }
        var turn = 0
        for (n in seen) {
            if (n.hue >= 0) { out[n.id] = Look(n.hue, n.solid); continue }
            val into = ins[n.id].orEmpty()
            val l = when (f.kind) {
                GraphKind.CLASS -> when {
                    n.shape == Shape.NOTE -> Look(Hue.AMBER, false)
                    n.caption.contains("interface", true) || n.caption.contains("abstract", true) -> Look(Hue.PURPLE, false)
                    n.sections.isEmpty() && edges.any { it.to == n.id && (it.head == Head.DIAMOND_OPEN || it.head == Head.DIAMOND) || it.from == n.id && (it.tail == Head.DIAMOND_OPEN || it.tail == Head.DIAMOND) } -> Look(Hue.SLATE, false)
                    else -> Look(intArrayOf(Hue.BLUE, Hue.TEAL, Hue.AMBER, Hue.RED)[turn++ % 4], false)
                }
                GraphKind.ER -> Look(Hue.turn(turn++), false)
                GraphKind.STATE -> when {
                    n.shape == Shape.DIAMOND -> Look(Hue.AMBER, false)
                    NEG.containsMatchIn(n.label) -> Look(Hue.RED, true)
                    POS.containsMatchIn(n.label) -> Look(Hue.TEAL, true)
                    into.any { it.from in starts } -> Look(Hue.BLUE, true)
                    n.group != null -> Look(Hue.BLUE, false)
                    else -> Look(Hue.SLATE, false)
                }
                else -> when {
                    n.shape == Shape.DIAMOND || n.shape == Shape.HEXAGON -> Look(Hue.AMBER, false)
                    n.shape == Shape.CYLINDER -> Look(Hue.TEAL, false)
                    n.shape == Shape.SUBROUTINE -> Look(Hue.PURPLE, false)
                    into.isNotEmpty() && into.all { NEG.containsMatchIn(it.label) } -> Look(Hue.RED, false)
                    n.shape == Shape.STADIUM || n.shape == Shape.CIRCLE || n.shape == Shape.ROUND && f.kind == GraphKind.FLOW -> Look(Hue.BLUE, true)
                    f.kind == GraphKind.ARCHITECTURE && n.id == hub -> Look(Hue.BLUE, true)
                    (degree[n.id] ?: 0) >= 3 -> Look(Hue.BLUE, false)
                    else -> Look(Hue.SLATE, false)
                }
            }
            out[n.id] = l
        }
        return out
    }

    /** An edge's colour: a way back (a retry, a new attempt) in the colour of what it comes from, or goes to; else none (-1). */
    private fun edgeHue(e: Edge, back: Boolean, look: Map<String, Look>): Int {
        if (!back) return -1
        fun lively(id: String) = look[id]?.hue?.takeIf { it != Hue.BLUE && it != Hue.SLATE && it != Hue.TEAL } ?: -1
        return lively(e.from).takeIf { it >= 0 } ?: lively(e.to)
    }

    /** A label's colour: a “no” red, a “yes” teal (-1: neither). */
    private fun labelHue(label: String) = when {
        label.isEmpty() -> -1
        NEG.containsMatchIn(label) -> Hue.RED
        POS.containsMatchIn(label) -> Hue.TEAL
        else -> -1
    }

    /** How many an end of an entity's relation stands for, in words. */
    private fun many(h: Head) = when (h) { Head.ONE -> "1"; Head.ZERO_ONE -> "0..1"; Head.MANY -> "1..*"; Head.ZERO_MANY -> "0..*"; else -> "" }

    /** A card's row in its cells: an entity's key and its comment share the last (the key first). */
    private val rowStep get() = if (er) em * 2.0f else sectionSize * 1.75f

    private fun cellsOf(row: String): List<String> {
        val c = row.split('\t')
        if (f.kind != GraphKind.ER || c.size <= 3) return c
        return c.take(2) + (c.drop(2).firstOrNull { it.isNotEmpty() }?.removeSurrounding("\"") ?: "")
    }

    /** How high a card's head is: its name (and in it, a requirement's kind). */
    /** A card's name: an entity's a little larger, a requirement's larger still. */
    private val nameSize get() = when (f.kind) { GraphKind.ER -> textSize * 1.1f; GraphKind.REQUIREMENT -> textSize * 1.25f; else -> textSize }

    private fun headH(n: Node, lines: List<String>): Float {
        var h = lines.size * nameSize * LINE + (if (er) em * 2.0f else em * 1.8f)
        if (n.caption.isNotEmpty() && f.kind != GraphKind.CLASS) h += captionSize * LINE
        return h
    }

    /** A card: a class, an entity, a requirement. Its name on a light head of its colour, its rows on white under it. */
    private fun card(marks: MutableList<Mark>, n: Node, v: V, b: Box, h: Int) {
        val rows = n.sections.flatten()
        val hh = if (rows.isEmpty()) b.h else headH(n, v.lines)
        val tint = Paint(Ink.tint(h), n.style.fill)
        val ink = Paint(Ink.ink(h), n.style.color)
        if (rows.isNotEmpty()) marks.add(Figure(Shape.ROUND, b.x, b.y, b.w, b.h, Paint(Ink.BACK), Paint(Ink.NODE_LINE), em * 0.07f))
        marks.add(Figure(Shape.ROUND, b.x, b.y, b.w, hh, tint, tint, 0f))
        // (An entity's band round all round; a class's square at its foot, on its rows.)
        if (rows.isNotEmpty() && f.kind != GraphKind.ER) { val t = b.y + hh / 2; marks.add(Poly(floatArrayOf(b.x, t, b.x + b.w, t, b.x + b.w, b.y + hh, b.x, b.y + hh), tint, tint, 0f)) }
        val left = f.kind == GraphKind.REQUIREMENT
        val tx = if (left) b.x + em * 1.1f else b.x + b.w / 2
        var th = v.lines.size * nameSize * LINE
        val inside = n.caption.isNotEmpty() && f.kind != GraphKind.CLASS
        if (inside) th += captionSize * LINE
        var y = b.y + (hh - th) / 2
        if (n.caption.isNotEmpty() && !inside) marks.add(Words(listOf(n.caption), b.x + b.w / 2, b.y - captionSize * LINE - em * 0.3f, captionSize * 1.15f, Paint(Ink.K3)))
        if (inside) { marks.add(Words(listOf(n.caption), tx, y, captionSize, ink, left = left)); y += captionSize * LINE }
        val ts = nameSize
        marks.add(Words(v.lines, tx, y, ts, ink, bold = true, left = left))
        // (Its rows, in columns: an entity's key in its colour, at the right.)
        var ry = b.y + hh + em * 1.0f
        val step = rowStep
        for (row in rows) {
            val cells = cellsOf(row)
            var x = b.x + em * 1.05f
            for ((c, cell) in cells.withIndex()) {
                val key = f.kind == GraphKind.ER && c >= 2
                if (cell.isNotEmpty()) {
                    if (key) marks.add(Words(listOf(cell.removeSurrounding("\"")), b.x + b.w - em * 1.3f - m.width(cell.removeSurrounding("\""), sectionSize, true), ry, sectionSize, ink, bold = true, left = true))
                    else marks.add(Words(listOf(cell), x, ry, sectionSize, Paint(Ink.TEXT), left = true))
                }
                x += v.cols.getOrElse(c) { 0f } + colGap
            }
            ry += step
        }
    }

    /** A C4 element: a white card, its kind in its colour over its name, what it does under. */
    /**
     * A C4 diagram as Mermaid lays one out, a grid: what is outside every boundary in a column at
     * the left, each boundary's elements in a grid of their own beside it (a short last row
     * centred), rows shared by all. Each relation square: straight where the two face each other,
     * else out of the side toward the other, along the lanes between, into its top or foot.
     */
    /**
     * An architecture diagram, laid out as its edges' sides say: what an edge leaves by its right
     * side is in the next column, by its bottom in the next row, and so on, from the first written.
     * Groups boxed around their services, the gaps between columns wider where a box's edge runs.
     */
    private fun archGrid(): Scene {
        val ns = vs.filter { it.node != null }
        // (No service narrower than a few words.)
        for (v in ns) v.w = max(v.w, em * 7.5f)
        val at = LinkedHashMap<V, Pair<Int, Int>>()
        val taken = HashSet<Pair<Int, Int>>()
        fun put(v: V, c: Int, r: Int, dc: Int, dr: Int) {
            var cc = c; var rr = r
            while ((cc to rr) in taken) { if (dc == 0 && dr == 0) rr++ else { cc += dc; rr += dr } }
            at[v] = cc to rr; taken.add(cc to rr)
        }
        val links = f.edges.filter { it.from != it.to && byId[it.from]?.node != null && byId[it.to]?.node != null }
        fun step(side: Char) = when (side) { 'R' -> 1 to 0; 'L' -> -1 to 0; 'B' -> 0 to 1; 'T' -> 0 to -1; else -> 1 to 0 }
        for (start in ns) {
            if (start in at) continue
            put(start, (at.values.maxOfOrNull { it.first } ?: -2) + 2, 0, 0, 0)
            var grew = true
            while (grew) {
                grew = false
                for (e in links) {
                    val a = byId[e.from]!!; val b = byId[e.to]!!
                    val side = e.sides.getOrNull(0) ?: 'R'
                    if (a in at && b !in at) { val (dc, dr) = step(side); val (c, r) = at[a]!!; put(b, c + dc, r + dr, dc, dr); grew = true }
                    else if (b in at && a !in at) { val (dc, dr) = step(e.sides.getOrNull(1) ?: 'L'); val (c, r) = at[b]!!; put(a, c + dc, r + dr, dc, dr); grew = true }
                }
            }
        }
        val c0 = at.values.minOf { it.first }; val r0 = at.values.minOf { it.second }
        val cols = at.values.maxOf { it.first } - c0 + 1; val rows = at.values.maxOf { it.second } - r0 + 1
        val colW = FloatArray(cols); val rowH = FloatArray(rows)
        for ((v, p) in at) { colW[p.first - c0] = max(colW[p.first - c0], v.w); rowH[p.second - r0] = max(rowH[p.second - r0], v.h) }
        val colGap = em * 3.1f; val rowGap = em * 4.1f
        val padL = em * 2.4f; val padR = em * 1.4f; val padT = em * 4.6f; val padB = em * 2.2f
        // (Where a column's services are in a group its neighbour's are not: room for the box's edge.)
        fun groupsIn(c: Int) = at.filter { it.value.first - c0 == c }.keys.flatMap { it.path }.toSet()
        val colX = FloatArray(cols); var x = 0f
        for (c in 0 until cols) {
            if (c > 0) {
                val opened = groupsIn(c) - groupsIn(c - 1); val closed = groupsIn(c - 1) - groupsIn(c)
                x += (if (opened.isNotEmpty() || closed.isNotEmpty()) em * 1.9f else colGap) + (if (opened.isNotEmpty()) padL else 0f) + (if (closed.isNotEmpty()) padR else 0f)
            }
            colX[c] = x; x += colW[c]
        }
        val rowY = FloatArray(rows); var y = padT
        for (r in 0 until rows) { rowY[r] = y; y += rowH[r] + rowGap }
        val boxes = HashMap<V, Box>()
        for ((v, p) in at) { val c = p.first - c0; val r = p.second - r0; boxes[v] = Box(colX[c] + (colW[c] - v.w) / 2, rowY[r] + (rowH[r] - v.h) / 2, v.w, v.h) }
        val marks = ArrayList<Mark>()
        fun all(gs: List<Group>): List<Group> = gs.flatMap { listOf(it) + all(it.groups) }
        for (g in all(f.groups).sortedBy { it.depth }) {
            val ms = boxes.filter { g in it.key.path }.values
            if (ms.isEmpty()) continue
            val bx = ms.minOf { it.x } - padL; val by = ms.minOf { it.y } - padT
            val bw = ms.maxOf { it.x + it.w } + padR - bx; val bh = ms.maxOf { it.y + it.h } + padB - by
            marks.add(Figure(Shape.ROUND, bx, by, bw, bh, Paint(Ink.GROUP, g.style.fill), Paint(Ink.GROUP_LINE, g.style.stroke), em * 0.08f, g.dashed))
            if (g.title.isNotEmpty()) marks.add(Words(listOf(g.title), bx + em * 1.6f, by + em * 1.3f, em * 1.15f, Paint(Ink.TEXT, g.style.color), bold = true, left = true))
        }
        // Edges: out of the side they name, into the side they name; straight where the two face, else one bend.
        for (e in links) {
            val a = boxes[byId[e.from]!!]!!; val b = boxes[byId[e.to]!!]!!
            fun port(bx: Box, side: Char) = when (side) { 'R' -> (bx.x + bx.w) to (bx.y + bx.h / 2); 'L' -> bx.x to (bx.y + bx.h / 2); 'T' -> (bx.x + bx.w / 2) to bx.y; else -> (bx.x + bx.w / 2) to (bx.y + bx.h) }
            val sa = e.sides.getOrNull(0) ?: 'R'; val sb = e.sides.getOrNull(1) ?: 'L'
            val (x1, y1) = port(a, sa); val (x2, y2) = port(b, sb)
            val across = sa == 'R' || sa == 'L'
            val p = when {
                kotlin.math.abs(x1 - x2) < 0.5f || kotlin.math.abs(y1 - y2) < 0.5f -> floatArrayOf(x1, y1, x2, y2)
                across == (sb == 'R' || sb == 'L') -> if (across) floatArrayOf(x1, y1, (x1 + x2) / 2, y1, (x1 + x2) / 2, y2, x2, y2) else floatArrayOf(x1, y1, x1, (y1 + y2) / 2, x2, (y1 + y2) / 2, x2, y2)
                across -> floatArrayOf(x1, y1, x2, y1, x2, y2)
                else -> floatArrayOf(x1, y1, x1, y2, x2, y2)
            }
            marks.add(Stroke(p, false, Paint(Ink.EDGE, e.style.stroke), em * 0.12f, e.line == Line.DOTTED, e.head, e.tail, connector = true))
        }
        val look = looks(links, boxes)
        for ((v, b) in boxes) plain(marks, v.node!!, v, b, look[v.node.id] ?: Look(Hue.SLATE, false))
        return normalized(marks, em, m)
    }

    private fun c4Grid(): Scene {
        val outside = vs.filter { it.node != null && it.path.isEmpty() }
        // (A boundary's elements: what others in it point to after them, else as written.)
        fun members(g: Group): List<V> {
            val ms = vs.filter { v -> v.node != null && g in v.path }
            val ids = ms.map { it.id }.toSet()
            val inner = f.edges.filter { it.from in ids && it.to in ids && it.from != it.to }
            val depth = HashMap<String, Int>()
            repeat(ms.size) { for (e in inner) depth[e.to] = max(depth[e.to] ?: 0, (depth[e.from] ?: 0) + 1).coerceAtMost(ms.size) }
            return ms.sortedBy { depth[it.id] ?: 0 }
        }
        val grids = f.groups.map { g -> val ms = members(g); Triple(g, ms, kotlin.math.ceil(kotlin.math.sqrt(ms.size.toDouble())).toInt().coerceAtLeast(1)) }.filter { it.second.isNotEmpty() }
        val nRows = max(outside.size, grids.maxOf { (it.second.size + it.third - 1) / it.third })
        val rowH = FloatArray(nRows)
        for ((i, v) in outside.withIndex()) rowH[i] = max(rowH[i], v.h)
        for ((_, ms, cols) in grids) for ((i, v) in ms.withIndex()) rowH[i / cols] = max(rowH[i / cols], v.h)
        val rowGap = em * 4.9f; val colGap = em * 2.7f; val sideGap = em * 5.7f
        val padL = em * 2.6f; val padR = em * 2.2f; val padT = em * 4.7f; val padB = em * 2.1f
        val rowY = FloatArray(nRows)
        var y = padT
        for (r in 0 until nRows) { rowY[r] = y; y += rowH[r] + rowGap }
        val boxes = HashMap<V, Box>()
        val outW = outside.maxOfOrNull { it.w } ?: 0f
        for ((i, v) in outside.withIndex()) boxes[v] = Box((outW - v.w) / 2, rowY[i], v.w, rowH[i])
        var x = if (outside.isEmpty()) 0f else outW + sideGap
        val around = ArrayList<Pair<Group, Box>>()
        for ((g, ms, cols) in grids) {
            val cw = FloatArray(cols) { c -> ms.filterIndexed { i, _ -> i % cols == c }.maxOf { it.w } }
            val gridW = cw.sum() + colGap * (cols - 1)
            val x0 = x + padL
            val rows = (ms.size + cols - 1) / cols
            for (r in 0 until rows) {
                val inRow = ms.drop(r * cols).take(cols)
                if (inRow.size == cols) { var cx = x0; for ((c, v) in inRow.withIndex()) { boxes[v] = Box(cx + (cw[c] - v.w) / 2, rowY[r], v.w, rowH[r]); cx += cw[c] + colGap } }
                else { var cx = x0 + (gridW - inRow.sumOf { it.w.toDouble() }.toFloat() - colGap * (inRow.size - 1)) / 2; for (v in inRow) { boxes[v] = Box(cx, rowY[r], v.w, rowH[r]); cx += v.w + colGap } }
            }
            around.add(g to Box(x, 0f, padL + gridW + padR, rowY[rows - 1] + rowH[rows - 1] + padB))
            x += padL + gridW + padR + sideGap
        }
        val marks = ArrayList<Mark>()
        for ((g, b) in around) {
            marks.add(Figure(Shape.ROUND, b.x, b.y, b.w, b.h, Paint(Ink.GROUP, g.style.fill), Paint(Ink.GROUP_LINE, g.style.stroke), em * 0.08f, g.dashed))
            if (g.title.isNotEmpty()) marks.add(Words(listOf(g.title), b.x + em * 1.5f, b.y + em * 1.25f, em * 0.95f, Paint(Ink.SOFT, g.style.color), bold = true, left = true))
        }
        // Relations, their words on a white ground where the line runs through them.
        val rels = f.edges.filter { it.from != it.to && it.line != Line.INVISIBLE && byId[it.from]?.let { v -> boxes[v] } != null && byId[it.to]?.let { v -> boxes[v] } != null }
        val words = ArrayList<Mark>()
        for (e in rels) {
            val a = boxes[byId[e.from]!!]!!; val b = boxes[byId[e.to]!!]!!
            val ls = e.label.split("\n").filter { it.isNotBlank() }.flatMap { wrap(it, labelSize, em * 10f, m) }
            val lw = if (ls.isEmpty()) 0f else widest(ls, labelSize, m); val lh = ls.size * labelSize * LINE
            val oy0 = max(a.y, b.y); val oy1 = min(a.y + a.h, b.y + b.h)
            val ox0 = max(a.x, b.x); val ox1 = min(a.x + a.w, b.x + b.w)
            val p: FloatArray
            if (oy1 - oy0 > em) {
                // (Side by side: across, its words over the line and under it.)
                val yy = (oy0 + oy1) / 2
                val (xa, xb) = if (b.x > a.x) (a.x + a.w) to b.x else a.x to (b.x + b.w)
                p = floatArrayOf(xa, yy, xb, yy)
                if (ls.isNotEmpty()) words.add(Words(ls.take(1), (xa + xb) / 2, yy - labelSize * LINE - em * 0.25f, labelSize, Paint(Ink.SOFT)))
                if (ls.size > 1) words.add(Words(ls.drop(1), (xa + xb) / 2, yy + em * 0.35f, labelSize * 0.9f, Paint(Ink.SOFT)))
            } else {
                val down = b.y > a.y
                val ya: Float; val yb = if (down) b.y else b.y + b.h
                val mx: Float; val my: Float
                if (ox1 - ox0 > em) {
                    // (One over the other: straight down (or up) where they face.)
                    val xx = (ox0 + ox1) / 2
                    ya = if (down) a.y + a.h else a.y
                    p = floatArrayOf(xx, ya, xx, yb); mx = xx; my = (ya + yb) / 2
                } else {
                    // (Elsewhere: out of its side, the lane beside it, the lane by the other's row, into it.)
                    val right = b.x + b.w / 2 > a.x + a.w / 2
                    val xa = if (right) a.x + a.w else a.x
                    ya = a.y + a.h / 2
                    val lane = xa + (if (right) 1f else -1f) * (if (a.x < (around.firstOrNull()?.second?.x ?: 0f)) sideGap else colGap) / 2
                    val yLane = if (down) b.y - rowGap / 2 else b.y + b.h + rowGap / 2
                    val tx = b.x + b.w * (if (right) 0.2f else 0.8f)
                    p = floatArrayOf(xa, ya, lane, ya, lane, yLane, tx, yLane, tx, yb); mx = lane; my = (ya + yLane) / 2
                }
                if (ls.isNotEmpty()) {
                    val pw = lw + em * 0.8f; val ph = lh + em * 0.3f
                    words.add(Figure(Shape.ROUND, mx - pw / 2, my - ph / 2, pw, ph, Paint(Ink.LABEL_BACK), Paint(Ink.LABEL_BACK), 0f))
                    words.add(Words(ls, mx, my - lh / 2, labelSize, Paint(Ink.SOFT)))
                }
            }
            marks.add(Stroke(p, false, Paint(Ink.EDGE), em * 0.085f, e.line == Line.DOTTED, e.head, e.tail, connector = true))
        }
        marks.addAll(words)
        val look = looks(rels, boxes)
        for ((v, b) in boxes) {
            val n = v.node!!
            c4(marks, n, v, b, (look[n.id] ?: Look(Hue.SLATE, false)).hue)
        }
        return normalized(marks, em, m)
    }

    private fun c4(marks: MutableList<Mark>, n: Node, v: V, b: Box, h: Int) {
        marks.add(Figure(Shape.ROUND, b.x, b.y, b.w, b.h, Paint(Ink.BACK, n.style.fill), Paint(Ink.NODE_LINE, n.style.stroke), em * 0.07f, n.dashed))
        val th = captionSize * LINE + v.lines.size * textSize * LINE
        var y = b.y + (b.h - th) / 2
        marks.add(Words(listOf(n.caption), b.x + b.w / 2, y, captionSize, Paint(Ink.ink(h))))
        y += captionSize * LINE
        marks.add(Words(v.lines.take(1), b.x + b.w / 2, y, textSize * 1.1f, Paint(Ink.TEXT, n.style.color), bold = true))
        if (v.lines.size > 1) marks.add(Words(v.lines.drop(1), b.x + b.w / 2, y + textSize * 1.1f * LINE, textSize * 0.9f, Paint(Ink.SOFT)))
    }

    /** [p] up to where it first comes into [b]: ended on its border. */
    private fun clipAt(p: FloatArray, b: Box): FloatArray {
        val n = p.size / 2
        fun inside(x: Float, y: Float) = x > b.x && x < b.x + b.w && y > b.y && y < b.y + b.h
        if (inside(p[0], p[1])) return p
        for (i in 1 until n) {
            val x0 = p[i * 2 - 2]; val y0 = p[i * 2 - 1]; val x1 = p[i * 2]; val y1 = p[i * 2 + 1]
            if (!inside(x1, y1)) continue
            // (Where the piece crosses the border: halved until close enough.)
            var lo = 0f; var hi = 1f
            repeat(24) { val t = (lo + hi) / 2; if (inside(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)) hi = t else lo = t }
            val out = p.copyOfRange(0, i * 2).toMutableList()
            out.add(x0 + (x1 - x0) * lo); out.add(y0 + (y1 - y0) * lo)
            return out.toFloatArray()
        }
        return p
    }

    /** [p] (flattened) from where it last leaves [b]: what is inside cut off. */
    private fun cutOut(p: FloatArray, b: Box): FloatArray {
        val n = p.size / 2
        fun inside(i: Int) = p[i * 2] > b.x && p[i * 2] < b.x + b.w && p[i * 2 + 1] > b.y && p[i * 2 + 1] < b.y + b.h
        var k = -1
        for (i in 0 until n) if (inside(i)) k = i
        if (k < 0 || k >= n - 1) return p
        return p.copyOfRange(k * 2, p.size)
    }

    /** Words by an end of [p]: a little along it from that end, to its side. */
    private fun endText(text: String, p: FloatArray, atEnd: Boolean): Mark {
        val n = p.size / 2
        val i = if (atEnd) n - 1 else 0
        // (The direction there: from a point some way along.)
        var k = i
        while (k in 0 until n && hypot(p[k * 2] - p[i * 2], p[k * 2 + 1] - p[i * 2 + 1]) < em * 1.4f) k += if (atEnd) -1 else 1
        k = k.coerceIn(0, n - 1)
        val dx = p[k * 2] - p[i * 2]; val dy = p[k * 2 + 1] - p[i * 2 + 1]
        val len = hypot(dx, dy).coerceAtLeast(1e-3f)
        val ux = dx / len; val uy = dy / len
        // (Always on the same side of the line: the left of one going down, above one going across.)
        val sx = if (kotlin.math.abs(uy) > kotlin.math.abs(ux)) -1f else 0f
        val sy = if (kotlin.math.abs(uy) > kotlin.math.abs(ux)) 0f else -1f
        val tw = m.width(text, labelSize, true)
        val x = p[i * 2] + ux * em * 1.1f + sx * (em * 0.6f + tw / 2)
        val y = p[i * 2 + 1] + uy * em * 1.1f + sy * em * 0.8f
        return Words(listOf(text), x, y - labelSize * 0.6f, labelSize, Paint(Ink.SOFT), bold = true)
    }

    /** [text] on the line [p] (flattened): at its middle, or the nearest place along it where it covers no node or other label. */
    private fun label(text: String, p: FloatArray, taken: MutableList<Box>, ink: Ink = Ink.SOFT, beside: Boolean = false): List<Mark> {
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
        // (Where it is straight longest, at its middle, first; then along the whole of it from its middle.)
        val total = acc[n - 1].coerceAtLeast(1e-3f)
        val pieces = (1 until n).sortedByDescending { acc[it] - acc[it - 1] }.filter { acc[it] - acc[it - 1] > (if (vertical) h else w) + em * 0.6f }.map { (acc[it] + acc[it - 1]) / 2 / total }
        val ts = pieces.toFloatArray() + floatArrayOf(0.5f, 0.44f, 0.56f, 0.38f, 0.62f, 0.32f, 0.68f, 0.26f, 0.74f, 0.2f, 0.8f)
        for (t in ts) {
            val (cx0, cy0) = at(t)
            // (Beside the line, not on it: on the side away from the ends' words.)
            val cx = if (beside && vertical) cx0 + w / 2 + em * 0.6f else cx0
            val cy = if (beside && !vertical) cy0 - h / 2 - em * 0.4f else cy0
            val b = Box(cx - w / 2, cy - h / 2, w, h)
            if (taken.none { it.hits(b, em * 0.1f) }) { chosen = b; break }
        }
        // (Nowhere free on it: beside it, across the flow (a little more each time, one side then the other), near its middle first.)
        if (chosen == null) {
            search@ for (k in 1..24) for (t in floatArrayOf(0.5f, 0.38f, 0.62f)) for (side in intArrayOf(1, -1)) {
                val (cx, cy) = at(t)
                val d = side * k * em * 0.45f
                val b = if (vertical) Box(cx - w / 2 + d, cy - h / 2, w, h) else Box(cx - w / 2, cy - h / 2 + d, w, h)
                if (taken.none { it.hits(b, em * 0.1f) }) { chosen = b; break@search }
            }
        }
        if (chosen == null) { val (cx, cy) = at(0.5f); chosen = Box(cx - w / 2, cy - h / 2, w, h) }
        // (Edges drawn as curves: the place found on its square route moved to the nearest point of its curve.)
        if (Drawing.curves && !beside && n >= 3) {
            val q = flatten(smooth(p), true)
            val cx = chosen.x + w / 2; val cy = chosen.y + h / 2
            var best = 0; var bd = Float.MAX_VALUE
            for (i in 0 until q.size / 2) { val d = hypot(q[i * 2] - cx, q[i * 2 + 1] - cy); if (d < bd) { bd = d; best = i } }
            chosen = Box(q[best * 2] - w / 2, q[best * 2 + 1] - h / 2, w, h)
        }
        taken.add(chosen)
        return listOf(
            Figure(Shape.RECT, chosen.x, chosen.y, chosen.w, chosen.h, Paint(Ink.LABEL_BACK), Paint(Ink.LABEL_BACK), 0f),
            Words(ls, chosen.x + chosen.w / 2, chosen.y + em * 0.1f, labelSize, Paint(ink)),
        )
    }

    private fun reversePoints(p: FloatArray): FloatArray {
        val n = p.size / 2
        return FloatArray(p.size) { i -> val k = n - 1 - i / 2; p[k * 2 + i % 2] }
    }
}
