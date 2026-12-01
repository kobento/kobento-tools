package dev.kobento.rcinspector

import org.json.JSONArray
import org.json.JSONObject

/** What act compares: every component's bounds, visibility and text; every named variable. */
internal class Snapshot(val nodes: Map<Int, Node>, val vars: Map<String, String>) {
    companion object {
        fun of(p: PlayerRef): Snapshot {
            val nodes = LinkedHashMap<Int, Node>()
            for (n in Flat.of(p)) nodes[n.id] = n
            val vars = LinkedHashMap<String, String>()
            val ctx = p.context
            if (ctx != null) for (v in p.namedVariables()) vars["${v.name} (${v.typeName})"] = Commands.valueOf(ctx, v).toString()
            return Snapshot(nodes, vars)
        }
    }

    /** What changed from [before] to this: components appeared, gone, moved, resized, re-texted; variables. */
    fun diff(before: Snapshot, max: Int = 60): JSONObject {
        val changed = JSONArray()
        var count = 0
        fun add(o: JSONObject) { count++; if (changed.length() < max) changed.put(o) }
        for ((id, n) in nodes) {
            val b = before.nodes[id]
            if (b == null) { add(JSONObject().put("id", id).put("type", n.type).put("change", "appeared").put("now", n.json(false))); continue }
            val o = JSONObject().put("id", id).put("type", n.type)
            var any = false
            if (b.shown != n.shown) { o.put("visible", "${b.shown} -> ${n.shown}"); any = true }
            if (b.text != n.text) { o.put("text", JSONObject().put("before", b.text ?: JSONObject.NULL).put("after", n.text ?: JSONObject.NULL)); any = true }
            if (moved(b.x, n.x) || moved(b.y, n.y)) { o.put("moved", "(${r(b.x)},${r(b.y)}) -> (${r(n.x)},${r(n.y)})"); any = true }
            if (moved(b.w, n.w) || moved(b.h, n.h)) { o.put("resized", "${r(b.w)}x${r(b.h)} -> ${r(n.w)}x${r(n.h)}"); any = true }
            if (any) add(o)
        }
        for ((id, b) in before.nodes) if (!nodes.containsKey(id)) add(JSONObject().put("id", id).put("type", b.type).put("change", "removed"))
        val varChanges = JSONArray()
        for ((k, v) in this.vars) if (before.vars[k] != v) varChanges.put(JSONObject().put("name", k).put("before", before.vars[k] ?: JSONObject.NULL).put("after", v))
        val o = JSONObject().put("components", changed).put("variables", varChanges)
        if (count > max) o.put("componentsNotListed", count - max)
        return o
    }

    private fun moved(a: Float, b: Float) = Math.abs(a - b) > 0.5f
}

/**
 * Expectations, for check and wait. Each is an object:
 *
 * - a component, by `component` (id) or `text` (contained, case-insensitive; with `type` to
 *   narrow), and what must hold: `exists` (default true), `visible`, `text_equals`,
 *   `text_contains`, `min_width`, `min_height`, `within_document` (its bounds inside the
 *   document's), `not_clipped` (a text as wide as its content: CoreText's measured width).
 * - a variable, by `variable` (its name), and `equals`, `not_equals`, `approx` (with
 *   `tolerance`, default 0.01) or `contains`.
 */
internal object Expect {
    fun evaluate(p: PlayerRef, expect: JSONArray): JSONArray {
        val nodes = Flat.of(p)
        val out = JSONArray()
        for (i in 0 until expect.length()) {
            val e = expect.getJSONObject(i)
            out.put(try { one(p, nodes, e) } catch (t: Throwable) {
                JSONObject().put("expect", e).put("pass", false).put("error", t.message ?: t.javaClass.simpleName)
            })
        }
        return out
    }

    fun allPass(results: JSONArray): Boolean = (0 until results.length()).all { results.getJSONObject(it).optBoolean("pass") }

    private fun one(p: PlayerRef, nodes: List<Node>, e: JSONObject): JSONObject {
        val res = JSONObject().put("expect", e)
        if (e.has("variable")) return variable(p, e, res)
        val matches = when {
            e.has("component") -> nodes.filter { it.id == e.getInt("component") }
            e.has("text") -> Flat.find(nodes, e.getString("text"), e.optString("type").ifEmpty { null }, null, false)
            e.has("type") -> Flat.find(nodes, null, e.getString("type"), null, false)
            else -> throw IllegalArgumentException("an expectation names a component, a text, a type or a variable")
        }
        val wantExists = e.optBoolean("exists", true)
        if (matches.isEmpty()) return res.put("pass", !wantExists).put("actual", "no such component")
        if (!wantExists) return res.put("pass", false).put("actual", "found #${matches[0].id}")
        val n = matches.firstOrNull { it.shown } ?: matches[0]
        val fails = ArrayList<String>()
        if (e.has("visible") && e.getBoolean("visible") != n.shown) fails.add("visible is ${n.shown}")
        if (e.has("text_equals") && n.text != e.getString("text_equals")) fails.add("text is ${n.text}")
        if (e.has("text_contains") && !(n.text ?: "").contains(e.getString("text_contains"))) fails.add("text is ${n.text}")
        if (e.has("min_width") && n.w < e.getDouble("min_width")) fails.add("width is ${r(n.w)}")
        if (e.has("min_height") && n.h < e.getDouble("min_height")) fails.add("height is ${r(n.h)}")
        if (e.optBoolean("within_document", false)) {
            val root = nodes.firstOrNull()
            if (root != null && (n.x < root.x - 0.5f || n.y < root.y - 0.5f || n.x + n.w > root.x + root.w + 0.5f || n.y + n.h > root.y + root.h + 0.5f)) {
                fails.add("bounds (${r(n.x)},${r(n.y)} ${r(n.w)}x${r(n.h)}) leave the document (${r(root.w)}x${r(root.h)})")
            }
        }
        if (e.optBoolean("not_clipped", false)) {
            val need = (Reflect.field(n.c, "mTextW") as? Float) ?: (Reflect.field(n.c, "mMeasuredWidth") as? Float)
            if (need != null && need > n.w + 0.5f) fails.add("text needs ${r(need)} px, has ${r(n.w)}")
        }
        res.put("pass", fails.isEmpty()).put("component", n.json())
        if (fails.isNotEmpty()) res.put("actual", fails.joinToString("; "))
        if (matches.size > 1) res.put("matches", matches.size)
        return res
    }

    private fun variable(p: PlayerRef, e: JSONObject, res: JSONObject): JSONObject {
        val ctx = p.context ?: throw IllegalStateException("no context")
        val name = e.getString("variable")
        val v = p.namedVariables().firstOrNull { it.name == name } ?: return res.put("pass", false).put("actual", "no named variable '$name'")
        val value = Commands.valueOf(ctx, v)
        res.put("actual", value)
        val s = value.toString()
        val pass = when {
            e.has("equals") -> s == e.get("equals").toString() || (value is Number && e.get("equals") is Number && (value.toDouble() == (e.get("equals") as Number).toDouble()))
            e.has("not_equals") -> s != e.get("not_equals").toString()
            e.has("approx") -> value is Number && Math.abs(value.toDouble() - e.getDouble("approx")) <= e.optDouble("tolerance", 0.01)
            e.has("contains") -> s.contains(e.getString("contains"))
            else -> throw IllegalArgumentException("a variable expectation needs equals, not_equals, approx or contains")
        }
        return res.put("pass", pass)
    }
}
