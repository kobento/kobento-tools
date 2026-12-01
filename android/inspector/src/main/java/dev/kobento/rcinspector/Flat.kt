package dev.kobento.rcinspector

import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.operations.layout.LayoutComponentContent
import androidx.compose.remote.core.operations.layout.managers.CoreText
import org.json.JSONArray
import org.json.JSONObject

/** One component as the commands that search, label and compare see it. */
internal class Node(
    val c: Component,
    val id: Int,
    val type: String,
    val x: Float, val y: Float, val w: Float, val h: Float,
    val visible: Boolean,
    val text: String?,
    val depth: Int,
    val parent: Node?,
) {
    /** Visible all the way up: a visible child of a gone parent is not on screen. */
    val shown: Boolean get() = visible && (parent?.shown ?: true)

    fun contains(px: Float, py: Float) = px >= x && px < x + w && py >= y && py < y + h

    /** Root > ... > this, as types and ids: where a component sits, in one line. */
    val path: String get() {
        val parts = ArrayList<String>()
        var n: Node? = this
        while (n != null) { parts.add("${n.type}#${n.id}"); n = n.parent }
        return parts.reversed().joinToString(" > ")
    }

    fun json(withPath: Boolean = true): JSONObject {
        val o = JSONObject().put("id", id).put("type", type)
            .put("x", r(x)).put("y", r(y)).put("w", r(w)).put("h", r(h))
        if (!shown) o.put("visibility", if (visible) "hidden by a parent" else "gone or invisible")
        text?.let { o.put("text", it) }
        if (withPath) o.put("path", path)
        return o
    }
}

internal fun r(f: Float): Any = if (f.isNaN() || f.isInfinite()) f.toString() else Math.round(f * 100) / 100.0

internal object Flat {
    /** Every component of the document, in tree order, with bounds in the document's pixels. */
    fun of(p: PlayerRef): List<Node> {
        val doc = p.document ?: return emptyList()
        val ctx = p.context ?: return emptyList()
        val root = doc.rootLayoutComponent ?: return emptyList()
        val out = ArrayList<Node>()
        walk(root, ctx, 0, null, out)
        return out
    }

    private fun walk(c: Component, ctx: RemoteContext, depth: Int, parent: Node?, out: MutableList<Node>) {
        val loc = FloatArray(2)
        try { c.getLocationInWindow(ctx, loc) } catch (_: Exception) {}
        val text = if (c is CoreText) Reflect.field(c, "mCachedString") as? String else null
        val n = Node(c, c.componentId, c.javaClass.simpleName, loc[0], loc[1], c.width, c.height,
            !c.isGone && !c.isInvisible, text, depth, parent)
        out.add(n)
        for (op in c.list) {
            if (op is LayoutComponentContent) {
                for (k in op.list) if (k is Component) walk(k, ctx, depth + 1, n, out)
            } else if (op is Component) {
                walk(op, ctx, depth + 1, n, out)
            }
        }
    }

    /** The components under a point, outermost first (the last is the one a tap reaches first). */
    fun at(nodes: List<Node>, x: Float, y: Float): List<Node> =
        nodes.filter { it.shown && it.w > 0 && it.h > 0 && it.contains(x, y) }

    /** Components matching all the given criteria (text: contains, case-insensitive). */
    fun find(nodes: List<Node>, text: String?, type: String?, id: Int?, visibleOnly: Boolean): List<Node> =
        nodes.filter { n ->
            (id == null || n.id == id) &&
                (type == null || n.type.contains(type, ignoreCase = true)) &&
                (text == null || (n.text?.contains(text, ignoreCase = true) ?: false)) &&
                (!visibleOnly || n.shown)
        }

    fun list(nodes: List<Node>, max: Int): JSONArray {
        val a = JSONArray()
        for (n in nodes.take(max)) a.put(n.json())
        return a
    }
}
