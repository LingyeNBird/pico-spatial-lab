package com.pico.greyc2

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min

/**
 * 统计"两个窗口之间的相对位姿"多久更新一次。每帧（主控 Volume 的 Update）喂一次读数：
 *  - 一次"变化" = 本帧读数和上一帧不同（位置差 > 0.01 mm 或转角 > 0.005°）。
 *  - 一段"移动" = 从第一次 > 0.2 mm / 0.05° 的变化开始，到 0.6 s 内再无变化为止（系统拖窗我们感知不到，只能这样切段）。
 *  - 每秒结算：总帧数、变化次数，其中"移动段内"和"静止时（松手后）"各多少。
 *  - 每段结束写一条总结：时长、变化次数 / 帧数、最大间隔、位移、转角、结论（逐帧 / 间歇 / 只在松手时跳变）。
 */
class PoseTrack(val name: String) {
    private var lastP: Vec3? = null
    private var lastQ: DoubleArray? = null

    // ---- current second
    private var secStart = -1.0
    private var fr = 0
    private var chMove = 0
    private var chStill = 0

    // ---- published (last full second)
    var secFrames = 0
        private set
    var secMoveChanges = 0
        private set
    var secStillChanges = 0
        private set
    var moving = false
        private set
    var lastSummary = ""
        private set
    var sessions = 0
        private set
    var current: Vec3 = Vec3.ZERO
        private set

    // ---- session
    private var sT0 = 0.0
    private var sLast = 0.0
    private var sN = 0
    private var sF0 = 0L
    private var sFL = 0L
    private var sMaxGap = 0.0
    private var sP0 = Vec3.ZERO
    private var sQ0 = doubleArrayOf(0.0, 0.0, 0.0, 1.0)
    private var sPath = 0.0

    fun reset() {
        lastP = null
        lastQ = null
        moving = false
        secStart = -1.0
    }

    /**
     * [t] seconds, [p] position of window 2's origin in window 1's frame, [q] = relative rotation (x, y, z, w).
     * [onSummary] gets one line per finished movement; [onRaw] gets every change (logcat).
     */
    fun sample(t: Double, frame: Long, p: Vec3, q: DoubleArray, onSummary: (String) -> Unit, onRaw: (String) -> Unit) {
        current = p
        if (secStart < 0) secStart = t
        fr++
        val lp = lastP
        val lq = lastQ
        lastP = p
        lastQ = q
        if (lp != null && lq != null) {
            val dp = (p - lp).len()
            val da = angleDeg(lq, q)
            if (dp > 1e-5 || da > 0.005) {
                onRaw("POSE_RAW $name t=%.3f frame=$frame pos=${p} dp=%.2fmm da=%.3f° ${if (moving) "移动中" else "静止→"}".format(t, dp * 1000, da))
                val big = dp > 2e-4 || da > 0.05
                if (!moving && big) {
                    moving = true
                    sT0 = t
                    sLast = t
                    sN = 0
                    sF0 = frame
                    sMaxGap = 0.0
                    sP0 = lp
                    sQ0 = lq
                    sPath = 0.0
                }
                if (moving) {
                    sMaxGap = max(sMaxGap, t - sLast)
                    sLast = t
                    sFL = frame
                    sN++
                    sPath += dp
                    chMove++
                } else {
                    chStill++
                }
            }
        }
        if (moving && t - sLast > 0.6) {
            moving = false
            sessions++
            val dur = sLast - sT0
            val frames = max(1L, sFL - sF0 + 1).toInt()
            val ratio = sN.toDouble() / frames
            val rate = if (dur > 1e-3) (sN - 1) / dur else 0.0
            val verdict =
                when {
                    sN <= 2 -> "只有 $sN 次跳变（像是只在松手时更新）"
                    ratio >= 0.8 -> "逐帧更新"
                    else -> "间歇更新（约 %.1f 次/s）".format(rate)
                }
            val net = (p - sP0).len()
            val rot = angleDeg(sQ0, q)
            lastSummary =
                "$name 一段移动：%.2f s，数值变化 $sN 次 / 同期约 $frames 帧（%.0f%%，≈%.1f 次/s），最大间隔 %.0f ms，净位移 %.1f cm（路程 %.1f cm），转角 %.1f° → %s"
                    .format(dur, 100 * min(1.0, ratio), rate, sMaxGap * 1000, net * 100, sPath * 100, rot, verdict)
            onSummary(lastSummary)
        }
        if (t - secStart >= 1.0) {
            secFrames = fr
            secMoveChanges = chMove
            secStillChanges = chStill
            fr = 0
            chMove = 0
            chStill = 0
            secStart = t
        }
    }

    fun line(): String =
        "$name：${if (moving) "移动中" else "静止"}｜上一秒 $secFrames 帧，变化 ${secMoveChanges + secStillChanges} 次（移动段 $secMoveChanges / 静止 $secStillChanges）"

    companion object {
        fun angleDeg(a: DoubleArray, b: DoubleArray): Double {
            val dot = abs(a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3]).coerceAtMost(1.0)
            return deg(2 * acos(dot))
        }
    }
}
