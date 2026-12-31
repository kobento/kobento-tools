package dev.kobento.svg

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** An SVG that could not be read at all (not XML, not an SVG). */
class SvgException(message: String) : Exception(message)

/**
 * SVG read into a [Picture]: its shapes as paths, their transforms, fills and strokes, gradients,
 * clip paths, `use`, nested `svg`, text; presentation attributes, `style` and `<style>` rules
 * (simple selectors). What it does not draw (filters, masks, patterns, markers, pictures…) is
 * counted in [Picture.skipped], never an error.
 */
object SvgReader {
    /** The most a picture may draw (its operations; `use` can multiply them), and how deep `use` and groups may go. */
    const val MOST_OPS = 200_000
    const val MOST_DEPTH = 64

    fun read(text: String, metrics: Metrics = Metrics.ESTIMATE): Picture {
        val root = try { Xml.parse(text) } catch (e: XmlException) { throw SvgException("not XML: ${e.message}") }
        if (root.local != "svg") throw SvgException("not an SVG: its root is <${root.name}>")
        return Reading(root, metrics).picture()
    }

    private class Reading(val root: XmlElement, val metrics: Metrics) {
        val ops = ArrayList<Op>()
        val skipped = sortedMapOf<String, Int>()
        val byId = HashMap<String, XmlElement>()
        val sheet: Css.Sheet
        var full = false

        init {
            val sheets = ArrayList<Css.Rule>()
            val unread = ArrayList<String>()
            fun index(e: XmlElement) {
                e["id"]?.let { byId.putIfAbsent(it, e) }
                if (e.local == "style") { val s = Css.sheet(e.text, sheets.size); sheets.addAll(s.rules); unread.addAll(s.unread) }
                for (c in e.elements) index(c)
            }
            index(root)
            sheet = Css.Sheet(sheets.sortedWith(compareBy({ it.specificity }, { it.order })), unread)
            for (u in unread) skip("style rule “${u.take(40)}”")
        }

        fun skip(what: String) { skipped[what] = (skipped[what] ?: 0) + 1 }

        fun add(op: Op) {
            if (ops.size >= MOST_OPS) { if (!full) { full = true; skip("operations past $MOST_OPS") }; return }
            ops.add(op)
        }

        fun picture(): Picture {
            val vb = viewBox(root)
            val w = root["width"]?.let { length(it, Float.NaN, vb?.w ?: 300f, 16f) }?.takeIf { it > 0f && !it.isNaN() && !(root["width"] ?: "").endsWith("%") }
                ?: vb?.w ?: 300f
            val h = root["height"]?.let { length(it, Float.NaN, vb?.h ?: 150f, 16f) }?.takeIf { it > 0f && !it.isNaN() && !(root["height"] ?: "").endsWith("%") }
                ?: vb?.h ?: (if (vb != null) w * vb.h / vb.w else 150f)
            val st = Style.ROOT.inherit(this, root, null)
            val vp = Viewport(vb?.w ?: w, vb?.h ?: h)
            add(Op.Save)
            if (vb != null) add(Op.Concat(viewBoxMap(vb, w, h, root["preserveAspectRatio"] ?: "")))
            group(root, st, vp, 1f, 0, HashSet())
            add(Op.Restore)
            val title = root.elements.firstOrNull { it.local == "title" }?.text?.trim()?.ifEmpty { null }
            return Picture(w, h, if (full) ops.subList(0, ops.size).toList().let { balance(it) } else ops.toList(), title, skipped)
        }

        /** (Cut short: its saves closed.) */
        fun balance(l: List<Op>): List<Op> {
            var open = 0
            for (o in l) if (o === Op.Save) open++ else if (o === Op.Restore) open--
            return l + List(max(0, open)) { Op.Restore }
        }

        /** The user space a length's percentage is of. */
        class Viewport(val w: Float, val h: Float) { val diag get() = sqrt((w * w + h * h) / 2) }

        fun group(e: XmlElement, st: Style, vp: Viewport, alpha: Float, depth: Int, using: MutableSet<XmlElement>) {
            for (c in e.elements) element(c, st, vp, alpha, depth + 1, using)
        }

