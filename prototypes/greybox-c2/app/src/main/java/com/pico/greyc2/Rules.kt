package com.pico.greyc2

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/*
 * 《方位天时》灰盒：规则（纯 Kotlin，不依赖 SDK；app 与单元测试共用）。
 *
 * 设计稿 §2.1 的空间语法：对岛 I，太阳相对岛面中心 O_I 的向量 v（岛 I 本地坐标）
 *   d = |v|，e = asin(v_y / d)（仰角），az = atan2(v_x, v_z)（方位）。
 * 评审改动：昼的下限 10° → 15°；1-2 守护累计 0.8 s 就坏、辣椒要烈 2.5 s、完成时守护必须完好；
 * 两岛等高打开；倒流后太阳留在原位；4-2 太阳窗口自己关闭，|Δy| 容差 ±0.12。
 */

data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)

    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)

    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)

    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z

    fun len() = sqrt(x * x + y * y + z * z)

    fun norm(): Vec3 {
        val l = len()
        return if (l < 1e-12) ZERO else this * (1.0 / l)
    }

    fun ok() = x.isFinite() && y.isFinite() && z.isFinite()

    fun cm() = "(%.1f, %.1f, %.1f)".format(x * 100, y * 100, z * 100)

    override fun toString() = "(%.3f, %.3f, %.3f)".format(x, y, z)

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val X = Vec3(1.0, 0.0, 0.0)
        val Y = Vec3(0.0, 1.0, 0.0)
        val Z = Vec3(0.0, 0.0, 1.0)
    }
}

fun deg(rad: Double) = rad * 180.0 / PI

fun rad(deg: Double) = deg * PI / 180.0

enum class Band(val cn: String) { NIGHT("夜"), DUSK("晨昏"), DAY("昼"), NOON("午") }

enum class Dist(val cn: String) { NEAR("近"), MID("中"), FAR("远"), OUT("够不着") }

/** All tunable numbers in one place (thresholds are the reviewed values). */
data class Th(
    val eNight: Double = -6.0,
    val eDay: Double = 15.0, // 评审：10° → 15°
    val eNoon: Double = 40.0,
    val eHyst: Double = 2.0, // 2° 滞回（上行要越过阈值 +1°，下行要低于阈值 −1°）
    val dNear: Double = 0.42,
    val dMid: Double = 0.75,
    val dFar: Double = 1.10,
    val dHyst: Double = 0.02,
)

object C {
    val TH = Th()

    // ---- geometry (metres, Volume-local; Volume origin = Volume centre)
    val O_LOCAL = Vec3(0.0, -0.02, 0.0) // 岛面中心
    const val ISLAND_SIZE = 0.30
    const val ISLAND_HALF = 0.15
    const val LAND_R = 0.09
    const val DOME_R = 0.125
    const val DISC_ON_DOME = 0.118
    val DISC_R = doubleArrayOf(0.022, 0.016, 0.010) // 近 / 中 / 远

    const val SUN_W = 0.40
    const val SUN_H = 0.70
    const val SUN_D = 0.16
    const val SUN_R = 0.035
    const val HALO_R = 0.05
    const val SUN_X = 0.145 // 行程 x ∈ [−0.145, 0.145]
    const val SUN_Y = 0.29 // 行程 y ∈ [−0.29, 0.29]
    const val SUN_Z = 0.025 // 只在"前后拖动"打开时使用

    // ---- 1-2
    const val PEPPER_NEED = 2.5 // 烈 累计 2.5 s
    const val BROCADE_BREAK = 0.8 // 晒 累计 0.8 s 就坏
    const val BROCADE_TIERS = 3 // 褪一档 / 褪两档 / 坏
    const val REWIND_DELAY = 1.5

    // ---- 4-2
    const val BRIDGE_D = 0.42
    const val MEET_D = 0.34
    const val BRIDGE_DY = 0.12
    const val BRIDGE_HINT_D = 0.62 // 从这里开始，桥头先探出一点点

    // ---- level starts (sun position in the sun Volume)
    val SUN_START_11 = Vec3(0.0, -0.22, 0.0)
    val SUN_START_12 = Vec3(0.0, -0.15, 0.0)

    // ---- design default layout (Volume centres, sun Volume centre = origin). 评审：两岛等高。
    val A_DEFAULT = Vec3(-0.40, 0.0, 0.0)
    val B_DEFAULT = Vec3(0.40, 0.0, 0.0)
}

