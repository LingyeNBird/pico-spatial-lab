package com.pico.probe

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlin.math.sqrt

/** Shared probe state. Entity work happens on the scene update threads; UI text is posted to main. */
object Probe {
    private val main = Handler(Looper.getMainLooper())

    // ---- UI state (main thread)
    var posText by mutableStateOf("还没有数据：先打开 Volume A 和 B")
    var hmdText by mutableStateOf("头部追踪：未启动")
    var capText by mutableStateOf("场景相机：Stage 未打开")
    var volAOpen by mutableStateOf(false)
    var volBOpen by mutableStateOf(false)
    var stageOpen by mutableStateOf(false)

    // ---- scene handles (set from build callbacks)
    @Volatile var volA: Entity? = null
    @Volatile var volB: Entity? = null
    @Volatile var panelEntity: Entity? = null
    @Volatile var stageAnchor: Entity? = null

    /** Light / camera "look" convention: false = entity looks along -Z, true = along +Z. */
    @Volatile var flipLook = false

    /** Where the sun sits: 0 = at your eyes, 1 = 35 cm below your eyes (chest), 2 = auto orbit (ignores head). */
    var sunMode by mutableStateOf(1)

    /** Set from the panel; Volume B adds a monitor plane showing the Stage camera feed. */
    @Volatile var wantMonitorInB = false

    fun ui(block: () -> Unit) = main.post(block)

    // ------------------------------------------------------------------ container positions
    private var lastBA: Vector3? = null
    private var sampleT = 0f

    /** Called from Volume A's and the Stage's update loops. */
    fun sample(dt: Float) {
        sampleT -= dt
        if (sampleT > 0f) return
        sampleT = 0.5f
        val a = volA
        val b = volB
        val p = panelEntity
        val st = stageAnchor
        val out = StringBuilder()
        if (a != null) {
            guard("A→null") { out.append("A 在全局(null)：${a.convertPositionTo(Vector3.ZERO, null).fmt()}\n") }
            if (b != null) {
                guard("B→A") {
                    val ba = b.convertPositionTo(Vector3.ZERO, a)
                    out.append("B 相对 A：${ba.fmt()}  距离 %.2f m\n".format(len(ba)))
                    val prev = lastBA
                    if (prev == null || len(sub(ba, prev)) > 0.02f) {
                        PLog.i("B 相对 A 变为 ${ba.fmt()}（距离 %.2f m）".format(len(ba)))
                        lastBA = ba
                    }
                }
                guard("B rot→A") { out.append("B 相对 A 的朝向：${b.convertRotationTo(Quat.identity(), a).toEulerAngles()}\n") }
            }
            if (p != null) guard("panel→A") { out.append("面板 相对 A：${p.convertPositionTo(Vector3.ZERO, a).fmt()}\n") }
            if (st != null) guard("A→Stage") { out.append("A 相对 Stage：${a.convertPositionTo(Vector3.ZERO, st).fmt()}\n") }
        } else if (b != null && st != null) {
            guard("B→Stage") { out.append("B 相对 Stage：${b.convertPositionTo(Vector3.ZERO, st).fmt()}\n") }
        }
        if (p != null && st != null) guard("panel→Stage") { out.append("面板 相对 Stage：${p.convertPositionTo(Vector3.ZERO, st).fmt()}\n") }
        val text = out.toString().ifEmpty { "没有可比较的两个容器（打开 Volume A 和 B，或 Stage）" }
        ui { posText = text }
    }

    // ------------------------------------------------------------------ head tracking
    @Volatile var hmd: HMDTrackingProvider? = null

    fun startHmd(where: String) {
        guard("HMD start（$where）") {
            val h = hmd ?: HMDTrackingProvider().also { hmd = it }
            val r = h.start()
            PLog.i("HMD start（$where）→ $r；state=${h.state}；support=${h.supportState}")
            ui { hmdText = "头部追踪（$where）：start=$r state=${h.state} support=${h.supportState}" }
        }
    }

    fun stopHmd() {
        guard("HMD stop") { hmd?.stop() }
        hmd = null
    }

    /** Latest head position in global (null) space, or null if none yet. */
    fun headGlobal(): Vector3? {
        val h = hmd ?: return null
        return guard("HMD data") { h.latestData?.hmdPose?.position }
    }

    // ------------------------------------------------------------------ math
    fun len(v: Vector3) = sqrt(v.x * v.x + v.y * v.y + v.z * v.z)

    fun sub(a: Vector3, b: Vector3) = Vector3(a.x - b.x, a.y - b.y, a.z - b.z)

    /** Rotation that turns the entity's look axis (-Z, or +Z if flipped) toward [dir]. */
    fun lookRot(dir: Vector3): Quat {
        val l = len(dir)
        if (l < 1e-5f) return Quat.identity()
        val bx = dir.x / l
        val by = dir.y / l
        val bz = dir.z / l
        val az = if (flipLook) 1f else -1f // a = (0, 0, az)
        // shortest arc: q = (a × b, 1 + a·b)
        val cx = -az * by
        val cy = az * bx
        val cz = 0f
        val w = 1f + az * bz
        if (w < 1e-4f) return Quat(0f, 1f, 0f, 0f) // opposite: 180° about Y
        val n = sqrt(cx * cx + cy * cy + cz * cz + w * w)
        return Quat(cx / n, cy / n, cz / n, w / n)
    }
}