        fun element(e: XmlElement, parent: Style, vp: Viewport, alpha0: Float, depth: Int, using: MutableSet<XmlElement>) {
            if (depth > MOST_DEPTH || full) return
            val tag = e.local
            if (e.name.contains(':') && !e.name.startsWith("svg:")) return // (an editor's own: Inkscape's, Sodipodi's)
            when (tag) {
                "defs", "title", "desc", "metadata", "style", "linearGradient", "radialGradient", "stop", "clipPath", "symbol", "marker", "mask", "pattern", "filter" -> return
                "script" -> { skip("script (not run)"); return }
                "image" -> { skip("image"); return }
                "foreignObject" -> { skip("foreignObject"); return }
                "textPath" -> { skip("textPath"); return }
                "animate", "animateTransform", "animateMotion", "set", "animateColor" -> { skip("animation"); return }
            }
            val st = parent.inherit(this, e, vp)
            if (!st.display) return
            var alpha = alpha0 * st.opacity
            if (alpha <= 0f) return
            val p = props(e)
            p["filter"]?.takeIf { it != "none" }?.let { skip("filter") }
            p["mask"]?.takeIf { it != "none" }?.let { skip("mask") }
            for (m in listOf("marker-start", "marker-mid", "marker-end", "marker")) if (p[m]?.let { it != "none" } == true) { skip("marker"); break }
            if (st.opacity < 1f && tag in setOf("g", "svg", "use", "a", "switch") && e.elements.size > 1) skip("group opacity (given to each shape)")
            val m = e["transform"]?.let { transform(it) }
            val clip = p["clip-path"]?.let { clipOf(it, e, vp) }
            val wrapped = m != null || clip != null
            if (wrapped) {
                add(Op.Save)
                if (m != null) add(Op.Concat(m))
                if (clip != null) for (c in clip) add(c)
            }
            when (tag) {
                "g", "a" -> group(e, st, vp, alpha, depth, using)
                "switch" -> e.elements.firstOrNull()?.let { element(it, st, vp, alpha, depth + 1, using) }
                "svg" -> nested(e, st, vp, alpha, depth, using)
                "use" -> use(e, st, vp, alpha, depth, using)
                "text" -> text(e, st, vp, alpha)
                "path", "rect", "circle", "ellipse", "line", "polyline", "polygon" -> shape(e, vp)?.let { paint(it, st, vp, alpha) }
                else -> skip("<$tag>")
            }
            if (wrapped) add(Op.Restore)
        }

        fun nested(e: XmlElement, st: Style, vp: Viewport, alpha: Float, depth: Int, using: MutableSet<XmlElement>) {
            val x = len(e["x"], vp.w, st.size); val y = len(e["y"], vp.h, st.size)
            val vb = viewBox(e)
            val w = e["width"]?.let { length(it, 0f, vp.w, st.size) } ?: vp.w
            val h = e["height"]?.let { length(it, 0f, vp.h, st.size) } ?: vp.h
            if (w <= 0f || h <= 0f) return
            add(Op.Save)
            add(Op.Concat(Aff.translate(x, y)))
            add(Op.Clip(Shapes.rect(0f, 0f, w, h, 0f, 0f).floats(), false))
            if (vb != null) add(Op.Concat(viewBoxMap(vb, w, h, e["preserveAspectRatio"] ?: "")))
            group(e, st, Viewport(vb?.w ?: w, vb?.h ?: h), alpha, depth, using)
            add(Op.Restore)
        }

        fun use(e: XmlElement, st: Style, vp: Viewport, alpha: Float, depth: Int, using: MutableSet<XmlElement>) {
            val href = (e["href"] ?: e["xlink:href"])?.trim() ?: return
            if (!href.startsWith("#")) { skip("use of another file"); return }
            val ref = byId[href.substring(1)] ?: return
            // (Itself, or what holds it: drawn once, not forever.)
            var a: XmlElement? = e
            while (a != null) { if (a === ref) return; a = a.parent }
            if (ref in using) return
            using.add(ref)
            add(Op.Save)
            val x = len(e["x"], vp.w, st.size); val y = len(e["y"], vp.h, st.size)
            if (x != 0f || y != 0f) add(Op.Concat(Aff.translate(x, y)))
            if (ref.local == "symbol" || ref.local == "svg") {
                val vb = viewBox(ref)
                val w = (e["width"] ?: ref["width"])?.let { length(it, 0f, vp.w, st.size) } ?: vp.w
                val h = (e["height"] ?: ref["height"])?.let { length(it, 0f, vp.h, st.size) } ?: vp.h
                val rs = st.inherit(this, ref, vp)
                if (w > 0f && h > 0f && rs.display) {
                    if (vb != null) add(Op.Concat(viewBoxMap(vb, w, h, ref["preserveAspectRatio"] ?: "")))
                    group(ref, rs, Viewport(vb?.w ?: w, vb?.h ?: h), alpha * rs.opacity, depth, using)
                }
            } else element(ref, st, vp, alpha, depth + 1, using)
            add(Op.Restore)
            using.remove(ref)
        }

