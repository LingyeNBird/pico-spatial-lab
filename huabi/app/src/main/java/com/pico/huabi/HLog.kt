package com.pico.huabi

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** On-screen (log window) + logcat log. Newest line first. logcat: `adb logcat -s Huabi`. */
object HLog {
    const val TAG = "Huabi"
    private const val MAX_LINES = 300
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

/** Runs [block], logging any exception instead of crashing. */
inline fun <T> guard(what: String, block: () -> T): T? =
    try {
        block()
    } catch (t: Throwable) {
        HLog.e("$what 失败", t)
        null
    }
