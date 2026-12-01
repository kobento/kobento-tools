package dev.kobento.rcinspector

import androidx.compose.remote.core.RemoteClock
import androidx.compose.remote.core.RemoteContext
import androidx.compose.remote.core.TimeVariables
import org.json.JSONObject
import java.util.Calendar
import java.util.WeakHashMap

/**
 * Time control: the player's clock replaced by one the inspector drives, so an animated or
 * time-of-day document can be looked at, and checked, at one moment. The animation time (the
 * view's clock, from where it started), the context's clock and the document's time variables
 * (its TimeVariables, which keep their own clock) all follow it.
 *
 * - `{"action": "freeze"}` stops time where it is; with `at`, at that wall-clock time
 *   ("HH:MM[:SS]" today, "YYYY-MM-DD[THH:MM[:SS]]", or epoch milliseconds).
 * - `{"action": "step", "ms": 16}` moves frozen time forward.
 * - `{"action": "resume"}` gives the player its clock back.
 * - `{"action": "status"}`.
 *
 * Loading another document can give the player that document's clock: status says so.
 */
internal object Time {
    /** A clock that stays where it is told: wall time and nanoTime move only with step. */
    class Frozen(val original: RemoteClock, var wallMillis: Long, var nanos: Long) : RemoteClock {
        /** The document's own time variables before freezing (it has its own clock for them). */
        var originalTimeVariables: TimeVariables? = null
        override fun millis(): Long = wallMillis
        override fun nanoTime(): Long = nanos
        override fun getZoneId(): String = original.zoneId
        override fun snapshot(millis: Long?): RemoteClock.TimeSnapshot = original.snapshot(millis ?: wallMillis)
    }

    private val frozen = WeakHashMap<Any, Frozen>()

    fun run(p: PlayerRef, args: JSONObject): JSONObject {
        val inner = p.inner ?: throw IllegalStateException("no player view")
        val ctx = p.context ?: throw IllegalStateException("no context")
        val current = Reflect.field(inner, "mClock") as? RemoteClock ?: throw IllegalStateException("the player has no clock")
        var f = frozen[inner]
        if (f != null && current !== f) {
            // The player took another clock (a new document): ours no longer runs it.
            frozen.remove(inner); f = null
        }
        when (val action = args.optString("action", "status")) {
            "freeze" -> {
                val wall = if (args.has("at")) parse(args.get("at")) else (f?.wallMillis ?: current.millis())
                if (f == null) {
                    f = Frozen(current, wall, current.nanoTime())
                    f.originalTimeVariables = p.document?.mTimeVariables
                    install(inner, ctx, f)
                    p.document?.mTimeVariables = TimeVariables(f)
                    frozen[inner] = f
                } else {
                    f.wallMillis = wall
                }
            }
            "step" -> {
                val g = f ?: throw IllegalStateException("time is not frozen: freeze first")
                val ms = args.optLong("ms", 16)
                g.wallMillis += ms
                g.nanos += ms * 1_000_000L
            }
            "resume" -> {
                val g = f ?: return status(null, current).put("note", "time was not frozen")
                install(inner, ctx, g.original)
                g.originalTimeVariables?.let { p.document?.mTimeVariables = it }
                frozen.remove(inner)
                p.player.invalidate()
                return status(null, g.original)
            }
            "status" -> {}
            else -> throw IllegalArgumentException("action is freeze, step, resume or status (not '$action')")
        }
        p.player.invalidate()
        return status(f, current)
    }

    private fun install(inner: Any, ctx: RemoteContext, clock: RemoteClock) {
        Reflect.lookup(inner.javaClass, "mClock")?.set(inner, clock)
        ctx.setClock(clock)
    }

    private fun status(f: Frozen?, current: RemoteClock): JSONObject {
        val o = JSONObject().put("frozen", f != null)
        val millis = f?.wallMillis ?: current.millis()
        o.put("time", String.format("%tF %<tT", millis)).put("epochMillis", millis)
        return o
    }

    /** "HH:MM[:SS]" (today), "YYYY-MM-DD[THH:MM[:SS]]", or epoch milliseconds. */
    private fun parse(v: Any): Long {
        if (v is Number) return v.toLong()
        val s = v.toString().trim()
        Regex("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?$").find(s)?.let { m ->
            val c = Calendar.getInstance()
            c.set(Calendar.HOUR_OF_DAY, m.groupValues[1].toInt())
            c.set(Calendar.MINUTE, m.groupValues[2].toInt())
            c.set(Calendar.SECOND, m.groupValues[3].ifEmpty { "0" }.toInt())
            c.set(Calendar.MILLISECOND, 0)
            return c.timeInMillis
        }
        Regex("^(\\d{4})-(\\d{2})-(\\d{2})(?:[T ](\\d{1,2}):(\\d{2})(?::(\\d{2}))?)?$").find(s)?.let { m ->
            val c = Calendar.getInstance()
            c.set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt(),
                m.groupValues[4].ifEmpty { "0" }.toInt(), m.groupValues[5].ifEmpty { "0" }.toInt(), m.groupValues[6].ifEmpty { "0" }.toInt())
            c.set(Calendar.MILLISECOND, 0)
            return c.timeInMillis
        }
        throw IllegalArgumentException("at: \"HH:MM[:SS]\", \"YYYY-MM-DD[THH:MM[:SS]]\" or epoch milliseconds, not \"$s\"")
    }
}