        // ---- Shapes and their paint ----

        fun shape(e: XmlElement, vp: Viewport): PathBuf? {
            val em = 16f
            return when (e.local) {
                "path" -> e["d"]?.let { Shapes.path(it) }
                "rect" -> {
                    val w = len(e["width"], vp.w, em); val h = len(e["height"], vp.h, em)
                    if (w <= 0f || h <= 0f) null else {
                        var rx = e["rx"]?.let { length(it, -1f, vp.w, em) }?.takeIf { it >= 0f }
                        var ry = e["ry"]?.let { length(it, -1f, vp.h, em) }?.takeIf { it >= 0f }
                        if (rx == null) rx = ry; if (ry == null) ry = rx
                        Shapes.rect(len(e["x"], vp.w, em), len(e["y"], vp.h, em), w, h, rx ?: 0f, ry ?: 0f)
                    }
                }
                "circle" -> len(e["r"], vp.diag, em).takeIf { it > 0f }?.let { r -> Shapes.ellipse(len(e["cx"], vp.w, em), len(e["cy"], vp.h, em), r, r) }
                "ellipse" -> {
                    val rx = len(e["rx"], vp.w, em); val ry = len(e["ry"], vp.h, em)
                    if (rx <= 0f || ry <= 0f) null else Shapes.ellipse(len(e["cx"], vp.w, em), len(e["cy"], vp.h, em), rx, ry)
                }
                "line" -> PathBuf().apply { moveTo(len(e["x1"], vp.w, em), len(e["y1"], vp.h, em)); lineTo(len(e["x2"], vp.w, em), len(e["y2"], vp.h, em)) }
                "polyline", "polygon" -> Shapes.poly(numbers(e["points"] ?: ""), e.local == "polygon")
                else -> null
            }
        }

        fun paint(p: PathBuf, st: Style, vp: Viewport, alpha: Float) {
            if (!st.visible) return
            val box = p.box()
            val floats = p.floats()
            paintOf(st.fill, st, st.fillOpacity * alpha, box, vp)?.let { add(Op.Fill(floats, st.fillRule == "evenodd", it)) }
            val pen = st.pen(vp) ?: return
            paintOf(st.stroke, st, st.strokeOpacity * alpha, box, vp)?.let { add(Op.Stroke(floats, pen, it)) }
        }

        /** A paint as written (a colour, `url(#gradient)` and its fallback, currentColor), [opacity] in it; null: none. */
        fun paintOf(v: String, st: Style, opacity: Float, box: Box?, vp: Viewport): Paint? {
            val t = v.trim()
            if (t.isEmpty() || t == "none" || opacity <= 0f) return null
            if (t.startsWith("url(")) {
                val id = Regex("""url\(\s*['"]?#([^)'"\s]+)['"]?\s*\)""").find(t)?.groupValues?.get(1)
                val after = t.substringAfter(')').trim()
                val ref = id?.let { byId[it] }
                if (ref != null && (ref.local == "linearGradient" || ref.local == "radialGradient")) return gradient(ref, st, opacity, box, vp)
                if (ref != null && ref.local == "pattern") skip("pattern")
                return if (after.isNotEmpty()) paintOf(after, st, opacity, box, vp) else null
            }
            val c = (if (t == "currentColor") Css.color(st.color) else Css.color(t)) ?: return null
            return Solid(Css.fade(c, opacity)).takeIf { (it.argb ushr 24) != 0 }
        }

        /** An attribute of a gradient, or of the one it points to (href), and on. */
        fun gattr(g: XmlElement, name: String): String? {
            var e: XmlElement? = g
            var n = 0
            while (e != null && n++ < 8) {
                e[name]?.let { return it }
                e = (e["href"] ?: e["xlink:href"])?.removePrefix("#")?.let { byId[it] }
            }
            return null
        }

