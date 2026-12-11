package com.pico.greyc1

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Panel log + logcat (`adb logcat -s GreyC1`). Newest line first. */
object GLog {
    const val TAG = "GreyC1"
    private const val MAX_LINES = 400
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    val lines = mutableStateListOf<String>()

    fun i(msg: String) = add("I", msg)

    fun ok(msg: String) = add("OK", msg)

    fun w(msg: String) = add("WARN", msg)

    fun e(msg: String, t: Throwable? = null) = add("ERR", if (t != null) "$msg :: ${t.javaClass.simpleName}: ${t.message}" else msg)

    /** logcat only (designer detail that would spoil the puzzle for a tester reading the panel). */
    fun cat(msg: String) {
        Log.i(TAG, "[DETAIL] $msg")
    }

    /** Gameplay event: also goes to logcat with a stable "EVT" prefix for grepping. */
    fun evt(msg: String) = add("EVT", msg)

    private fun add(level: String, msg: String) {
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

/** Experiment switches (panel). Read from the scene thread, written from the UI. */
object Exp {
    var snap by mutableStateOf(true)
    var seamLine by mutableStateOf(true)
    var slowmo by mutableStateOf(true)
    var dragOnAir by mutableStateOf(false)
    var pvwLowFps by mutableStateOf(false)
    var debugNums by mutableStateOf(false)
    var dragGain by mutableStateOf(1.5f)
    var flipMode by mutableStateOf(0) // 0 正常 1 上下翻转 2 左右翻转（只在画面方向不对时用）
}

/** Cross-window shared state. Scene threads write @Volatile fields; Compose state is only set on main. */
object Hub {
    val main = Handler(Looper.getMainLooper())

    fun ui(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    const val SET = "GreyC1Set"
    const val MONITOR = "GreyC1Monitor"
    const val PANEL = "GreyC1Panel"

    // ---- camera feeds: 0 = A, 1 = B, 2 = C（花絮机位，不可操作）
    val camTex = arrayOfNulls<TextureResource>(3)
    @Volatile var camMat = arrayOfNulls<UnlitMaterial>(3)
    val caps = arrayOfNulls<SceneCaptureComponent>(3) // main thread only

    /** What the monitor shows. Written by Game. */
    @Volatile var pgm = 0
    @Volatile var pvw = -1
    @Volatile var darken = false
    @Volatile var monFps = 0f
    @Volatile var setFps = 0f

    /** Monitor PVW was tapped (consumed by Game). */
    fun tapPvw() = Game.post { Game.switchToPvw("捏监视器 PVW") }

    // ---- Compose state (main thread)
    var setOpen by mutableStateOf(false)
    var monOpen by mutableStateOf(false)
    var shotNo by mutableStateOf(1)
    var shotBrief by mutableStateOf("")
    var status by mutableStateOf("片场还没打开")
    var camInfo by mutableStateOf("")
    var fpsText by mutableStateOf("")
    var selfTest by mutableStateOf("自检运行中…")
    var selfTestDetail by mutableStateOf("")
    var stamp by mutableStateOf("") // 监视器上的大字：NG / 过！/ 吻上！
    var onAirText by mutableStateOf("")
    var lookHint by mutableStateOf(false)
    var pvwText by mutableStateOf("")

    /** Capture mode/interval changes must happen on the Android main thread. */
    fun setCapture(i: Int, loop: Boolean, interval: Float) =
        main.post {
            val c = caps[i] ?: return@post
            guard("capture $i mode") {
                if (loop) {
                    c.captureIntervalSeconds = interval
                    if (c.captureMode != SceneCaptureMode.LOOP) c.captureMode = SceneCaptureMode.LOOP
                } else if (c.captureMode != SceneCaptureMode.MANUAL) c.captureMode = SceneCaptureMode.MANUAL
            }
        }
}