// ====================================================================== bands with hysteresis

fun rawBand(e: Double, th: Th = C.TH): Band =
    when {
        e < th.eNight -> Band.NIGHT
        e < th.eDay -> Band.DUSK
        e < th.eNoon -> Band.DAY
        else -> Band.NOON
    }

fun rawDist(d: Double, th: Th = C.TH): Dist =
    when {
        d < th.dNear -> Dist.NEAR
        d < th.dMid -> Dist.MID
        d < th.dFar -> Dist.FAR
        else -> Dist.OUT
    }

/** Band with hysteresis: going up needs e ≥ T + h/2, going down needs e < T − h/2. */
fun bandOf(e: Double, prev: Band?, th: Th = C.TH): Band {
    val raw = rawBand(e, th)
    if (prev == null || raw == prev) return raw
    return if (raw.ordinal > prev.ordinal) {
        val b = rawBand(e - th.eHyst / 2, th)
        if (b.ordinal > prev.ordinal) b else prev
    } else {
        val b = rawBand(e + th.eHyst / 2, th)
        if (b.ordinal < prev.ordinal) b else prev
    }
}

fun distOf(d: Double, prev: Dist?, th: Th = C.TH): Dist {
    val raw = rawDist(d, th)
    if (prev == null || raw == prev) return raw
    return if (raw.ordinal > prev.ordinal) {
        val b = rawDist(d - th.dHyst / 2, th)
        if (b.ordinal > prev.ordinal) b else prev
    } else {
        val b = rawDist(d + th.dHyst / 2, th)
        if (b.ordinal < prev.ordinal) b else prev
    }
}

/** What one island sees of the sun this frame. v = sun − O (island-local). */
data class Sky(
    val has: Boolean, // 太阳窗口存在
    val v: Vec3,
    val d: Double,
    val e: Double,
    val az: Double,
    val band: Band, // 生效的时辰（够不着 = 夜）
    val dist: Dist,
) {
    /** R4 晒：直射，时辰为昼或午，且 d < 0.75（近或中）。 */
    val bask get() = has && dist.ordinal <= Dist.MID.ordinal && band.ordinal >= Band.DAY.ordinal

    /** R5 烈：直射，时辰为午，且 d < 0.42（近）。 */
    val scorch get() = has && dist == Dist.NEAR && band == Band.NOON

    /** 暗 = 夜（本原型没有蚀）。 */
    val dark get() = band == Band.NIGHT

    /** 日轮可见：有太阳、够得着、在地平线以上。 */
    val discVisible get() = has && dist != Dist.OUT && e >= 0.0

    companion object {
        val NONE = Sky(false, Vec3.ZERO, 99.0, -90.0, 0.0, Band.NIGHT, Dist.OUT)
    }
}

fun elevation(v: Vec3): Double {
    val d = v.len()
    return if (d < 1e-9) 90.0 else deg(asin((v.y / d).coerceIn(-1.0, 1.0)))
}

fun azimuth(v: Vec3): Double = deg(atan2(v.x, v.z))

/** Per-island tracker: keeps hysteresis state between frames. */
class SkyTracker(val th: Th = C.TH) {
    private var eBand: Band? = null
    private var dist: Dist? = null
    var sky: Sky = Sky.NONE
        private set

    fun reset() {
        eBand = null
        dist = null
        sky = Sky.NONE
    }

    /** [v] = sun − O in island-local metres, or null when the sun window is closed. */
    fun update(v: Vec3?): Sky {
        if (v == null || !v.ok()) {
            eBand = Band.NIGHT
            dist = Dist.OUT
            sky = Sky.NONE
            return sky
        }
        val d = v.len()
        val e = elevation(v)
        val dd = distOf(d, dist, th)
        val eb = bandOf(e, eBand, th)
        dist = dd
        eBand = eb
        val band = if (dd == Dist.OUT) Band.NIGHT else eb // R1 够不着 = 无日 = 夜
        sky = Sky(true, v, d, e, azimuth(v), band, dd)
        return sky
    }
}

/** R2：岛从"夜"进入"昼"（或午）算 1 天（评审：统一成 夜 → 昼）。 */
class DayCounter {
    var days = 0
        private set
    private var armed = false

    fun reset() {
        days = 0
        armed = false
    }