        fun stops(g: XmlElement): List<XmlElement> {
            var e: XmlElement? = g
            var n = 0
            while (e != null && n++ < 8) {
                val s = e.elements.filter { it.local == "stop" }
                if (s.isNotEmpty()) return s
                e = (e["href"] ?: e["xlink:href"])?.removePrefix("#")?.let { byId[it] }
            }
            return emptyList()
        }

        fun gradient(g: XmlElement, st: Style, opacity: Float, box: Box?, vp: Viewport): Paint? {
            val raw = stops(g)
            if (raw.isEmpty()) return null
            val colors = IntArray(raw.size)
            val offsets = FloatArray(raw.size)
            var last = 0f
            for ((k, s) in raw.withIndex()) {
                val sp = props(s)
                val o = (s["offset"] ?: "0").trim().let { if (it.endsWith("%")) (it.dropLast(1).toFloatOrNull() ?: 0f) / 100f else it.toFloatOrNull() ?: 0f }.coerceIn(0f, 1f)
                last = max(last, o)
                offsets[k] = last
                val cv = sp["stop-color"] ?: "black"
                val c = (if (cv == "currentColor") Css.color(sp["color"] ?: st.color) else Css.color(cv)) ?: 0xFF000000.toInt()
                val a = sp["stop-opacity"]?.let { opacityOf(it) } ?: 1f
                colors[k] = Css.fade(c, a * opacity)
            }
            if (raw.size == 1) return Solid(colors[0])
            val user = gattr(g, "gradientUnits") == "userSpaceOnUse"
            var m = Aff.ID
            if (!user) {
                if (box == null || box.w <= 0f || box.h <= 0f) return null
                m = Aff(box.w, 0f, 0f, box.h, box.l, box.t)
            }
            gattr(g, "gradientTransform")?.let { transform(it) }?.let { m = m.times(it) }
            val tile = when (gattr(g, "spreadMethod")) { "repeat" -> 1; "reflect" -> 2; else -> 0 }
            fun a(n: String, d: String, whole: Float): Float {
                val s = gattr(g, n) ?: d
                return if (!user && s.trim().endsWith("%")) (s.trim().dropLast(1).toFloatOrNull() ?: 0f) / 100f
                else if (!user) s.trim().toFloatOrNull() ?: length(s, 0f, 1f, st.size) else length(s, 0f, whole, st.size)
            }
            return if (g.local == "linearGradient") {
                val x1 = a("x1", "0%", vp.w); val y1 = a("y1", "0%", vp.h); val x2 = a("x2", "100%", vp.w); val y2 = a("y2", "0%", vp.h)
                if (x1 == x2 && y1 == y2) Solid(colors.last()) else Gradient(true, x1, y1, x2, y2, 0f, colors, offsets, tile, m)
            } else {
                val cx = a("cx", "50%", vp.w); val cy = a("cy", "50%", vp.h); val r = a("r", "50%", vp.diag)
                val fx = gattr(g, "fx")?.let { a("fx", it, vp.w) } ?: cx
                val fy = gattr(g, "fy")?.let { a("fy", it, vp.h) } ?: cy
                if (fx != cx || fy != cy) skip("radial gradient's focus (drawn from its centre)")
                if (gattr(g, "fr") != null) skip("radial gradient's focal radius")
                if (r <= 0f) Solid(colors.last()) else Gradient(false, cx, cy, 0f, 0f, r, colors, offsets, tile, m)
            }
        }

