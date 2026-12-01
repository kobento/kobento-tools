package dev.kobento.rcinspector

import android.graphics.Rect
import androidx.compose.remote.core.operations.layout.Component
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import org.json.JSONArray
import org.json.JSONObject

/**
 * What accessibility services (TalkBack) are given: the player's virtual nodes, as its own
 * accessibility delegate (an ExploreByTouchHelper) builds them. Each node's role, what is read
 * (text, content description, state), what can be done (actions), and where it is; the order a
 * screen reader moves through them; and problems (a clickable node with nothing to read).
 */
internal object A11y {
    fun tree(p: PlayerRef): JSONObject {
        val helper = ViewCompat.getAccessibilityDelegate(p.player) as? ExploreByTouchHelper
            ?: return JSONObject().put("available", false)
                .put("reason", "the player has no accessibility delegate (no document, or accessibility is off for it)")
        val provider = helper.getAccessibilityNodeProvider(p.player)
            ?: return JSONObject().put("available", false).put("reason", "no node provider")
        val docA11y = Reflect.field(helper, "mRemoteDocA11y")
        val roots = ArrayList<Int>()
        val m = ExploreByTouchHelper::class.java.getDeclaredMethod("getVisibleVirtualViews", List::class.java)
        m.isAccessible = true
        m.invoke(helper, roots)

        val order = JSONArray()
        val problems = JSONArray()
        val loc = IntArray(2)
        p.player.getLocationOnScreen(loc)
        // The nodes' bounds are in the player's own pixels (the document's), whatever a host's
        // scale on it. A touch target of 48 dp is 48 x density / that scale of them: 48 in a host
        // that lays the document out in dp and scales it up.
        val hostScale = run {
            val r = Rect(); val v = p.inner ?: p.player
            if (v.getGlobalVisibleRect(r) && v.width > 0) r.width().toFloat() / v.width else 1f
        }
        val minTarget = 48f * p.player.resources.displayMetrics.density / hostScale
        val seen = HashSet<Int>()

        fun node(id: Int, depth: Int): JSONObject? {
            if (!seen.add(id) || depth > 40) return null
            val info = provider.createAccessibilityNodeInfo(id) ?: return null
            val o = JSONObject().put("id", id)
            val role = role(info)
            o.put("role", role)
            info.text?.let { o.put("text", it.toString()) }
            info.contentDescription?.let { if (it.isNotEmpty()) o.put("contentDescription", it.toString()) }
            info.stateDescription?.let { o.put("state", it.toString()) }
            info.roleDescription?.let { o.put("roleDescription", it.toString()) }
            info.hintText?.let { o.put("hint", it.toString()) }
            if (info.isHeading) o.put("heading", true)
            if (info.isCheckable) o.put("checked", info.isChecked)
            if (info.isSelected) o.put("selected", true)
            if (!info.isEnabled) o.put("enabled", false)
            val actions = info.actionList.mapNotNull { a -> actionName(a.id, a.label) }
            if (actions.isNotEmpty()) o.put("actions", JSONArray(actions))
            info.collectionInfo?.let { o.put("collection", "${it.rowCount} rows x ${it.columnCount} columns") }
            info.collectionItemInfo?.let { o.put("item", "row ${it.rowIndex}, column ${it.columnIndex}") }
            val b = Rect()
            info.getBoundsInScreen(b)
            // In the document's pixels, as the other commands give bounds.
            o.put("x", r((b.left - loc[0]).toFloat())).put("y", r((b.top - loc[1]).toFloat()))
                .put("w", r(b.width().toFloat())).put("h", r(b.height().toFloat()))

            // What a screen reader says for it, when it stops on it.
            val spoken = listOfNotNull(
                info.contentDescription?.toString()?.ifEmpty { null } ?: info.text?.toString()?.ifEmpty { null },
                info.stateDescription?.toString(),
                if (info.isCheckable) (if (info.isChecked) "checked" else "not checked") else null,
                // Generic roles are not announced (TalkBack says nothing for a plain View).
                role.takeIf { it.lowercase() !in setOf("text", "view", "group", "viewgroup", "framelayout", "linearlayout") },
            ).filter { it.isNotEmpty() }
            val stops = info.isScreenReaderFocusable || info.isFocusable || info.isClickable ||
                !info.text.isNullOrEmpty() || !info.contentDescription.isNullOrEmpty()
            if (stops && id != ExploreByTouchHelper.HOST_ID) {
                order.put(JSONObject().put("id", id).put("says", spoken.joinToString(", ")))
            }
            if ((info.isClickable || info.isLongClickable) && info.text.isNullOrEmpty() && info.contentDescription.isNullOrEmpty()) {
                problems.put(JSONObject().put("id", id).put("problem", "clickable, but nothing to read: a screen reader says only \"$role\""))
            }
            if (b.width() <= 0 || b.height() <= 0) {
                problems.put(JSONObject().put("id", id).put("problem", "no size on screen"))
            } else if (info.isClickable && (b.width() < minTarget - 0.5f || b.height() < minTarget - 0.5f)) {
                problems.put(JSONObject().put("id", id).put("problem",
                    "touch target ${b.width()}x${b.height()}, under 48 dp (${r(minTarget)} of the document's pixels)"))
            }

            // Children: as the player builds them (a merged node reads its children itself).
            val component = docA11y?.let { call(it, "findComponentById", id) } as? Component
            val merged = component != null && docA11y?.let { call(it, "mergeMode", component) }?.toString() == "MERGE"
            if (merged) o.put("merged", true)
            if (component != null && !merged) {
                @Suppress("UNCHECKED_CAST")
                val kids = call(docA11y!!, "semanticallyRelevantChildComponents", component, false) as? List<Int>
                if (!kids.isNullOrEmpty()) {
                    val a = JSONArray()
                    for (k in kids) node(k, depth + 1)?.let { a.put(it) }
                    if (a.length() > 0) o.put("children", a)
                }
            }
            return o
        }

        val nodes = JSONArray()
        for (id in roots) node(id, 0)?.let { nodes.put(it) }
        return JSONObject().put("available", true).put("nodes", nodes).put("readingOrder", order).put("problems", problems)
    }