    /** Returns true on the frame a new day is counted. */
    fun update(b: Band): Boolean {
        if (b == Band.NIGHT) armed = true
        else if (b.ordinal >= Band.DAY.ordinal && armed) {
            armed = false
            days++
            return true
        }
        return false
    }
}

// ====================================================================== level events

enum class K { DAY, RICE_RIPE, PEPPER_DONE, FADE, BROKEN, FAIL_FADED, REWIND, WIN, BRIDGE_HALF, BRIDGE_RETRACT, MEET }

data class Ev(val k: K, val island: Int, val msg: String, val n: Int = 0)

/** 1-1 搓日：牛郎岛的稻子按"经历了几个白天"生长，过三天成熟。 */
class Level11 {
    val day = DayCounter()
    var ripe = false
        private set

    fun reset() {
        day.reset()
        ripe = false
    }

    val stage get() = min(day.days, 3)

    fun step(a: Sky): List<Ev> {
        if (ripe) return emptyList()
        if (!day.update(a.band)) return emptyList()
        val out = ArrayList<Ev>()
        out += Ev(K.DAY, 0, "牛郎岛过了第 ${day.days} 天", day.days)
        if (day.days >= 3) {
            ripe = true
            out += Ev(K.RICE_RIPE, 0, "稻子熟了")
            out += Ev(K.WIN, 0, "1-1 完成：三个白天，稻熟")
        }
        return out
    }
}

data class P12(
    val pepperNeed: Double = C.PEPPER_NEED,
    val brocadeBreak: Double = C.BROCADE_BREAK,
    val tiers: Int = C.BROCADE_TIERS,
    val requireIntact: Boolean = true, // 评审：完成那一刻守护必须完好，褪一档也不算
    val rewindDelay: Double = C.REWIND_DELAY,
)

/** 1-2 天上人间：牛郎岛辣椒要"烈"累计 2.5 s；织女岛云锦被"晒"累计 0.8 s 就坏。 */
class Level12(val p: P12 = P12()) {
    enum class Phase { PLAY, BROKEN, WON }

    var phase = Phase.PLAY
        private set
    var pepperT = 0.0
        private set
    var brocadeT = 0.0
        private set
    var tier = 0 // 0 完好 … tiers 坏
        private set
    var fails = 0
        private set
    private var brokenT = 0.0

    fun reset() {
        phase = Phase.PLAY
        pepperT = 0.0
        brocadeT = 0.0
        tier = 0
        brokenT = 0.0
        fails = 0
    }

    private fun tierOf(t: Double): Int =
        if (t >= p.brocadeBreak) p.tiers else min(p.tiers - 1, floor(t / (p.brocadeBreak / p.tiers)).toInt())

    val pepperFrac get() = (pepperT / p.pepperNeed).coerceIn(0.0, 1.0)

    fun step(a: Sky, b: Sky, dt: Double): List<Ev> {
        when (phase) {
            Phase.WON -> return emptyList()
            Phase.BROKEN -> {
                brokenT += dt
                if (brokenT >= p.rewindDelay) {
                    phase = Phase.PLAY
                    pepperT = 0.0
                    brocadeT = 0.0
                    tier = 0
                    brokenT = 0.0
                    return listOf(Ev(K.REWIND, -1, "时光倒流：两座岛回到本关开始（太阳和窗口留在原处）"))
                }
                return emptyList()
            }
            Phase.PLAY -> {
                val out = ArrayList<Ev>()
                // §3.3：先算损耗；有物件损坏就倒流，本帧不判完成
                if (b.bask) {
                    brocadeT += dt
                    val t = tierOf(brocadeT)
                    if (t > tier) {
                        tier = t
                        if (t >= p.tiers) {
                            phase = Phase.BROKEN
                            brokenT = 0.0
                            fails++
                            out += Ev(K.BROKEN, 1, "云锦被晒坏了（累计晒 %.2f s）".format(brocadeT), fails)
                            return out
                        }
                        out += Ev(K.FADE, 1, "云锦褪色一档（第 $t 档，累计晒 %.2f s）".format(brocadeT), t)
                    }
                }
                if (a.scorch) pepperT += dt
                if (pepperT >= p.pepperNeed) {
                    if (!p.requireIntact || tier == 0) {
                        phase = Phase.WON
                        out += Ev(K.PEPPER_DONE, 0, "辣椒晒成")
                        out += Ev(K.WIN, 0, "1-2 完成：辣椒晒成，云锦完好")
                    } else {
                        phase = Phase.BROKEN
                        brokenT = 0.0
                        fails++
                        out += Ev(K.FAIL_FADED, 1, "辣椒晒成的那一刻云锦已褪色（第 $tier 档）：不算", fails)
                    }
                }
                return out
            }
        }
    }
}