        /** The clip a `clip-path` names, as operations (a path, the union of its shapes); null: none. */
        fun clipOf(v: String, e: XmlElement, vp: Viewport): List<Op>? {
            if (v == "none") return null
            val id = Regex("""url\(\s*['"]?#([^)'"\s]+)['"]?\s*\)""").find(v)?.groupValues?.get(1)
            if (id == null) { skip("clip-path “${v.take(30)}”"); return null }
            val cp = byId[id]?.takeIf { it.local == "clipPath" } ?: return null
            val parts = ArrayList<Float>()
            var evenOdd = false
            fun addShape(c: XmlElement, m0: Aff) {
                val cs = props(c)
                if (cs["display"] == "none" || cs["visibility"] == "hidden") return
                val m = c["transform"]?.let { transform(it) }?.let { m0.times(it) } ?: m0
                when (c.local) {
                    "use" -> {
                        val ref = (c["href"] ?: c["xlink:href"])?.removePrefix("#")?.let { byId[it] } ?: return
                        if (ref.local in setOf("path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text"))
                            addShape(ref, m.times(Aff.translate(len(c["x"], vp.w, 16f), len(c["y"], vp.h, 16f))))
                    }
                    "text" -> skip("text as a clip")
                    else -> {
                        val p = shape(c, vp) ?: return
                        if ((cs["clip-rule"] ?: props(cp)["clip-rule"]) == "evenodd") evenOdd = true
                        for (f in PathBuf.mapped(p.floats(), m)) parts.add(f)
                    }
                }
            }
            var m = cp["transform"]?.let { transform(it) } ?: Aff.ID
            if (cp["clipPathUnits"] == "objectBoundingBox") {
                val box = boxOf(e, vp) ?: return listOf(Op.Clip(FloatArray(0), false))
                m = Aff(box.w, 0f, 0f, box.h, box.l, box.t).times(m)
            }
            for (c in cp.elements) addShape(c, m)
            if (props(cp)["clip-path"] != null) skip("clip path of a clip path")
            return listOf(Op.Clip(parts.toFloatArray(), evenOdd))
        }

        /** An element's box in its own user space (its shape's; a group's: its shapes' together, transforms not counted). */
        fun boxOf(e: XmlElement, vp: Viewport, depth: Int = 0): Box? {
            if (depth > 16) return null
            shape(e, vp)?.box()?.let { return it }
            var l = Float.POSITIVE_INFINITY; var t = Float.POSITIVE_INFINITY; var r = Float.NEGATIVE_INFINITY; var b = Float.NEGATIVE_INFINITY
            for (c in e.elements) boxOf(c, vp, depth + 1)?.let { l = min(l, it.l); t = min(t, it.t); r = max(r, it.r); b = max(b, it.b) }
            return if (l > r) null else Box(l, t, r, b)
        }

        // ---- Text ----

        class Run(val s: String, val st: Style, val x: Float?, val y: Float?, val dx: Float, val dy: Float)

        fun text(e: XmlElement, st: Style, vp: Viewport, alpha: Float) {
            val runs = ArrayList<Run>()
            fun first(v: String?) = v?.let { numbersOf(it, vp, st.size).firstOrNull() }
            fun collect(n: XmlElement, s: Style, top: Boolean) {
                if ((numbers(n["x"] ?: "").size > 1 || numbers(n["y"] ?: "").size > 1)) skip("a position for each letter (the first taken)")
                var at = Run("", s, first(n["x"]), first(n["y"]), first(n["dx"]) ?: 0f, first(n["dy"]) ?: 0f)
                var placed = false
                for (c in n.children) {
                    if (c is String) {
                        runs.add(if (!placed) at.let { Run(c, s, it.x, it.y, it.dx, it.dy) } else Run(c, s, null, null, 0f, 0f))
                        placed = true
                    } else if (c is XmlElement) {
                        when (c.local) {
                            "tspan" -> {
                                if (!placed) { runs.add(at); placed = true }
                                val cs = s.inherit(this, c, vp)
                                if (cs.display) collect(c, cs, false)
                            }
                            "textPath" -> skip("textPath")
                            "title", "desc" -> {}
                            else -> skip("<${c.local}> in text")
                        }
                    }
                }
                if (!placed && !top) runs.add(at)
            }
            collect(e, st, true)
            // (Spaces as SVG keeps them by default: new lines and tabs made spaces, runs of them one, none at the ends.)
            val texts = ArrayList<String>()
            var prevSpace = true
            for (r in runs) {
                val b = StringBuilder()
                for (ch in r.s) {
                    val c = if (ch == '\n' || ch == '\r' || ch == '\t') ' ' else ch
                    if (c == ' ') { if (!prevSpace) b.append(' '); prevSpace = true } else { b.append(c); prevSpace = false }
                }
                texts.add(b.toString())
            }
            for (k in texts.indices.reversed()) { if (texts[k].isEmpty()) continue; texts[k] = texts[k].trimEnd(); break }
            // (Chunks: a run that says its x or y begins one, anchored as its first run says.)
            class Piece(val s: String, val st: Style, val x: Float, val y: Float, val w: Float)
            val chunks = ArrayList<ArrayList<Piece>>()
            var cur = ArrayList<Piece>()
            var x = 0f; var y = 0f
            for ((k, r) in runs.withIndex()) {
                if ((r.x != null || r.y != null) && cur.isNotEmpty()) { chunks.add(cur); cur = ArrayList() }
                if (r.x != null) x = r.x
                if (r.y != null) y = r.y
                x += r.dx; y += r.dy
                val s = texts[k]
                if (s.isEmpty()) continue
                val w = metrics.width(s, r.st.size, r.st.font) + r.st.spacing * s.length
                cur.add(Piece(s, r.st, x, y, w))
                x += w
            }
            if (cur.isNotEmpty()) chunks.add(cur)
            for (ch in chunks) {
                val anchor = ch.first().st.anchor
                val pan = when (anchor) { "middle" -> 0f; "end" -> 1f; else -> -1f }
                val total = ch.sumOf { it.w.toDouble() }.toFloat()
                val shift = when (anchor) { "middle" -> -total / 2; "end" -> -total; else -> 0f }
                for (p in ch) {
                    if (!p.st.visible) continue
                    if (p.st.spacing != 0f) skip("letter-spacing")
                    val base = p.y + when (p.st.baseline) {
                        "middle", "central" -> p.st.size * 0.35f
                        "hanging", "text-before-edge", "before-edge", "text-top" -> p.st.size * 0.8f
                        "text-after-edge", "after-edge", "ideographic", "text-bottom" -> -p.st.size * 0.22f
                        "mathematical" -> p.st.size * 0.25f
                        else -> 0f
                    }
                    val box = Box(p.x + shift, base - p.st.size * 0.8f, p.x + shift + p.w, base + p.st.size * 0.2f)
                    val fill = paintOf(p.st.fill, p.st, p.st.fillOpacity * alpha, box, vp)
                    val pen = p.st.pen(vp)
                    val stroke = if (pen != null) paintOf(p.st.stroke, p.st, p.st.strokeOpacity * alpha, box, vp) else null
                    if (fill == null && stroke == null) continue
                    // (One piece alone: placed by the player, which measures its own face; several: one after another by [metrics].)
                    if (ch.size == 1) add(Op.Text(p.s, p.x, base, p.st.size, p.st.font, pan, fill, stroke, pen))
                    else add(Op.Text(p.s, p.x + shift, base, p.st.size, p.st.font, -1f, fill, stroke, pen))
                }
            }
        }

