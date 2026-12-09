package com.pico.spike.splat

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import com.pico.spatial.core.math.Vector3
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** On-screen + logcat log. Newest line first. Filter logcat with tag "SpikeSplat". */
object SpikeLog {
    const val TAG = "SpikeSplat"
    private const val MAX_LINES = 400
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val main = Handler(Looper.getMainLooper())

    val lines = mutableStateListOf<String>()

    fun i(msg: String) = add("I", msg)

    fun ok(msg: String) = add("OK", msg)

    fun w(msg: String) = add("WARN", msg)

    fun e(msg: String, t: Throwable? = null) =
        add("ERR", if (t != null) "$msg :: ${t.javaClass.simpleName}: ${t.message}" else msg)

    private fun add(level: String, msg: String) {
        val line = "${fmt.format(Date())} [$level] $msg"
        when (level) {
            "ERR" -> Log.e(TAG, line)
            "WARN" -> Log.w(TAG, line)
            else -> Log.i(TAG, line)
        }
        val append = {
            lines.add(0, line)
            while (lines.size > MAX_LINES) lines.removeAt(lines.size - 1)
        }
        if (Looper.myLooper() == Looper.getMainLooper()) append() else main.post(append)
    }
}

/** Runs [block], logging any exception instead of crashing the spike. */
inline fun <T> guard(what: String, block: () -> T): T? =
    try {
        block()
    } catch (t: Throwable) {
        SpikeLog.e("$what failed", t)
        null
    }

fun Vector3.fmt() = "(%.3f, %.3f, %.3f)".format(x, y, z)

fun Double.ms() = "%.1f ms".format(this)

/** Frame-rate estimate from SceneEvents.Update deltaTime (per scene). */
class FpsMeter(private val publish: (String) -> Unit) {
    private var acc = 0f
    private var frames = 0
    private var worst = 0f

    fun frame(dt: Float) {
        acc += dt
        frames++
        if (dt > worst) worst = dt
        if (acc >= 0.5f) {
            val fps = frames / acc
            publish("%.1f fps (avg %.1f ms, worst %.1f ms)".format(fps, acc * 1000f / frames, worst * 1000f))
            acc = 0f
            frames = 0
            worst = 0f
        }
    }
}