/** 4-2 鹊桥（简化）：两岛都暗，d < 0.42 且 |Δy| < 0.12 → 各伸半座桥；d < 0.34 → 相会。 */
class Level42 {
    enum class St { NONE, HALF, MET }

    var st = St.NONE
        private set
    private var near = false
    private var meet = false
    private var dyOk = false

    fun reset() {
        st = St.NONE
        near = false
        meet = false
        dyOk = false
    }

    /** [d] = |O_B − O_A|, [dy] = height difference (A-local y). Null when an island is missing. */
    fun step(darkA: Boolean, darkB: Boolean, d: Double?, dy: Double?): List<Ev> {
        if (st == St.MET) return emptyList()
        if (d == null || dy == null) {
            near = false
            meet = false
        } else {
            val h = C.TH.dHyst / 2
            near = if (near) d < C.BRIDGE_D + h else d < C.BRIDGE_D - h
            meet = if (meet) d < C.MEET_D + h else d < C.MEET_D - h
            dyOk = if (dyOk) abs(dy) < C.BRIDGE_DY + 0.01 else abs(dy) < C.BRIDGE_DY - 0.01
        }
        val cond = darkA && darkB && near && dyOk
        val out = ArrayList<Ev>()
        when (st) {
            St.NONE ->
                if (cond) {
                    st = St.HALF
                    out += Ev(K.BRIDGE_HALF, -1, "两座岛各伸出半座桥（d=%.2f m，Δy=%.2f m）".format(d, dy))
                }
            St.HALF ->
                if (!cond) {
                    st = St.NONE
                    out += Ev(K.BRIDGE_RETRACT, -1, "桥缩回去了（${if (!darkA || !darkB) "不够暗" else if (!near) "离远了" else "高差太大"}）")
                } else if (meet) {
                    st = St.MET
                    out += Ev(K.MEET, -1, "桥接上了，两人相会（d=%.2f m）".format(d))
                    out += Ev(K.WIN, -1, "4-2 完成：鹊桥相会")
                }
            St.MET -> {}
        }
        return out
    }

    /** 0..1 visual length of each half bridge (a short probe as the islands approach while dark). */
    fun bridgeFrac(dark: Boolean, d: Double?): Double =
        when {
            st != St.NONE -> 1.0
            !dark || d == null -> 0.0
            else -> 0.3 * ((C.BRIDGE_HINT_D - d) / (C.BRIDGE_HINT_D - C.BRIDGE_D)).coerceIn(0.0, 1.0)
        }
}

// ====================================================================== geometry helpers

/** Distance from [o] along unit [u] to the boundary of the cube [−half, half]^3. */
fun exitDist(u: Vec3, o: Vec3 = C.O_LOCAL, half: Double = C.ISLAND_HALF): Double {
    var t = Double.MAX_VALUE
    fun axis(p: Double, du: Double) {
        if (du > 1e-9) t = min(t, (half - p) / du) else if (du < -1e-9) t = min(t, (-half - p) / du)
    }
    axis(o.x, u.x)
    axis(o.y, u.y)
    axis(o.z, u.z)
    return t
}

/** Point on the dome where island I draws "the sun it sees". */
fun discPos(v: Vec3): Vec3 = C.O_LOCAL + v.norm() * C.DISC_ON_DOME

fun discRadius(dist: Dist): Double =
    when (dist) {
        Dist.NEAR -> C.DISC_R[0]
        Dist.MID -> C.DISC_R[1]
        Dist.FAR -> C.DISC_R[2]
        Dist.OUT -> 0.0
    }

/** R6：影长 = h·cot e，上限 0.09 m。返回 0 表示无影。 */
fun shadowLen(h: Double, e: Double): Double {
    if (e <= 0.5) return 0.0
    val t = kotlin.math.tan(rad(e))
    return min(0.09, h / t)
}