        // ---- Properties ----

        /** [e]'s declared properties: its presentation attributes, then the style sheet's rules that match it, then its style attribute. */
        fun props(e: XmlElement): HashMap<String, String> {
            val p = HashMap<String, String>()
            for ((k, v) in e.attrs) if (k in PROPS) p[k] = v.trim()
            for (r in sheet.rules) if (r.matches(e)) for ((k, v) in r.decls) p[k] = v
            e["style"]?.let { for ((k, v) in Css.declarations(it)) p[k] = v }
            return p
        }
    }

    /** The properties read (presentation attributes as SVG has them). */
    val PROPS = setOf("fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-opacity", "stroke-linecap", "stroke-linejoin",
        "stroke-miterlimit", "stroke-dasharray", "stroke-dashoffset", "opacity", "color", "display", "visibility", "font-family", "font-size",
        "font-weight", "font-style", "font", "text-anchor", "dominant-baseline", "alignment-baseline", "letter-spacing", "clip-path", "clip-rule",
        "mask", "filter", "marker-start", "marker-mid", "marker-end", "marker", "stop-color", "stop-opacity", "vector-effect", "paint-order")

    /** What is inherited down the drawing, and what is not ([opacity], [display]). */
    private class Style(
        val fill: String, val fillOpacity: Float, val fillRule: String, val stroke: String, val strokeWidth: String, val strokeOpacity: Float,
        val cap: String, val join: String, val miter: Float, val dash: String, val dashOffset: String, val color: String,
        val family: String, val size: Float, val weight: String, val italic: Boolean, val anchor: String, val baseline: String, val spacing: Float,
        val visible: Boolean, val opacity: Float = 1f, val display: Boolean = true,
    ) {
        val font: Font get() {
            val fam = family.split(',').map { it.trim().trim('"', '\'').lowercase() }.firstOrNull { it.isNotEmpty() } ?: "sans-serif"
            val kind = when {
                fam == "serif" || "times" in fam || "georgia" in fam || "garamond" in fam || "palatino" in fam || "cambria" in fam -> Font.SERIF
                fam == "monospace" || "mono" in fam || "courier" in fam || "consol" in fam || "menlo" in fam -> Font.MONO
                else -> Font.SANS
            }
            val w = when (weight) { "bold", "bolder" -> 700; "normal" -> 400; "lighter" -> 300; else -> weight.toIntOrNull() ?: 400 }
            return Font(kind, w.coerceIn(100, 900), italic)
        }

        /** Its stroke's pen; null when it draws none. */
        fun pen(vp: Reading.Viewport): Pen? {
            if (stroke == "none") return null
            val wd = length(strokeWidth, 1f, vp.diag, size)
            if (wd <= 0f) return null
            val dashes = if (dash == "none") null else numbersOf(dash, vp, size).let { d ->
                if (d.isEmpty() || d.any { it < 0f } || d.all { it == 0f }) null else if (d.size % 2 == 1) d + d else d
            }
            return Pen(wd, when (cap) { "round" -> 1; "square" -> 2; else -> 0 }, when (join) { "round" -> 1; "bevel" -> 2; else -> 0 },
                max(1f, miter), dashes, length(dashOffset, 0f, vp.diag, size))
        }

        fun inherit(r: Reading, e: XmlElement, vp: Reading.Viewport?): Style {
            val p = r.props(e)
            // ("font: italic bold 12px serif": what it can read of it.)
            p["font"]?.let { f ->
                val words = f.split(' ').filter { it.isNotEmpty() }
                for (w in words) when {
                    w == "italic" || w == "oblique" -> p.putIfAbsent("font-style", w)
                    w == "bold" || w.toIntOrNull()?.let { it in 100..900 } == true -> p.putIfAbsent("font-weight", w)
                    Regex("""[\d.]+(px|pt|em|%)?(/.*)?""").matches(w) -> p.putIfAbsent("font-size", w.substringBefore('/'))
                }
                words.lastOrNull()?.let { p.putIfAbsent("font-family", f.substring(f.indexOf(it))) }
            }
            fun s(k: String, was: String) = p[k]?.takeIf { it != "inherit" } ?: was
            fun f(k: String, was: Float) = p[k]?.takeIf { it != "inherit" }?.let { opacityOf(it) } ?: was
            val size = p["font-size"]?.takeIf { it != "inherit" }?.let { v ->
                when (v) { "small" -> 13f; "medium" -> 16f; "large" -> 18f; "x-large" -> 24f; "x-small" -> 10f; "smaller" -> size / 1.2f; "larger" -> size * 1.2f
                    else -> length(v, size, size, size) }
            }?.takeIf { it > 0f } ?: size
            p["vector-effect"]?.takeIf { it == "non-scaling-stroke" }?.let { r.skip("non-scaling-stroke") }
            p["paint-order"]?.takeIf { it.startsWith("stroke") }?.let { r.skip("paint-order") }
            val stroke = s("stroke", stroke)
            return Style(
                s("fill", fill), f("fill-opacity", fillOpacity), s("fill-rule", fillRule), stroke, s("stroke-width", strokeWidth),
                f("stroke-opacity", strokeOpacity), s("stroke-linecap", cap), s("stroke-linejoin", join),
                p["stroke-miterlimit"]?.toFloatOrNull() ?: miter, s("stroke-dasharray", dash), s("stroke-dashoffset", dashOffset), s("color", color),
                s("font-family", family), size, s("font-weight", weight), p["font-style"]?.let { it == "italic" || it == "oblique" } ?: italic,
                s("text-anchor", anchor), p["dominant-baseline"] ?: p["alignment-baseline"] ?: baseline,
                p["letter-spacing"]?.let { if (it == "normal") 0f else length(it, 0f, size, size) } ?: spacing,
                p["visibility"]?.let { it != "hidden" && it != "collapse" } ?: visible,
                p["opacity"]?.let { opacityOf(it) } ?: 1f, p["display"] != "none",
            )
        }

        companion object {
            val ROOT = Style("black", 1f, "nonzero", "none", "1", 1f, "butt", "miter", 4f, "none", "0", "black",
                "sans-serif", 16f, "normal", false, "start", "auto", 0f, true)
        }
    }

