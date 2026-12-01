package dev.kobento.rcinspector

import androidx.compose.remote.core.operations.Utils
import androidx.compose.remote.core.operations.utilities.AnimatedFloatExpression
import androidx.compose.remote.core.operations.layout.Component
import androidx.compose.remote.core.serialize.MapSerializer
import androidx.compose.remote.core.serialize.Serializable
import androidx.compose.remote.core.serialize.SerializeTags
import org.json.JSONArray
import org.json.JSONObject

/**
 * Writes what an operation or component serializes about itself (MapSerializer, which every
 * operation implements) as JSON. A float that names a variable (NaN-encoded) is written
 * "@<id>", with its name when the document gives it one: "@42 (scrollY)".
 */
internal class JsonSerializer(
    private val names: Map<Int, String> = emptyMap(),
    /** Child components written as references ({"component": id, "type": ...}), not whole. */
    private val shallow: Boolean = true,
) : MapSerializer {
    val json = JSONObject()

    fun float(v: Float): Any = when {
        // An expression's operator is NaN-encoded too: its name, not a variable.
        AnimatedFloatExpression.isMathOperator(v) -> AnimatedFloatExpression.toMathName(v) ?: "op"
        Utils.isVariable(v) -> {
            val id = Utils.idFromNan(v)
            names[id]?.let { "@$id ($it)" } ?: "@$id"
        }
        v.isNaN() -> "NaN"
        v.isInfinite() -> if (v > 0) "Infinity" else "-Infinity"
        else -> v.toDouble()
    }

    private fun value(v: Any?): Any = when (v) {
        null -> JSONObject.NULL
        is Component -> if (shallow) {
            JSONObject().put("component", v.componentId).put("type", v.javaClass.simpleName)
        } else {
            JsonSerializer(names, false).also { v.serialize(it) }.json
        }
        is Serializable -> JsonSerializer(names, shallow).also { v.serialize(it) }.json
        is Float -> float(v)
        is Double -> if (v.isNaN() || v.isInfinite()) v.toString() else v
        is Number, is Boolean, is String -> v
        is Enum<*> -> v.name
        is FloatArray -> JSONArray().also { a -> v.forEach { a.put(float(it)) } }
        is IntArray -> JSONArray().also { a -> v.forEach { a.put(it) } }
        is List<*> -> JSONArray().also { a -> v.forEach { a.put(value(it)) } }
        is Map<*, *> -> JSONObject().also { o -> v.forEach { (k, x) -> o.put(k.toString(), value(x)) } }
        else -> v.toString()
    }

    override fun addType(type: String): MapSerializer { json.put("type", type); return this }

    override fun addFloatExpressionSrc(key: String, value: FloatArray): MapSerializer {
        json.put(key, value(value)); return this
    }

    override fun addIntExpressionSrc(key: String, value: IntArray, mask: Int): MapSerializer {
        json.put(key, value(value)); return this
    }

    override fun addPath(key: String, path: FloatArray): MapSerializer {
        json.put(key, value(path)); return this
    }

    override fun addTags(vararg value: SerializeTags): MapSerializer {
        json.put("tags", JSONArray(value.map { it.name })); return this
    }

    override fun <T> add(key: String, value: List<T>?): MapSerializer { json.put(key, value(value)); return this }
    override fun <T> add(key: String, value: Map<String, T>?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Serializable?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: String?): MapSerializer { json.put(key, value(value)); return this }

    override fun add(key: String, a: Float, r: Float, g: Float, b: Float): MapSerializer {
        fun c(x: Float) = (x.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        json.put(key, String.format("#%02X%02X%02X%02X", c(a), c(r), c(g), c(b)))
        return this
    }

    override fun add(key: String, id: Float, value: Float): MapSerializer {
        json.put(key, JSONObject().put("id", float(id)).put("value", float(value))); return this
    }

    override fun add(key: String, value: Byte?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Short?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Int?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Long?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Float?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Double?): MapSerializer { json.put(key, value(value)); return this }
    override fun add(key: String, value: Boolean?): MapSerializer { json.put(key, value(value)); return this }
    override fun <T : Enum<T>> add(key: String, value: Enum<T>?): MapSerializer { json.put(key, value(value)); return this }
}
