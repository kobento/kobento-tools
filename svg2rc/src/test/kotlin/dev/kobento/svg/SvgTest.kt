package dev.kobento.svg

import androidx.compose.remote.core.operations.PathData
import androidx.compose.remote.creation.RemoteComposeWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SvgTest {
    private fun read(body: String, attrs: String = """viewBox="0 0 100 100"""") = SvgReader.read("""<svg xmlns="http://www.w3.org/2000/svg" $attrs>$body</svg>""")
    private inline fun <reified T : Op> Picture.all() = ops.filterIsInstance<T>()
    private fun near(a: Float, b: Float, eps: Float = 1e-3f) = assertTrue(kotlin.math.abs(a - b) <= eps, "$a is not $b")

    /** The kinds of a path's segments, as letters: M L Q C Z. */
    private fun kinds(p: FloatArray): String = buildString {
        for (v in p) if (v.isNaN()) append(when (v.toRawBits()) {
            PathData.MOVE_NAN.toRawBits() -> 'M'; PathData.LINE_NAN.toRawBits() -> 'L'; PathData.QUADRATIC_NAN.toRawBits() -> 'Q'
            PathData.CUBIC_NAN.toRawBits() -> 'C'; PathData.CLOSE_NAN.toRawBits() -> 'Z'; else -> '?' })
    }

    // ---- XML ----

    @Test fun xmlReadsElementsTextAndEntities() {
        val e = Xml.parse("""<?xml version="1.0"?><!-- c --><!DOCTYPE svg [ <!ENTITY a "x"> ]><a k='1 &amp; 2'><b/>t&lt;&#65;&#x42;&a;<![CDATA[<raw>]]></a>""")
        assertEquals("a", e.name)
        assertEquals("1 & 2", e["k"])
        assertEquals(1, e.elements.size)
        // (An entity of the DTD is not expanded: left as written.)
        assertEquals("t<AB&a;<raw>", e.text)
    }

    @Test fun xmlRefusesWhatIsNotWellFormed() {
        assertFailsWith<XmlException> { Xml.parse("<a><b></a>") }
        assertFailsWith<XmlException> { Xml.parse("<a>") }
        assertFailsWith<XmlException> { Xml.parse("<a/><b/>") }
        assertFailsWith<XmlException> { Xml.parse("<a>" + "<g>".repeat(300) + "</g>".repeat(300) + "</a>") }
        assertFailsWith<SvgException> { SvgReader.read("<html/>") }
        assertFailsWith<SvgException> { SvgReader.read("not xml") }
    }

    // ---- Paths ----

    @Test fun pathDataEveryCommand() {
        val p = Shapes.path("M10 10 l10 0 H40 v10 h-5 V30 C40 40 50 40 50 30 s10 -10 10 0 Q70 20 80 30 t10 0 A5 5 0 0 1 95 35 z m5 5 L1 1")!!
        assertEquals("MLLLLLCCQQCZML", kinds(p.floats()))
        // (After z, m is from where the figure began: (10, 10) moved by (5, 5).)
        val f = p.floats()
        val m = f.indexOfLast { it.toRawBits() == PathData.MOVE_NAN.toRawBits() }
        near(f[m + 1], 15f); near(f[m + 2], 15f)
    }

    @Test fun pathNumbersWrittenTogether() {
        // ("1.5.5" is 1.5 and .5; "-1-1" two numbers; arc flags without spaces: "a5 5 0 015 5")
        val p = Shapes.path("M0 0L1.5.5-1-1a5 5 0 015 5")!!
        val f = p.floats()
        assertEquals("MLLC", kinds(f).take(4))
        near(f[f.size - 2], 4f); near(f[f.size - 1], 4f)
    }

    @Test fun pathStopsAtAnError() {
        val p = Shapes.path("M0 0 L10 10 L20 x L30 30")!!
        assertEquals("ML", kinds(p.floats()))
        assertNull(Shapes.path("L10 10"))
        assertNull(Shapes.path(""))
    }

    @Test fun arcEndsWhereItSays() {
        val p = PathBuf()
        p.moveTo(0f, 0f)
        Shapes.arc(p, 0f, 0f, 50f, 50f, 0f, false, true, 100f, 0f)
        near(p.x, 100f); near(p.y, 0f)
        val b = p.box()!!
        // (A half circle above or below the line, 50 deep.)
        near(kotlin.math.abs(if (b.t < -1f) b.t else b.b), 50f, 0.5f)
        // (A radius too small is grown to reach.)
        val q = PathBuf(); q.moveTo(0f, 0f); Shapes.arc(q, 0f, 0f, 1f, 1f, 0f, false, true, 100f, 0f)
        near(q.x, 100f)
    }

    @Test fun shapesBecomePaths() {
        val p = read("""<rect x="1" y="2" width="10" height="20"/><rect width="10" height="10" rx="2"/><circle cx="5" cy="5" r="5"/><ellipse rx="3" ry="2"/>
            <line x1="0" y1="0" x2="5" y2="5" stroke="red"/><polyline points="0,0 5,5 10,0" fill="none" stroke="blue"/><polygon points="0 0 5 5 10 0"/><rect width="0" height="5"/>""")
        val fills = p.all<Op.Fill>()
        assertEquals(6, fills.size) // (a line too, its fill empty, as SVG has it; a rect 0 wide none)
        assertEquals("MLLLZ", kinds(fills[0].path))
        assertTrue(kinds(fills[1].path).count { it == 'C' } == 4)
        assertEquals(2, p.all<Op.Stroke>().size)
    }

    // ---- Transforms, viewBox ----

    @Test fun transformsCompose() {
        val m = SvgReader.transform("translate(10, 20) scale(2) rotate(90)")!!
        // (A point (1, 0): turned to (0, 1), doubled to (0, 2), moved to (10, 22).)
        near(m.x(1f, 0f), 10f); near(m.y(1f, 0f), 22f)
        val r = SvgReader.transform("rotate(180 50 50)")!!
        near(r.x(0f, 0f), 100f); near(r.y(0f, 0f), 100f)
        val k = SvgReader.transform("skewX(45)")!!
        near(k.x(0f, 1f), 1f)
        assertNull(SvgReader.transform("nonsense"))
        val mm = SvgReader.transform("matrix(1 2 3 4 5 6)")!!
        assertEquals(Aff(1f, 2f, 3f, 4f, 5f, 6f), mm)
        val inv = mm.inverse()!!.times(mm)
        near(inv.a, 1f); near(inv.d, 1f); near(inv.e, 0f)
    }

    @Test fun viewBoxAndPreserveAspectRatio() {
        val vb = Box(0f, 0f, 10f, 10f)
        val meet = SvgReader.viewBoxMap(vb, 200f, 100f, "")
        near(meet.a, 10f); near(meet.e, 50f); near(meet.f, 0f)
        val slice = SvgReader.viewBoxMap(vb, 200f, 100f, "xMinYMin slice")
        near(slice.a, 20f); near(slice.e, 0f)
        val none = SvgReader.viewBoxMap(vb, 200f, 100f, "none")
        near(none.a, 20f); near(none.d, 10f)
        val p = read("", """width="2in" height="96" viewBox="0 0 10 10"""")
        near(p.width, 192f); near(p.height, 96f)
        val q = read("", """viewBox="0 0 40 30"""")
        near(q.width, 40f); near(q.height, 30f)
    }

    // ---- Style ----

    @Test fun coloursAsWritten() {
        assertEquals(0xFFFF0000.toInt(), Css.color("#f00"))
        assertEquals(0x80FF0000.toInt(), Css.color("#ff000080"))
        assertEquals(0xFF008000.toInt(), Css.color("green"))
        assertEquals(0xFF0000FF.toInt(), Css.color("rgb(0, 0, 255)"))
        assertEquals(0x80FF0000.toInt(), Css.color("rgba(100%,0%,0%,0.5)"))
        assertEquals(0xFFFF0000.toInt(), Css.color("hsl(0, 100%, 50%)"))
        assertEquals(0, Css.color("transparent"))
        assertNull(Css.color("url(#x)"))
        assertNull(Css.color("#ggg"))
    }

    @Test fun styleCascade() {
        val p = read("""<style>.a { fill: #00f } rect { fill: #0f0 } #x { stroke: red } g circle { fill: red } :hover { fill: red }</style>
            <rect class="a" fill="#f00" width="1" height="1"/>
            <rect id="x" style="fill: #ff0" width="1" height="1"/>
            <g fill="#123456"><rect width="1" height="1" fill="inherit"/><circle r="1"/></g>""")
        val fills = p.all<Op.Fill>().map { (it.paint as Solid).argb }
        // (A class rule over the attribute; the style attribute over all; a tag's rule over an attribute; inherited from the group.)
        assertEquals(listOf(0xFF0000FF.toInt(), 0xFFFFFF00.toInt(), 0xFF00FF00.toInt(), 0xFF123456.toInt()), fills)
        assertEquals(1, p.all<Op.Stroke>().size)
        assertTrue(p.skipped.keys.any { it.contains("g circle") })
        assertTrue(p.skipped.keys.any { it.contains(":hover") })
    }

    @Test fun opacityAndCurrentColor() {
        val p = read("""<g color="#0000ff" opacity="0.5"><rect width="1" height="1" fill="currentColor" fill-opacity="0.5"/></g><rect width="1" height="1" fill="red" opacity="0"/>""")
        val f = p.all<Op.Fill>().single()
        val c = (f.paint as Solid).argb
        assertEquals(0x0000FF, c and 0xFFFFFF)
        assertEquals(64, c ushr 24)
    }

    @Test fun strokePen() {
        val p = read("""<path d="M0 0 L10 10" stroke="red" stroke-width="3" stroke-linecap="round" stroke-linejoin="bevel" stroke-dasharray="4 2 1" stroke-dashoffset="1"/>""")
        val pen = p.all<Op.Stroke>().single().pen
        assertEquals(3f, pen.width); assertEquals(1, pen.cap); assertEquals(2, pen.join)
        // (An odd list repeated, as SVG says.)
        assertEquals(listOf(4f, 2f, 1f, 4f, 2f, 1f), pen.dash!!.toList())
        assertEquals(1f, pen.dashOffset)
        // (No stroke without a paint, or with a width of 0.)
        assertEquals(0, read("""<path d="M0 0 L1 1" stroke-width="3"/>""").all<Op.Stroke>().size)
        assertEquals(0, read("""<path d="M0 0 L1 1" stroke="red" stroke-width="0"/>""").all<Op.Stroke>().size)
    }

    @Test fun displayAndVisibility() {
        val p = read("""<g display="none"><rect width="1" height="1"/></g><rect width="1" height="1" visibility="hidden"/><g visibility="hidden"><rect width="1" height="1" visibility="visible"/></g>""")
        assertEquals(1, p.all<Op.Fill>().size)
    }

    // ---- Gradients, clips, use ----

    @Test fun gradientsInTheBoxOfTheShape() {
        val p = read("""<defs><linearGradient id="g"><stop offset="0" stop-color="red"/><stop offset="50%" stop-color="blue" stop-opacity=".5"/><stop offset="0.2" stop-color="lime"/></linearGradient>
            <radialGradient id="r" href="#g" cx="0.3" fx="0.2" gradientTransform="scale(2)" spreadMethod="reflect"/></defs>
            <rect x="10" y="20" width="40" height="10" fill="url(#g)"/><rect width="10" height="10" fill="url(#r) green"/><rect width="10" height="10" fill="url(#missing) green"/>""")
        val (a, b, c) = p.all<Op.Fill>()
        val g = a.paint as Gradient
        assertTrue(g.linear)
        assertEquals(Aff(40f, 0f, 0f, 10f, 10f, 20f), g.matrix)
        // (Offsets never going back.)
        assertEquals(listOf(0f, 0.5f, 0.5f), g.stops.toList())
        assertEquals(0x80, g.colors[1] ushr 24)
        val r = b.paint as Gradient
        assertTrue(!r.linear)
        assertEquals(3, r.colors.size) // (its stops from the one it points to)
        assertEquals(2, r.tile)
        near(r.matrix.a, 20f)
        near(r.x1, 0.3f)
        assertEquals(0xFF008000.toInt(), (c.paint as Solid).argb)
        assertTrue(p.skipped.keys.any { "focus" in it })
    }

    @Test fun linearGradientEndsUnderAnyMap() {
        // (Along x in a box stretched 4 by 1 and slanted: its lines of one colour stay the box's verticals, slanted.)
        val g = Gradient(true, 0f, 0f, 1f, 0f, 0f, intArrayOf(0, -1), floatArrayOf(0f, 1f), 0, Aff(40f, 0f, 10f, 10f, 0f, 0f))
        val (q1, q2) = RcOut.linearEnds(g, g.matrix)
        // (t at a point of the box's right side, (x=1, y=1) → (50, 10), is 1.)
        val t = ((50f - q1.first) * (q2.first - q1.first) + (10f - q1.second) * (q2.second - q1.second)) /
            ((q2.first - q1.first) * (q2.first - q1.first) + (q2.second - q1.second) * (q2.second - q1.second))
        near(t, 1f)
    }

    @Test fun clipPaths() {
        val p = read("""<clipPath id="c"><rect width="5" height="5"/><circle cx="5" cy="5" r="2" transform="translate(1 1)"/></clipPath>
            <clipPath id="b" clipPathUnits="objectBoundingBox"><rect width="0.5" height="1"/></clipPath>
            <g clip-path="url(#c)"><rect width="10" height="10"/></g><rect x="10" y="10" width="20" height="10" clip-path="url(#b)"/>""")
        val clips = p.all<Op.Clip>()
        assertEquals(2, clips.size)
        assertEquals("MLLLZMCCCCZ", kinds(clips[0].path))
        // (In the box of what it clips: x from 10 to 20.)
        val b = PathBuf.bounds(clips[1].path)!!
        near(b.l, 10f); near(b.r, 20f); near(b.t, 10f); near(b.b, 20f)
        // (Saves and restores in pairs.)
        assertEquals(p.ops.count { it === Op.Save }, p.ops.count { it === Op.Restore })
    }

    @Test fun useAndSymbols() {
        val p = read("""<defs><rect id="r" width="2" height="2"/><symbol id="s" viewBox="0 0 10 10"><circle cx="5" cy="5" r="5"/></symbol></defs>
            <use href="#r" x="5"/><use xlink:href="#r" fill="red"/><use href="#s" width="20" height="20"/><use href="#nothing"/><use href="other.svg#r"/>""")
        assertEquals(3, p.all<Op.Fill>().size)
        assertEquals(0xFFFF0000.toInt(), (p.all<Op.Fill>()[1].paint as Solid).argb)
        assertTrue(p.all<Op.Concat>().any { it.m.a == 2f }) // (the symbol's 10 to its 20)
        assertTrue(p.skipped.containsKey("use of another file"))
    }

    @Test fun useThatHoldsItselfIsDrawnOnce() {
        val p = read("""<g id="a"><rect width="1" height="1"/><use href="#a"/></g><g id="b"><use href="#c"/></g><g id="c"><use href="#b"/></g>""")
        assertEquals(1, p.all<Op.Fill>().size)
        // (Use upon use, a billion over: cut at the limit, not followed.)
        val lots = StringBuilder("<defs><rect id=\"l0\" width=\"1\" height=\"1\"/>")
        for (k in 1..9) lots.append("<g id=\"l$k\">").append((1..10).joinToString("") { "<use href=\"#l${k - 1}\"/>" }).append("</g>")
        lots.append("</defs><use href=\"#l9\"/>")
        val big = read(lots.toString())
        assertTrue(big.ops.size <= SvgReader.MOST_OPS + 64)
        assertTrue(big.skipped.keys.any { "past" in it })
    }

    @Test fun nestedSvgClipsToItsViewport() {
        val p = read("""<svg x="10" y="10" width="20" height="20" viewBox="0 0 1 1"><rect width="1" height="1"/></svg>""")
        assertEquals(1, p.all<Op.Clip>().size)
        assertTrue(p.all<Op.Concat>().any { it.m.a == 20f })
    }

    // ---- Text ----

    @Test fun textAnchorsAndRuns() {
        val p = read("""<text x="50" y="20" text-anchor="middle" font-family="Georgia, serif" font-weight="bold" font-size="12">  Hello   world </text>
            <text x="10" y="40" font-family="monospace">ab<tspan fill="red" font-style="italic">cd</tspan><tspan x="10" dy="10">ef</tspan></text>
            <text x="0" y="0" dominant-baseline="central" font-size="10">c</text>""")
        val t = p.all<Op.Text>()
        assertEquals("Hello world", t[0].s)
        assertEquals(0f, t[0].pan) // (placed by the player, about its middle)
        assertEquals(Font(Font.SERIF, 700, false), t[0].font)
        assertEquals(12f, t[0].size)
        assertEquals(listOf("ab", "cd", "ef"), t.subList(1, 4).map { it.s })
        // (A run after another: after its width, as measured (monospace: 0.6 em a letter).)
        near(t[2].x, 10f + 2 * 16f * 0.6f)
        assertEquals(true, t[2].font.italic)
        assertEquals(0xFFFF0000.toInt(), (t[2].fill as Solid).argb)
        near(t[3].x, 10f); near(t[3].y, 50f)
        near(t[4].y, 3.5f)
    }

    // ---- What is not drawn ----

    @Test fun reportsWhatItSkips() {
        val p = read("""<defs><filter id="f"/><mask id="m"/><pattern id="p"/><marker id="k"/></defs>
            <rect width="1" height="1" filter="url(#f)"/><rect width="1" height="1" mask="url(#m)"/><rect width="1" height="1" fill="url(#p)"/>
            <path d="M0 0 L1 1" stroke="red" marker-end="url(#k)"/><image href="a.png"/><foreignObject/><script>alert(1)</script><animate/>
            <sodipodi:namedview xmlns:sodipodi="x"/><text><textPath href="#x">t</textPath></text>""")
        for (k in listOf("filter", "mask", "pattern", "marker", "image", "foreignObject", "script (not run)", "animation", "textPath")) assertTrue(k in p.skipped, "$k in ${p.skipped}")
        // (The filtered and masked shapes drawn without; the path filled black, as SVG fills it; the pattern's, nothing.)
        assertEquals(3, p.all<Op.Fill>().size)
    }

    // ---- Written ----

    @Test fun drawnIntoAWriter() {
        val svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 80 40"><title>A box</title>
            <defs><radialGradient id="r"><stop offset="0" stop-color="#fff"/><stop offset="1" stop-color="#000"/></radialGradient></defs>
            <rect width="80" height="40" rx="4" fill="url(#r)" stroke="#000" stroke-dasharray="2 2"/><text x="40" y="25" text-anchor="end">Hi</text></svg>"""
        val (bytes, p) = svgToRc(svg, 160f, 0xFFFFFFFF.toInt())
        assertTrue(bytes.size > 100)
        assertEquals("A box", p.title)
        assertEquals(80f, p.width)
        // (Into a writer of the caller's, at a place and size of its own.)
        val w = RemoteComposeWriter(300, 300, "host", Services)
        p.draw(w, 10f, 10f, 200f, 100f)
        assertNotNull(w.encodeToByteArray())
    }

    @Test fun limitsOnSize() {
        // (Deep groups: cut, not followed.)
        val deep = "<g>".repeat(100) + "<rect width='1' height='1'/>" + "</g>".repeat(100)
        assertEquals(0, read(deep).all<Op.Fill>().size)
    }
}

class PortableTest {
    /** The library runs on Android too: nothing of AWT, ImageIO or the JDK's XML in it. */
    @Test fun noDesktopJava() {
        val bad = java.io.File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }
            .filter { f -> f.readLines().any { it.startsWith("import java.awt") || it.startsWith("import javax.") || it.startsWith("import org.w3c") } }.toList()
        assertEquals(emptyList(), bad.map { it.name })
    }
}