/** Rigid map sun-Volume-local → island-local: p ↦ t + cx·p.x + cy·p.y + cz·p.z. */
data class Affine(val t: Vec3, val cx: Vec3 = Vec3.X, val cy: Vec3 = Vec3.Y, val cz: Vec3 = Vec3.Z) {
    fun map(p: Vec3) = t + cx * p.x + cy * p.y + cz * p.z

    companion object {
        /** Unrotated layout: sun Volume centre [sunC], island Volume centre [islC], common frame. */
        fun of(sunC: Vec3, islC: Vec3) = Affine(sunC - islC)
    }
}

// ====================================================================== level robot

object Robot {
    data class Zone(
        val sunArea: Double, // 太阳行程面积 cm²
        val scorchA: Double, // A 的烈区面积 cm²
        val solvable: Double, // 烈A ∧ ¬晒B（无滞回）cm²
        val robust: Double, // 最坏滞回下仍成立 cm²
        val square: Double, // robust 区里放得下的最大正方形边长（cm）
        val bestPoint: Vec3?,
    )

    /** Static scan of the sun plane (z = 0) for 1-2. */
    fun zone12(mA: Affine, mB: Affine, step: Double = 0.0025, th: Th = C.TH): Zone {
        val nx = (2 * C.SUN_X / step).toInt() + 1
        val ny = (2 * C.SUN_Y / step).toInt() + 1
        val cell = step * step * 1e4
        var scorch = 0
        var solv = 0
        var rob = 0
        val grid = Array(ny) { BooleanArray(nx) }
        var best: Vec3? = null
        var bestScore = -1e9
        for (j in 0 until ny) for (i in 0 until nx) {
            val s = Vec3(-C.SUN_X + i * step, -C.SUN_Y + j * step, 0.0)
            val va = mA.map(s) - C.O_LOCAL
            val vb = mB.map(s) - C.O_LOCAL
            val ea = elevation(va)
            val da = va.len()
            val eb = elevation(vb)
            val db = vb.len()
            val sA = ea >= th.eNoon && da < th.dNear
            val bB = eb >= th.eDay && db < th.dMid
            if (sA) scorch++
            if (sA && !bB) solv++
            val h = th.eHyst / 2
            val dh = th.dHyst / 2
            val sAr = ea >= th.eNoon + h && da < th.dNear - dh
            val nbBr = eb < th.eDay - h || db >= th.dMid + dh
            if (sAr && nbBr) {
                rob++
                grid[j][i] = true
                // prefer the point deepest inside both conditions
                val score = min(ea - th.eNoon, th.eDay - eb).coerceAtMost(30.0) + 100 * min(th.dNear - da, 1.0)
                if (score > bestScore) {
                    bestScore = score
                    best = s
                }
            }
        }
        return Zone(nx * ny * cell, scorch * cell, solv * cell, rob * cell, maxSquare(grid) * step * 100, best)
    }

    /** Side (in cells) of the largest all-true square: classic DP. */
    private fun maxSquare(g: Array<BooleanArray>): Int {
        val ny = g.size
        val nx = g[0].size
        val dp = Array(ny) { IntArray(nx) }
        var best = 0
        for (j in 0 until ny) for (i in 0 until nx) {
            if (!g[j][i]) continue
            dp[j][i] = if (i == 0 || j == 0) 1 else 1 + min(dp[j - 1][i], min(dp[j][i - 1], dp[j - 1][i - 1]))
            best = max(best, dp[j][i])
        }
        return best
    }

    data class Sim(val won: Boolean, val fails: Int, val t: Double)

    /**
     * Drag the sun from [start] to [target] in a straight line at [speed] m/s, dwell [dwell] s, with the actual
     * Level12 state machine and hysteresis trackers at 60 fps.
     */
    fun sim12(mA: Affine, mB: Affine, start: Vec3, target: Vec3, speed: Double, dwell: Double, p: P12 = P12(), th: Th = C.TH): Sim {
        val lv = Level12(p)
        val ta = SkyTracker(th)
        val tb = SkyTracker(th)
        val dt = 1.0 / 60
        val travel = (target - start).len() / speed
        val total = 0.3 + travel + dwell
        var t = 0.0
        while (t < total) {
            val u = ((t - 0.3) / travel).coerceIn(0.0, 1.0)
            val s = if (travel < 1e-9) target else start + (target - start) * u
            val a = ta.update(mA.map(s) - C.O_LOCAL)
            val b = tb.update(mB.map(s) - C.O_LOCAL)
            for (e in lv.step(a, b, dt)) if (e.k == K.WIN) return Sim(true, lv.fails, t)
            t += dt
        }
        return Sim(false, lv.fails, t)
    }

