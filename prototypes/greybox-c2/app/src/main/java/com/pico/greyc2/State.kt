package com.pico.greyc2

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Panel log + logcat (`adb logcat -s GreyC2`). Newest line first. */
object GLog {
    const val TAG = "GreyC2"
    private const val MAX_LINES = 400
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    val lines = mutableStateListOf<String>()

    fun i(msg: String) = add("I", msg)

    fun ok(msg: String) = add("OK", msg)

    fun w(msg: String) = add("WARN", msg)

    fun e(msg: String, t: Throwable? = null) = add("ERR", if (t != null) "$msg :: ${t.javaClass.simpleName}: ${t.message}" else msg)

    /** logcat only (designer detail / high-rate data that would flood the panel). */
    fun cat(msg: String) {
        Log.i(TAG, msg)
    }

    /** Gameplay event: panel + logcat with a stable "EVT" prefix for grepping. */
    fun evt(msg: String) = add("EVT", msg)

    /** Window-pose statistics: panel + logcat with "POSE" prefix. */
    fun pose(msg: String) = add("POSE", msg)

    private var lastErr = ""
    private var lastErrAt = 0L
    private var suppressed = 0

    private fun add(level: String, msg: String) {
        if (level == "ERR" || level == "WARN") {
            // a guarded call failing every frame must not flood the panel
            val now = System.currentTimeMillis()
            synchronized(this) {
                if (msg == lastErr && now - lastErrAt < 3000) {
                    suppressed++
                    return
                }
                if (suppressed > 0) Log.w(TAG, "（上一条错误又重复了 $suppressed 次）")
                suppressed = 0
                lastErr = msg
                lastErrAt = now
            }
        }
        val line = "${fmt.format(Date())} [$level] $msg"
        when (level) {
            "ERR" -> Log.e(TAG, line)
            "WARN" -> Log.w(TAG, line)
            else -> Log.i(TAG, line)
        }
        Hub.ui {
            lines.add(0, line)
            while (lines.size > MAX_LINES) lines.removeAt(lines.size - 1)
        }
    }
}

/** Runs [block], logging any exception instead of crashing. */
inline fun <T> guard(what: String, block: () -> T): T? =
    try {
        block()
    } catch (t: Throwable) {
        GLog.e("$what 失败", t)
        null
    }

/** Experiment switches (panel). Written on main, read from scene ticks. */
object Exp {
    /** 天穹上画"这座岛看到的太阳"（小日轮）。这是本灰盒要对比的关键可读性设计。 */
    var discs by mutableStateOf(true)
    var debugNums by mutableStateOf(false)

    /** 天色过渡时间（秒）：0 = 瞬间。 */
    var skyFade by mutableStateOf(0.4f)
    var needles by mutableStateOf(false)
    var zDrag by mutableStateOf(false)
    var dragGain by mutableStateOf(1f)
    var flipLight by mutableStateOf(false)
    var shadows by mutableStateOf(true)
}

/** Cross-window shared state. Scene threads write @Volatile fields; Compose state is only set on main. */
object Hub {
    val main = Handler(Looper.getMainLooper())

    fun ui(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    const val PANEL = "GreyC2Panel"
    const val SUN = "GreyC2Sun"
    val ISL = arrayOf("GreyC2IslandA", "GreyC2IslandB")
    val ISL_CN = arrayOf("牛郎岛", "织女岛")

    // ---- scene roots (Volume origins); set by each Volume's build, cleared on dispose
    @Volatile var sunRoot: Entity? = null
    val islandRoot = arrayOfNulls<Entity>(2)

    // ---- per-Volume frame rates (written by each Volume's own tick)
    @Volatile var fpsSun = 0f
    val fpsIsl = floatArrayOf(0f, 0f)

    // ---- Compose state (main thread)
    var sunOpen by mutableStateOf(false)
    var islOpenA by mutableStateOf(false)
    var islOpenB by mutableStateOf(false)
    var levelNo by mutableStateOf(1)
    var levelTitle by mutableStateOf("")
    var status by mutableStateOf("正在打开窗口…")
    var islandText by mutableStateOf("")
    var layoutText by mutableStateOf("")
    var debugText by mutableStateOf("")
    var poseText by mutableStateOf("")
    var fpsText by mutableStateOf("")
    var selfTest by mutableStateOf("自检运行中…")
    var selfTestDetail by mutableStateOf("")
    var panelFps by mutableStateOf(0f)
    var won by mutableStateOf(false)

    /** Which windows the current level wants open; the panel reconciles (sun first, islands placed beside it). */
    var wantSun by mutableStateOf(true)
    var wantA by mutableStateOf(true)
    var wantB by mutableStateOf(false)

    fun islOpen(i: Int) = if (i == 0) islOpenA else islOpenB

    fun setIslOpen(i: Int, v: Boolean) = ui { if (i == 0) islOpenA = v else islOpenB = v }

    /** Navigator captured by the panel composable (main thread only). */
    var nav: SpatialNavigator? = null

    fun open(id: String) =
        ui {
            val n = nav ?: return@ui GLog.w("还不能打开窗口（面板未就绪）")
            guard("打开 $id") { n.openWindowContainer(id, id, null) }
        }

    fun close(id: String) =
        ui {
            val n = nav ?: return@ui
            guard("关闭 $id") { n.closeWindowContainer(id, id) }
        }
}