    // ---- Values ----

    fun opacityOf(v: String): Float {
        val t = v.trim()
        return (if (t.endsWith("%")) (t.dropLast(1).toFloatOrNull() ?: 100f) / 100f else t.toFloatOrNull() ?: 1f).coerceIn(0f, 1f)
    }

    private fun len(v: String?, whole: Float, em: Float) = if (v == null) 0f else length(v, 0f, whole, em)

    /** A length as written ("12", "12px", "1.5em", "50%" of [whole]); [d] when it is none. */
    fun length(s: String, d: Float, whole: Float, em: Float): Float {
        val t = s.trim()
        if (t.isEmpty()) return d
        val m = LENGTH.matchEntire(t) ?: return d
        val v = m.groupValues[1].toFloatOrNull() ?: return d
        return when (m.groupValues[2].lowercase()) {
            "pt" -> v * 4f / 3f; "pc" -> v * 16f; "mm" -> v * 96f / 25.4f; "cm" -> v * 96f / 2.54f; "in" -> v * 96f
            "em", "rem" -> v * em; "ex" -> v * em / 2f; "%" -> v / 100f * whole; else -> v
        }
    }
    private val LENGTH = Regex("""^([-+]?(?:\d+\.?\d*|\.\d+)(?:[eE][-+]?\d+)?)\s*(px|pt|pc|mm|cm|in|em|rem|ex|%|PX|PT)?$""")

