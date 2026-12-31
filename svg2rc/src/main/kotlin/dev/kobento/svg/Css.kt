package dev.kobento.svg

import kotlin.math.roundToInt

/** CSS colours as SVG writes them, and the simple style sheets of a `<style>` element. */
object Css {
    /** A colour as written: #rgb, #rgba, #rrggbb, #rrggbbaa, rgb()/rgba() (numbers or %), hsl()/hsla(), a name, transparent; ARGB, or null when not one. */
    fun color(s: String): Int? {
        val t = s.trim().lowercase()
        if (t.isEmpty()) return null
        if (t.startsWith("#")) {
            val h = t.substring(1)
            if (!h.all { it in '0'..'9' || it in 'a'..'f' }) return null
            fun d(k: Int) = h[k].digitToInt(16) * 17
            return when (h.length) {
                3 -> argb(255, d(0), d(1), d(2))
                4 -> argb(d(3), d(0), d(1), d(2))
                6 -> (0xFF000000.toInt()) or h.toInt(16)
                8 -> argb(h.substring(6, 8).toInt(16), h.substring(0, 2).toInt(16), h.substring(2, 4).toInt(16), h.substring(4, 6).toInt(16))
                else -> null
            }
        }
        val fn = Regex("""(rgba?|hsla?)\(([^)]*)\)""").matchEntire(t)
        if (fn != null) {
            val parts = fn.groupValues[2].split(',', ' ', '/').map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size < 3) return null
            fun alpha(p: String?) = p?.let { if (it.endsWith("%")) (it.dropLast(1).toFloatOrNull() ?: 100f) / 100f else it.toFloatOrNull() ?: 1f } ?: 1f
            val a = (alpha(parts.getOrNull(3)).coerceIn(0f, 1f) * 255).roundToInt()
            if (fn.groupValues[1].startsWith("rgb")) {
                fun ch(p: String) = (if (p.endsWith("%")) (p.dropLast(1).toFloatOrNull() ?: 0f) * 2.55f else p.toFloatOrNull() ?: 0f).roundToInt().coerceIn(0, 255)
                return argb(a, ch(parts[0]), ch(parts[1]), ch(parts[2]))
            }
            val hue = (parts[0].removeSuffix("deg").toFloatOrNull() ?: 0f).let { ((it % 360) + 360) % 360 } / 360f
            val sat = (parts[1].removeSuffix("%").toFloatOrNull() ?: 0f) / 100f
            val lig = (parts[2].removeSuffix("%").toFloatOrNull() ?: 0f) / 100f
            val q = if (lig < 0.5f) lig * (1 + sat) else lig + sat - lig * sat
            val p = 2 * lig - q
            fun hk(t0: Float): Int {
                var tt = t0; if (tt < 0) tt += 1f; if (tt > 1) tt -= 1f
                val v = when { tt < 1f / 6 -> p + (q - p) * 6 * tt; tt < 0.5f -> q; tt < 2f / 3 -> p + (q - p) * (2f / 3 - tt) * 6; else -> p }
                return (v * 255).roundToInt().coerceIn(0, 255)
            }
            return argb(a, hk(hue + 1f / 3), hk(hue), hk(hue - 1f / 3))
        }
        if (t == "transparent") return 0
        return NAMED[t]?.let { (0xFF000000.toInt()) or it }
    }

    fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    /** [c] with its alpha times [k]. */
    fun fade(c: Int, k: Float): Int {
        if (k >= 1f) return c
        val a = ((c ushr 24) * k.coerceIn(0f, 1f)).roundToInt()
        return (a shl 24) or (c and 0xFFFFFF)
    }

    /** A style attribute's declarations ("fill: red; stroke: blue"), in order. */
    fun declarations(s: String): List<Pair<String, String>> = s.split(';').mapNotNull { d ->
        val k = d.substringBefore(':').trim().lowercase()
        val v = d.substringAfter(':', "").trim().removeSuffix("!important").trim()
        if (k.isEmpty() || v.isEmpty()) null else k to v
    }

    /** A rule of a style sheet: its selector (simple: `*`, `tag`, `.class`, `#id`, `tag.class`, …, no combinators), its specificity, its order. */
    class Rule(val tag: String?, val id: String?, val classes: List<String>, val decls: List<Pair<String, String>>, val order: Int) {
        val specificity = (if (id != null) 100 else 0) + classes.size * 10 + (if (tag != null) 1 else 0)
        fun matches(e: XmlElement): Boolean {
            if (tag != null && tag != e.local) return false
            if (id != null && id != e["id"]) return false
            if (classes.isNotEmpty()) {
                val own = (e["class"] ?: return false).split(' ', '\t', '\n').filter { it.isNotEmpty() }
                if (!classes.all { it in own }) return false
            }
            return true
        }
    }

    /** A style sheet's rules it can apply; and the selectors it cannot (combinators, pseudo-classes, at-rules), for the report. */
    class Sheet(val rules: List<Rule>, val unread: List<String>)

    fun sheet(text: String, start: Int = 0): Sheet {
        val rules = ArrayList<Rule>()
        val unread = ArrayList<String>()
        val src = text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), "")
        var i = 0
        var order = start
        while (i < src.length) {
            val open = src.indexOf('{', i)
            if (open < 0) break
            val sel = src.substring(i, open).trim()
            // (An at-rule's block, nested or not: skipped whole.)
            var depth = 1
            var k = open + 1
            while (k < src.length && depth > 0) { if (src[k] == '{') depth++ else if (src[k] == '}') depth--; k++ }
            val body = src.substring(open + 1, (k - 1).coerceAtLeast(open + 1))
            i = k
            if (sel.startsWith("@")) { unread.add(sel.substringBefore(' ')); continue }
            val decls = declarations(body)
            for (one in sel.split(',').map { it.trim() }.filter { it.isNotEmpty() }) {
                val m = Regex("""^(\*|[A-Za-z][\w-]*)?((?:[.#][\w-]+)*)$""").matchEntire(one)
                if (m == null) { unread.add(one); continue }
                val tag = m.groupValues[1].takeIf { it.isNotEmpty() && it != "*" }
                val parts = Regex("""[.#][\w-]+""").findAll(m.groupValues[2]).map { it.value }.toList()
                rules.add(Rule(tag, parts.firstOrNull { it.startsWith("#") }?.drop(1), parts.filter { it.startsWith(".") }.map { it.drop(1) }, decls, order++))
            }
        }
        return Sheet(rules, unread)
    }

    private val NAMED: Map<String, Int> = mapOf(
        "aliceblue" to 0xF0F8FF, "antiquewhite" to 0xFAEBD7, "aqua" to 0x00FFFF, "aquamarine" to 0x7FFFD4, "azure" to 0xF0FFFF, "beige" to 0xF5F5DC,
        "bisque" to 0xFFE4C4, "black" to 0x000000, "blanchedalmond" to 0xFFEBCD, "blue" to 0x0000FF, "blueviolet" to 0x8A2BE2, "brown" to 0xA52A2A,
        "burlywood" to 0xDEB887, "cadetblue" to 0x5F9EA0, "chartreuse" to 0x7FFF00, "chocolate" to 0xD2691E, "coral" to 0xFF7F50, "cornflowerblue" to 0x6495ED,
        "cornsilk" to 0xFFF8DC, "crimson" to 0xDC143C, "cyan" to 0x00FFFF, "darkblue" to 0x00008B, "darkcyan" to 0x008B8B, "darkgoldenrod" to 0xB8860B,
        "darkgray" to 0xA9A9A9, "darkgreen" to 0x006400, "darkgrey" to 0xA9A9A9, "darkkhaki" to 0xBDB76B, "darkmagenta" to 0x8B008B, "darkolivegreen" to 0x556B2F,
        "darkorange" to 0xFF8C00, "darkorchid" to 0x9932CC, "darkred" to 0x8B0000, "darksalmon" to 0xE9967A, "darkseagreen" to 0x8FBC8F, "darkslateblue" to 0x483D8B,
        "darkslategray" to 0x2F4F4F, "darkslategrey" to 0x2F4F4F, "darkturquoise" to 0x00CED1, "darkviolet" to 0x9400D3, "deeppink" to 0xFF1493,
        "deepskyblue" to 0x00BFFF, "dimgray" to 0x696969, "dimgrey" to 0x696969, "dodgerblue" to 0x1E90FF, "firebrick" to 0xB22222, "floralwhite" to 0xFFFAF0,
        "forestgreen" to 0x228B22, "fuchsia" to 0xFF00FF, "gainsboro" to 0xDCDCDC, "ghostwhite" to 0xF8F8FF, "gold" to 0xFFD700, "goldenrod" to 0xDAA520,
        "gray" to 0x808080, "green" to 0x008000, "greenyellow" to 0xADFF2F, "grey" to 0x808080, "honeydew" to 0xF0FFF0, "hotpink" to 0xFF69B4,
        "indianred" to 0xCD5C5C, "indigo" to 0x4B0082, "ivory" to 0xFFFFF0, "khaki" to 0xF0E68C, "lavender" to 0xE6E6FA, "lavenderblush" to 0xFFF0F5,
        "lawngreen" to 0x7CFC00, "lemonchiffon" to 0xFFFACD, "lightblue" to 0xADD8E6, "lightcoral" to 0xF08080, "lightcyan" to 0xE0FFFF,
        "lightgoldenrodyellow" to 0xFAFAD2, "lightgray" to 0xD3D3D3, "lightgreen" to 0x90EE90, "lightgrey" to 0xD3D3D3, "lightpink" to 0xFFB6C1,
        "lightsalmon" to 0xFFA07A, "lightseagreen" to 0x20B2AA, "lightskyblue" to 0x87CEFA, "lightslategray" to 0x778899, "lightslategrey" to 0x778899,
        "lightsteelblue" to 0xB0C4DE, "lightyellow" to 0xFFFFE0, "lime" to 0x00FF00, "limegreen" to 0x32CD32, "linen" to 0xFAF0E6, "magenta" to 0xFF00FF,
        "maroon" to 0x800000, "mediumaquamarine" to 0x66CDAA, "mediumblue" to 0x0000CD, "mediumorchid" to 0xBA55D3, "mediumpurple" to 0x9370DB,
        "mediumseagreen" to 0x3CB371, "mediumslateblue" to 0x7B68EE, "mediumspringgreen" to 0x00FA9A, "mediumturquoise" to 0x48D1CC,
        "mediumvioletred" to 0xC71585, "midnightblue" to 0x191970, "mintcream" to 0xF5FFFA, "mistyrose" to 0xFFE4E1, "moccasin" to 0xFFE4B5,
        "navajowhite" to 0xFFDEAD, "navy" to 0x000080, "oldlace" to 0xFDF5E6, "olive" to 0x808000, "olivedrab" to 0x6B8E23, "orange" to 0xFFA500,
        "orangered" to 0xFF4500, "orchid" to 0xDA70D6, "palegoldenrod" to 0xEEE8AA, "palegreen" to 0x98FB98, "paleturquoise" to 0xAFEEEE,
        "palevioletred" to 0xDB7093, "papayawhip" to 0xFFEFD5, "peachpuff" to 0xFFDAB9, "peru" to 0xCD853F, "pink" to 0xFFC0CB, "plum" to 0xDDA0DD,
        "powderblue" to 0xB0E0E6, "purple" to 0x800080, "rebeccapurple" to 0x663399, "red" to 0xFF0000, "rosybrown" to 0xBC8F8F, "royalblue" to 0x4169E1,
        "saddlebrown" to 0x8B4513, "salmon" to 0xFA8072, "sandybrown" to 0xF4A460, "seagreen" to 0x2E8B57, "seashell" to 0xFFF5EE, "sienna" to 0xA0522D,
        "silver" to 0xC0C0C0, "skyblue" to 0x87CEEB, "slateblue" to 0x6A5ACD, "slategray" to 0x708090, "slategrey" to 0x708090, "snow" to 0xFFFAFA,
        "springgreen" to 0x00FF7F, "steelblue" to 0x4682B4, "tan" to 0xD2B48C, "teal" to 0x008080, "thistle" to 0xD8BFD8, "tomato" to 0xFF6347,
        "turquoise" to 0x40E0D0, "violet" to 0xEE82EE, "wheat" to 0xF5DEB3, "white" to 0xFFFFFF, "whitesmoke" to 0xF5F5F5, "yellow" to 0xFFFF00,
        "yellowgreen" to 0x9ACD32,
    )
}
