package dev.kobento.svg

/**
 * A small XML reader, enough for SVG: elements, attributes, text, CDATA; comments, processing
 * instructions and the DOCTYPE skipped. Nothing is fetched and no entity is expanded but XML's five
 * and numeric references (an internal DTD's entities are not read: their references stay as they
 * are written). The same on the JVM and on Android (whose DOM parsers differ in what they accept).
 */
class XmlElement(val name: String, val attrs: Map<String, String>, val parent: XmlElement?) {
    val children = ArrayList<Any>() // (XmlElement or String)
    /** The name without its prefix ("svg:path" is "path"). */
    val local: String get() = name.substringAfter(':')
    val elements: List<XmlElement> get() = children.filterIsInstance<XmlElement>()
    /** The text inside, all of it (its children's too). */
    val text: String get() = buildString { fun walk(e: XmlElement) { for (c in e.children) if (c is String) append(c) else walk(c as XmlElement) }; walk(this@XmlElement) }
    operator fun get(attr: String): String? = attrs[attr]
}

class XmlException(message: String) : Exception(message)

object Xml {
    /** [text] read; its root element. Throws [XmlException] when it is not well formed, or deeper than [maxDepth], or holds more than [maxElements]. */
    fun parse(text: String, maxElements: Int = 100_000, maxDepth: Int = 256): XmlElement {
        var i = 0
        val n = text.length
        var root: XmlElement? = null
        var cur: XmlElement? = null
        var depth = 0
        var count = 0
        fun fail(what: String): Nothing {
            val line = text.substring(0, minOf(i, n)).count { it == '\n' } + 1
            throw XmlException("line $line: $what")
        }
        fun startsAt(s: String) = text.startsWith(s, i)
        fun skipTo(end: String) { val k = text.indexOf(end, i); if (k < 0) fail("“$end” missing"); i = k + end.length }
        fun isNameChar(c: Char) = c.isLetterOrDigit() || c == '_' || c == ':' || c == '-' || c == '.'
        fun name(): String {
            val s = i
            while (i < n && isNameChar(text[i])) i++
            if (s == i) fail("a name expected")
            return text.substring(s, i)
        }
        fun spaces() { while (i < n && text[i].isWhitespace()) i++ }

        while (i < n) {
            val c = text[i]
            if (c != '<') {
                val k = text.indexOf('<', i).let { if (it < 0) n else it }
                val s = text.substring(i, k)
                if (cur != null) cur.children.add(unescape(s)) else if (s.isNotBlank()) fail("text outside the root")
                i = k
                continue
            }
            when {
                startsAt("<!--") -> { i += 4; skipTo("-->") }
                startsAt("<![CDATA[") -> {
                    i += 9
                    val k = text.indexOf("]]>", i); if (k < 0) fail("CDATA not closed")
                    cur?.children?.add(text.substring(i, k))
                    i = k + 3
                }
                startsAt("<?") -> { i += 2; skipTo("?>") }
                startsAt("<!") -> {
                    // (A DOCTYPE, its internal subset in brackets skipped whole.)
                    i += 2
                    var bracket = 0
                    while (i < n) {
                        val d = text[i++]
                        if (d == '[') bracket++ else if (d == ']') bracket-- else if (d == '>' && bracket <= 0) break
                    }
                }
                startsAt("</") -> {
                    i += 2
                    val nm = name()
                    spaces()
                    if (i >= n || text[i] != '>') fail("“>” expected")
                    i++
                    if (cur == null || cur.name != nm) fail("</$nm> does not close <${cur?.name}>")
                    cur = cur.parent
                    depth--
                }
                else -> {
                    i++
                    val nm = name()
                    val attrs = LinkedHashMap<String, String>()
                    while (true) {
                        spaces()
                        if (i >= n) fail("<$nm> not closed")
                        if (text[i] == '>' || startsAt("/>")) break
                        val an = name()
                        spaces()
                        if (i >= n || text[i] != '=') fail("“=” expected after $an")
                        i++
                        spaces()
                        if (i >= n || (text[i] != '"' && text[i] != '\'')) fail("a quoted value expected for $an")
                        val q = text[i++]
                        val k = text.indexOf(q, i); if (k < 0) fail("value of $an not closed")
                        attrs[an] = unescape(text.substring(i, k))
                        i = k + 1
                    }
                    if (++count > maxElements) fail("more than $maxElements elements")
                    val e = XmlElement(nm, attrs, cur)
                    if (cur == null) { if (root != null) fail("a second root"); root = e } else cur.children.add(e)
                    if (startsAt("/>")) { i += 2 } else {
                        i++
                        cur = e
                        if (++depth > maxDepth) fail("deeper than $maxDepth")
                    }
                }
            }
        }
        if (cur != null) fail("<${cur.name}> not closed")
        return root ?: throw XmlException("no element")
    }

    /** XML's five entities and numeric references; any other left as written. */
    fun unescape(s: String): String {
        if ('&' !in s) return s
        val b = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                val k = s.indexOf(';', i)
                if (k > i && k - i <= 12) {
                    val ent = s.substring(i + 1, k)
                    val r = when {
                        ent == "lt" -> "<"; ent == "gt" -> ">"; ent == "amp" -> "&"; ent == "quot" -> "\""; ent == "apos" -> "'"
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { cp(it) }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { cp(it) }
                        else -> null
                    }
                    if (r != null) { b.append(r); i = k + 1; continue }
                }
            }
            b.append(c)
            i++
        }
        return b.toString()
    }

    private fun cp(v: Int): String? = if (v in 1..0x10FFFF && v !in 0xD800..0xDFFF) String(Character.toChars(v)) else null
}