    private fun role(info: AccessibilityNodeInfoCompat): String {
        val cls = info.className?.toString() ?: ""
        return when {
            info.isHeading -> "heading"
            cls.endsWith("Button") || (info.isClickable && cls.endsWith("View") && info.isCheckable.not() && cls.isEmpty()) -> "button"
            cls.endsWith("CheckBox") -> "checkbox"
            cls.endsWith("Switch") -> "switch"
            cls.endsWith("RadioButton") -> "radio button"
            cls.endsWith("SeekBar") || cls.endsWith("ProgressBar") -> "slider"
            cls.endsWith("ImageView") || cls.endsWith("Image") -> "image"
            cls.endsWith("EditText") -> "text field"
            cls.endsWith("ListView") || cls.endsWith("ScrollView") -> "list"
            cls.endsWith("TextView") -> "text"
            info.isClickable -> "button"
            cls.isNotEmpty() -> cls.substringAfterLast('.')
            else -> "view"
        }
    }

    private fun actionName(id: Int, label: CharSequence?): String? = when (id) {
        android.R.id.accessibilityActionShowOnScreen -> null
        AccessibilityNodeInfoCompat.ACTION_ACCESSIBILITY_FOCUS, AccessibilityNodeInfoCompat.ACTION_CLEAR_ACCESSIBILITY_FOCUS,
        AccessibilityNodeInfoCompat.ACTION_FOCUS, AccessibilityNodeInfoCompat.ACTION_CLEAR_FOCUS,
        AccessibilityNodeInfoCompat.ACTION_SELECT, AccessibilityNodeInfoCompat.ACTION_CLEAR_SELECTION -> null
        AccessibilityNodeInfoCompat.ACTION_CLICK -> label?.let { "click ($it)" } ?: "click"
        AccessibilityNodeInfoCompat.ACTION_LONG_CLICK -> label?.let { "long click ($it)" } ?: "long click"
        AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD -> "scroll forward"
        AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD -> "scroll backward"
        android.R.id.accessibilityActionSetProgress -> "set progress"
        AccessibilityNodeInfoCompat.ACTION_EXPAND -> "expand"
        AccessibilityNodeInfoCompat.ACTION_COLLAPSE -> "collapse"
        AccessibilityNodeInfoCompat.ACTION_SET_TEXT -> "set text"
        else -> label?.toString()
    }

    private fun call(target: Any, name: String, vararg args: Any): Any? {
        val m = target.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.size == args.size } ?: return null
        return try { m.invoke(target, *args) } catch (_: Exception) { null }
    }
}