    data class Sweep(val trials: Int, val wins: Int, val example: String?)

    /** Every target on a [step] grid × every dwell × every speed. */
    fun sweep12(
        mA: Affine,
        mB: Affine,
        start: Vec3 = C.SUN_START_12,
        step: Double = 0.01,
        dwells: DoubleArray = doubleArrayOf(0.5, 1.0, 2.0, 3.0, 4.0, 6.0),
        speeds: DoubleArray = doubleArrayOf(0.3, 1.0),
        p: P12 = P12(),
        th: Th = C.TH,
    ): Sweep {
        var trials = 0
        var wins = 0
        var ex: String? = null
        val nx = (2 * C.SUN_X / step).toInt()
        val ny = (2 * C.SUN_Y / step).toInt()
        for (j in 0..ny) for (i in 0..nx) {
            val tgt = Vec3(-C.SUN_X + i * step, -C.SUN_Y + j * step, 0.0)
            for (dw in dwells) for (sp in speeds) {
                trials++
                val r = sim12(mA, mB, start, tgt, sp, dw, p, th)
                if (r.won) {
                    wins++
                    if (ex == null) ex = "目标 ${tgt.cm()} cm，速度 $sp m/s，停留 $dw s → 在 %.2f s 过关".format(r.t)
                }
            }
        }
        return Sweep(trials, wins, ex)
    }

    /** 1-1: rub the sun at x = [x] between [y0] and [y1] [n] times; returns days counted. */
    fun rub11(mA: Affine, x: Double, y0: Double, y1: Double, n: Int, speed: Double = 0.6): Int {
        val lv = Level11()
        val tr = SkyTracker()
        val dt = 1.0 / 60
        var s = Vec3(x, y0, 0.0)
        fun go(to: Vec3) {
            val steps = max(1, ((to - s).len() / speed / dt).toInt())
            val from = s
            for (k in 1..steps) {
                s = from + (to - from) * (k.toDouble() / steps)
                lv.step(tr.update(mA.map(s) - C.O_LOCAL))
            }
            repeat(10) { lv.step(tr.update(mA.map(s) - C.O_LOCAL)) }
        }
        repeat(n) {
            go(Vec3(x, y1, 0.0))
            go(Vec3(x, y0, 0.0))
        }
        return lv.day.days
    }

    // ------------------------------------------------------------------ self test (app start + unit test)

    class Report(val ok: Boolean, val lines: List<String>, val headline: List<String>)