    /** The numbers of a list ("1,2 3-4"). */
    fun numbers(s: String): FloatArray = Shapes.Scan(s).all()

    /** A list of lengths ("4 2", "1em,5%"). */
    private fun numbersOf(s: String, vp: Reading.Viewport, em: Float): FloatArray =
        s.split(',', ' ', '\t', '\n').filter { it.isNotBlank() }.map { length(it, 0f, vp.diag, em) }.toFloatArray()

    /** A viewBox, when it has one that draws (its width and height above 0). */
    private fun viewBox(e: XmlElement): Box? = numbers(e["viewBox"] ?: "").takeIf { it.size == 4 && it[2] > 0f && it[3] > 0f }?.let { Box(it[0], it[1], it[0] + it[2], it[1] + it[3]) }

    /** What maps [vb] into [w] × [h], as preserveAspectRatio says. */
    fun viewBoxMap(vb: Box, w: Float, h: Float, par: String): Aff {
        val sx = w / vb.w
        val sy = h / vb.h
        val words = par.trim().split(Regex("""\s+""")).filter { it.isNotEmpty() && it != "defer" }
        val align = words.firstOrNull() ?: "xMidYMid"
        if (align == "none") return Aff(sx, 0f, 0f, sy, -vb.l * sx, -vb.t * sy)
        val k = if (words.getOrNull(1) == "slice") max(sx, sy) else min(sx, sy)
        val tx = when { "xMin" in align -> 0f; "xMax" in align -> w - vb.w * k; else -> (w - vb.w * k) / 2 }
        val ty = when { "YMin" in align -> 0f; "YMax" in align -> h - vb.h * k; else -> (h - vb.h * k) / 2 }
        return Aff(k, 0f, 0f, k, tx - vb.l * k, ty - vb.t * k)
    }

    /** A transform list ("translate(10 20) rotate(30 5 5)"); null when it says nothing it can read. */
    fun transform(s: String): Aff? {
        var t = Aff.ID
        var any = false
        for (m in Regex("""(matrix|translate|scale|rotate|skewX|skewY)\s*\(([^)]*)\)""").findAll(s)) {
            val a = numbers(m.groupValues[2])
            val step = when (m.groupValues[1]) {
                "matrix" -> if (a.size == 6) Aff(a[0], a[1], a[2], a[3], a[4], a[5]) else null
                "translate" -> a.getOrNull(0)?.let { Aff.translate(it, a.getOrElse(1) { 0f }) }
                "scale" -> a.getOrNull(0)?.let { s -> Aff.scale(s, a.getOrElse(1) { s }) }
                "rotate" -> a.getOrNull(0)?.let { r ->
                    if (a.size >= 3) Aff.translate(a[1], a[2]).times(Aff.rotate(r)).times(Aff.translate(-a[1], -a[2])) else Aff.rotate(r)
                }
                "skewX" -> a.getOrNull(0)?.let { Aff.skewX(it) }
                "skewY" -> a.getOrNull(0)?.let { Aff.skewY(it) }
                else -> null
            } ?: continue
            t = t.times(step)
            any = true
        }
        return if (any && t.finite) t else null
    }
}
