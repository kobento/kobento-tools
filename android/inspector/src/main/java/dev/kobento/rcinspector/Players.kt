package dev.kobento.rcinspector

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.compose.remote.core.CoreDocument
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.operations.NamedVariable
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.player.view.RemoteComposePlayer
import java.lang.reflect.Field

/** A player on screen: where it is, and its document and context. */
internal class PlayerRef(val index: Int, val activity: Activity, val player: RemoteComposePlayer) {
    val document: CoreDocument? get() = player.document?.document

    /** The player's inner view (it draws the document) and its RemoteContext. */
    val inner: View? get() = Reflect.field(player, "mInner") as? View
    val context: RemoteContext? get() = inner?.let { Reflect.field(it, "mARContext") as? RemoteContext }

    /** The document's named variables: name -> [(id, type)] (AndroidRemoteContext.mVarNameHashMap). */
    fun namedVariables(): List<NamedVar> {
        val ctx = context ?: return emptyList()
        val map = Reflect.field(ctx, "mVarNameHashMap") as? Map<*, *> ?: return emptyList()
        val out = ArrayList<NamedVar>()
        for ((name, list) in map) {
            for (v in (list as? List<*>) ?: continue) {
                if (v == null) continue
                val id = Reflect.field(v, "mId") as? Int ?: continue
                val type = Reflect.field(v, "mType") as? Int ?: continue
                out.add(NamedVar(name.toString(), id, type))
            }
        }
        out.sortBy { it.name }
        return out
    }
}

internal data class NamedVar(val name: String, val id: Int, val type: Int) {
    val typeName: String get() = when (type) {
        NamedVariable.STRING_TYPE -> "string"
        NamedVariable.FLOAT_TYPE -> "float"
        NamedVariable.COLOR_TYPE -> "color"
        NamedVariable.IMAGE_TYPE -> "image"
        NamedVariable.INT_TYPE -> "int"
        NamedVariable.LONG_TYPE -> "long"
        6 -> "floatArray"
        7 -> "textList"
        else -> "type$type"
    }
}

internal object Players {
    /** Every RemoteComposePlayer in the started activities' windows, in tree order. */
    fun all(): List<PlayerRef> {
        val activities = synchronized(RcInspector.activities) { RcInspector.activities.keys.toList() }
        val out = ArrayList<PlayerRef>()
        for (a in activities) {
            val root = a.window?.decorView ?: continue
            collect(root) { out.add(PlayerRef(out.size, a, it)) }
        }
        return out
    }

    private fun collect(v: View, found: (RemoteComposePlayer) -> Unit) {
        if (v is RemoteComposePlayer) {
            found(v)
            return
        }
        if (v is ViewGroup) {
            for (i in 0 until v.childCount) collect(v.getChildAt(i), found)
        }
    }

    /** The player a request names (args.player, an index; the only one when omitted). */
    fun get(index: Int?): PlayerRef {
        val all = all()
        if (all.isEmpty()) throw IllegalStateException("no RemoteCompose player on screen")
        if (index == null) {
            if (all.size == 1) return all[0]
            // The largest visible one: what a screen usually is about.
            return all.filter { it.player.isShown }.maxByOrNull { it.player.width * it.player.height } ?: all[0]
        }
        return all.getOrNull(index) ?: throw IllegalArgumentException("no player $index (there are ${all.size})")
    }

    /** A component of the document by id, or null. */
    fun component(doc: CoreDocument, id: Int): Component? {
        val root = doc.rootLayoutComponent ?: return null
        return find(root, id)
    }

    private fun find(c: Component, id: Int): Component? {
        if (c.componentId == id) return c
        for (op in c.list) {
            if (op is Component) find(op, id)?.let { return it }
        }
        return null
    }
}

internal object Reflect {
    private val cache = HashMap<Pair<Class<*>, String>, Field?>()

    /** A field's value by name, searched up the class hierarchy (null when absent). */
    fun field(target: Any, name: String): Any? {
        val f = lookup(target.javaClass, name) ?: return null
        return try { f.get(target) } catch (_: Exception) { null }
    }

    fun lookup(cls: Class<*>, name: String): Field? = synchronized(cache) {
        cache.getOrPut(cls to name) {
            var c: Class<*>? = cls
            var found: Field? = null
            while (c != null && found == null) {
                found = try { c.getDeclaredField(name).also { it.isAccessible = true } } catch (_: NoSuchFieldException) { null }
                c = c.superclass
            }
            found
        }
    }
}