    fun selfTest(full: Boolean): Report {
        val L = ArrayList<String>()
        val head = ArrayList<String>()
        var ok = true
        fun check(c: Boolean, msg: String) {
            L += (if (c) "  ✓ " else "  ✗ ") + msg
            if (!c) ok = false
        }
        val mA = Affine.of(Vec3.ZERO, C.A_DEFAULT)
        val mB = Affine.of(Vec3.ZERO, C.B_DEFAULT)

        L += "【几何】"
        check(C.SUN_X + C.HALO_R <= C.SUN_W / 2 + 1e-9 && C.SUN_Y + C.HALO_R <= C.SUN_H / 2 + 1e-9, "太阳+光晕在太阳窗口内：x %.3f ≤ %.3f，y %.3f ≤ %.3f".format(C.SUN_X + C.HALO_R, C.SUN_W / 2, C.SUN_Y + C.HALO_R, C.SUN_H / 2))
        check(C.SUN_Z + C.HALO_R <= C.SUN_D / 2 + 1e-9, "太阳前后行程+光晕 %.3f ≤ 半深 %.3f".format(C.SUN_Z + C.HALO_R, C.SUN_D / 2))
        check(C.O_LOCAL.y + C.DOME_R <= C.ISLAND_HALF && C.O_LOCAL.y - C.DOME_R >= -C.ISLAND_HALF, "天穹球在岛窗口内：顶 %.3f，底 %.3f".format(C.O_LOCAL.y + C.DOME_R, C.O_LOCAL.y - C.DOME_R))
        val discMax = sqrt(C.DISC_ON_DOME * C.DISC_ON_DOME + C.DISC_R[0] * C.DISC_R[0])
        check(C.O_LOCAL.y - discMax >= -C.ISLAND_HALF && C.O_LOCAL.y + discMax <= C.ISLAND_HALF, "日轮最远点 %.3f 在岛窗口内".format(discMax))
        val ux = Vec3.X
        val bx = exitDist(ux) - 0.005
        check(abs((C.MEET_D - 2 * bx) - 0.05) < 1e-6, "鹊桥：沿 x 半桥伸到 %.3f；d = 0.34 时桥头间距 %.3f m".format(bx, C.MEET_D - 2 * bx))
        val tilt = Vec3(C.MEET_D, C.BRIDGE_DY, 0.0).norm()
        val tipT = C.O_LOCAL + tilt * (exitDist(tilt) - 0.005)
        check(abs(tipT.x) <= C.ISLAND_HALF && abs(tipT.y) <= C.ISLAND_HALF, "鹊桥：高差 0.12 m 时斜桥桥头 ${tipT.cm()} cm 仍在窗口内")

        L += "【1-1 搓日】"
        val d3 = rub11(mA, 0.0, -0.25, 0.25, 3)
        check(d3 == 3, "在太阳窗口中线上下搓 3 次（y ±0.25）→ 过了 $d3 天（要 3）")
        val dSmall = rub11(mA, 0.0, -0.05, 0.08, 5)
        check(dSmall == 0, "只在中间小幅搓（y −0.05…0.08）5 次 → 过了 $dSmall 天（应为 0：没越过地平线到昼）")
        val dNear = rub11(mA, -0.145, -0.29, 0.29, 3)
        check(dNear == 3, "贴近牛郎岛一侧搓 3 次 → $dNear 天")

        L += "【1-2 天上人间：默认布局（两岛等高，各距太阳窗口中心 0.40 m）】"
        val z0 = zone12(mA, mB)
        L += "  太阳行程 %.0f cm²；A 的烈区 %.1f cm²（占 %.1f%%）".format(z0.sunArea, z0.scorchA, 100 * z0.scorchA / z0.sunArea)
        check(z0.scorchA > 20, "A 能被晒到烈（烈区 %.1f cm² > 20）".format(z0.scorchA))
        check(z0.solvable == 0.0, "空间上无解：烈A 且 B 不晒 的面积 = %.2f cm²".format(z0.solvable))
        val sw0 = if (full) sweep12(mA, mB) else sweep12(mA, mB, step = 0.02, dwells = doubleArrayOf(1.0, 3.0, 5.0), speeds = doubleArrayOf(0.5))
        check(sw0.wins == 0, "机器人扫描所有太阳目标 × 停留 × 拖速：${sw0.trials} 次尝试，过关 ${sw0.wins} 次")
        head += "1-2 默认布局：机器人 ${sw0.trials} 次尝试 0 过关" + if (sw0.wins == 0) " ✓" else " ✗（${sw0.wins} 次过关）"

        val old = P12(pepperNeed = 2.0, brocadeBreak = 3.0, requireIntact = false)
        val oldTh = Th(eDay = 10.0)
        val mBold = Affine.of(Vec3.ZERO, Vec3(0.40, -0.10, 0.0))
        val swOld = sweep12(mA, mBold, step = 0.02, dwells = doubleArrayOf(2.0, 2.5, 3.0), speeds = doubleArrayOf(0.5, 1.0), p = old, th = oldTh)
        L += "  对照（设计稿原参数：守护 3 s 才坏、辣椒 2 s、昼下限 10°、B 低 10 cm）：${swOld.trials} 次尝试过关 ${swOld.wins} 次" + (swOld.example?.let { "，例：$it" } ?: "")
        check(swOld.wins > 0, "原参数存在评审指出的时间差漏洞（新参数已堵住）")

        L += "【1-2 改布局后的可解区（只动织女岛 B）】"
        L += "  （可解区 = 太阳停在那里时 牛郎岛烈 且 织女岛不晒；4×4 cm 标准按面积 ≥ 16 cm² 判断：A 的烈区本身是细长三角形，放不下 4×4 cm 正方形）"
        L += "  B 的挪法          | 可解区 cm²（无滞回 / 最坏滞回）| 占烈区 | 最大正方形边长 | 机器人过关"
        data class Move(val name: String, val off: Vec3)
        val moves =
            listOf(
                Move("抬高 10 cm", Vec3(0.0, 0.10, 0.0)),
                Move("抬高 15 cm", Vec3(0.0, 0.15, 0.0)),
                Move("抬高 18 cm", Vec3(0.0, 0.18, 0.0)),
                Move("抬高 20 cm", Vec3(0.0, 0.20, 0.0)),
                Move("抬高 25 cm", Vec3(0.0, 0.25, 0.0)),
                Move("抬高 30 cm", Vec3(0.0, 0.30, 0.0)),
                Move("向右推 10 cm", Vec3(0.10, 0.0, 0.0)),
                Move("向右推 15 cm", Vec3(0.15, 0.0, 0.0)),
                Move("向右推 20 cm", Vec3(0.20, 0.0, 0.0)),
                Move("向右推 25 cm", Vec3(0.25, 0.0, 0.0)),
                Move("向右推 30 cm", Vec3(0.30, 0.0, 0.0)),
                Move("向后推 30 cm", Vec3(0.0, 0.0, -0.30)),
                Move("向后推 45 cm", Vec3(0.0, 0.0, -0.45)),
                Move("向后推 55 cm", Vec3(0.0, 0.0, -0.55)),
                Move("向下压 20 cm", Vec3(0.0, -0.20, 0.0)),
                Move("向下压 30 cm", Vec3(0.0, -0.30, 0.0)),
                Move("向 A 靠近 10 cm", Vec3(-0.10, 0.0, 0.0)),
                Move("抬高 10 + 右推 10", Vec3(0.10, 0.10, 0.0)),
            )
        val res = HashMap<String, Pair<Zone, Int>>()
        for (m in moves) {
            val mb = Affine.of(Vec3.ZERO, C.B_DEFAULT + m.off)
            val z = zone12(mA, mb)
            val wins =
                z.bestPoint?.let { bp ->
                    // robot: go to the best point at two speeds, dwell 3.5 s
                    listOf(0.3, 1.0).count { sp -> sim12(mA, mb, C.SUN_START_12, bp, sp, 3.5).won }
                } ?: 0
            res[m.name] = z to wins
            L += "  %-16s | %6.1f / %6.1f | %5.0f%% | %s | %s".format(m.name, z.solvable, z.robust, 100 * z.solvable / max(z.scorchA, 1e-9), String.format("%.1f cm", z.square), if (wins > 0) "过关（$wins/2）" else "—")
        }
        val r20 = res["抬高 20 cm"]!!
        check(r20.first.robust >= 16.0 && r20.second > 0, "抬高 20 cm：可解 %.1f cm²，最坏滞回 %.1f cm² ≥ 16 cm²，机器人过关".format(r20.first.solvable, r20.first.robust))
        L += "  （默认布局下 A 烈区里能放下的最大正方形 %.1f cm：烈区本身就窄）".format(zone12(mA, Affine.of(Vec3.ZERO, C.B_DEFAULT + Vec3(0.0, 0.5, 0.0))).square)
        val rNear = res["向 A 靠近 10 cm"]!!
        check(rNear.first.solvable == 0.0, "往 A 靠近：仍然无解（可解 %.1f cm²）".format(rNear.first.solvable))
        head += "1-2 抬高 20 cm：可解区 %.0f cm²（最坏滞回 %.0f cm²）".format(r20.first.solvable, r20.first.robust)

        L += "【4-2 鹊桥】"
        run {
            val lv = Level42()
            val seq = ArrayList<String>()
            for (k in 0..80) {
                val d = 0.80 - k * 0.006
                for (e in lv.step(true, true, d, 0.05)) seq += "${e.k}@%.2f".format(d)
            }
            check(lv.st == Level42.St.MET, "两岛都暗、从 0.80 m 推近到 0.32 m、高差 5 cm → ${seq.joinToString()}")
            val lv2 = Level42()
            for (k in 0..80) lv2.step(true, true, 0.80 - k * 0.006, 0.20)
            check(lv2.st == Level42.St.NONE, "高差 20 cm 时推近：没有桥（${lv2.st}）")
            val lv3 = Level42()
            for (k in 0..80) lv3.step(false, true, 0.80 - k * 0.006, 0.0)
            check(lv3.st == Level42.St.NONE, "牛郎岛不暗（有太阳）时推近：没有桥")
        }
        return Report(ok, L, head)
    }
}
