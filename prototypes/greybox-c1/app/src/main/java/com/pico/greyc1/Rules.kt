package com.pico.greyc1

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * 《借位片场》灰盒的规则与几何。纯 Kotlin，不依赖 Android / SDK，App 和 JVM 单元测试共用。
 *
 * 坐标（片场局部，单位米）：原点在片场桌面中心，+X 右，+Y 上，+Z 朝向玩家（与 Volume 局部坐标一致；
 * 设计稿用的是 +Z 远离玩家，这里方向相反）。所有表面的行走方向都是 +X，唇边都是平行于 Z 的线段，
 * 这样"机位 + 近唇边 + 远唇边"共面的条件只和机位的 (x, y) 有关：沿 X 的一维滑轨与这个平面恰好交于一点，
 * 而且和纸人在唇边上的横向位置无关（横向位置只影响落点是否还在远处表面的范围内）。
 */

data class Vec(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec) = Vec(x + o.x, y + o.y, z + o.z)

    operator fun minus(o: Vec) = Vec(x - o.x, y - o.y, z - o.z)

    operator fun times(k: Double) = Vec(x * k, y * k, z * k)

    fun dot(o: Vec) = x * o.x + y * o.y + z * o.z

    fun cross(o: Vec) = Vec(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)

    fun len() = sqrt(dot(this))

    fun norm(): Vec {
        val l = len()
        return if (l < 1e-12) this else this * (1.0 / l)
    }

    override fun toString() = "(${f3(x)}, ${f3(y)}, ${f3(z)})"

    companion object {
        val UP = Vec(0.0, 1.0, 0.0)
        val X = Vec(1.0, 0.0, 0.0)
    }
}

fun f3(v: Double) = String.format(java.util.Locale.US, "%.3f", v)

fun f1(v: Double) = String.format(java.util.Locale.US, "%.1f", v)

fun f2(v: Double) = String.format(java.util.Locale.US, "%.2f", v)

fun mm(v: Double) = "${(v * 1000).roundToInt()}mm"

/** Tunables shared by the runtime and the solver. */
object Cfg {
    const val VFOV = 40.0
    const val IMG_W = 640.0
    const val IMG_H = 360.0
    @Volatile var tolPx = 8.0 // R2 容差（像素 @640×360）
    const val MAX_ANGLE = 35.0 // R2 画面行走方向夹角
    const val KISS_TOL_PX = 12.0 // R8
    const val V0 = 0.06 // m/s at λ = 1（R4：三维步速 = V0·λ，画面步速近似不变）
    const val MAN_H = 0.07
    const val LIP_MARGIN = 0.008 // 落点离表面侧边至少这么远
    const val SIZE_GATE = 0.6 // R6：矮洞只让累计 λ ≤ 0.6 通过
    const val SNAP_CAPTURE = 0.018
    const val SNAP_RELEASE = 0.024
    const val BORROW_T = 0.4
    const val SLOWMO_T = 1.2
    const val TIPTOE_T = 0.6
    const val FALL_T = 1.2
    const val NG_HOLD = 1.0

    /** Volume content bounds (set coords): the Volume is 0.66 × 0.40 × 0.48 m, table top 0.16 m above its bottom. */
    const val BX = 0.32
    const val BY0 = -0.035
    const val BY1 = 0.235 + 0.12
    const val BZ = 0.23

    /** Man figure: lip point (front of the head) relative to the feet at λ = 1 (faces +X). */
    val LIP = Vec(0.012, 0.056, 0.0)
}

/** Pinhole model identical to the SceneCapture camera (−Z forward, up = +Y, vertical FOV 40°, 16:9). */
private val TV = tan(Math.toRadians(Cfg.VFOV / 2))
private val TH = TV * Cfg.IMG_W / Cfg.IMG_H

class CamModel(val pos: Vec, look: Vec) {
    val f: Vec = (look - pos).norm()
    val r: Vec = f.cross(Vec.UP).norm()
    val u: Vec = r.cross(f)

    /** [px, py, depth] or null when behind the camera. */
    fun project(p: Vec): DoubleArray? {
        val d = p - pos
        val zc = d.dot(f)
        if (zc < 0.003) return null
        return doubleArrayOf(Cfg.IMG_W / 2 + d.dot(r) / (zc * TH) * Cfg.IMG_W / 2, Cfg.IMG_H / 2 - d.dot(u) / (zc * TV) * Cfg.IMG_H / 2, zc)
    }

    fun inFrame(p: Vec, margin: Double = 0.0): Boolean {
        val q = project(p) ?: return false
        return q[0] >= margin && q[0] <= Cfg.IMG_W - margin && q[1] >= margin && q[1] <= Cfg.IMG_H - margin
    }
}

enum class Kind { NORMAL, GOAL, HOLE, TRAP, KISS }

enum class Style { BOX, RULER, MAT }

/** A walkable top: entry lip at x0 (segment along Z), walk +X, exit lip at x1. */
class Surface(
    val id: String,
    val name: String,
    val x0: Double,
    val x1: Double,
    val y: Double,
    val z0: Double,
    val z1: Double,
    val kind: Kind = Kind.NORMAL,
    val next: String? = null, // R1：三维里真连着的下一段
    val color: String = "#C9B79C",
    val style: Style = Style.BOX,
    val enterable: Boolean = true,
) {
    fun lipA() = Vec(x0, y, z0 + Cfg.LIP_MARGIN)

    fun lipB() = Vec(x0, y, z1 - Cfg.LIP_MARGIN)

    fun zMid() = (z0 + z1) / 2

    /** Where the walk on this surface ends (goal marks / hole faces / kiss mark are a bit before the lip for GOAL). */
    fun endX() = if (kind == Kind.GOAL) x1 - 0.03 else x1
}

class Rail(val id: Char, val y: Double, val z: Double, val xMin: Double, val xMax: Double, val look: Vec, val def: Double) {
    fun pos(s: Double) = Vec(s, y, z)

    fun cam(s: Double) = CamModel(pos(s), look)
}

class Deco(val name: String, val center: Vec, val size: Vec, val color: String)

class KissSetup(val heroLip: Vec, val heroScale: Double, val sideCam: Vec, val sideLook: Vec) {
    /** Heroine's feet (she faces −X, so her lip is on her left). */
    fun heroFeet() = heroLip - Vec(-Cfg.LIP.x, Cfg.LIP.y, 0.0) * heroScale
}

class Shot(
    val no: Int,
    val title: String,
    val brief: String,
    val surfaces: List<Surface>,
    val rails: List<Rail>,
    val start: String,
    val startX: Double,
    val startZ: Double,
    val decos: List<Deco>,
    val kiss: KissSetup? = null,
    val design: List<String> = emptyList(),
) {
    fun surf(id: String) = surfaces.first { it.id == id }
}

class Align(val target: Surface, val q: Vec, val errPx: Double, val angleDeg: Double, val lam: Double)

class SnapPoint(val rail: Char, val s: Double, val label: String, val lam: Double, val lo: Double, val hi: Double, val kiss: Boolean)

object Rules {
    // ------------------------------------------------------------------ R2：画面里接上了吗
    /** Best entry point Q on [target]'s entry lip for foot point [p], seen by [cam]. Ignores tolerance. */
    fun alignTo(cam: CamModel, from: Surface, p: Vec, target: Surface): Align? {
        val pp = cam.project(p) ?: return null
        val a = target.lipA()
        val b = target.lipB()
        val pa = cam.project(a) ?: return null
        val pb = cam.project(b) ?: return null
        // closest point on the projected segment, then perspective-correct back to 3D
        val dx = pb[0] - pa[0]
        val dy = pb[1] - pa[1]
        val l2 = dx * dx + dy * dy
        val t2 = if (l2 < 1e-9) 0.0 else (((pp[0] - pa[0]) * dx + (pp[1] - pa[1]) * dy) / l2).coerceIn(0.0, 1.0)
        val t3 = (t2 / pb[2]) / ((1 - t2) / pa[2] + t2 / pb[2])
        val q = a + (b - a) * t3
        val pq = cam.project(q) ?: return null
        val err = hypot(pq[0] - pp[0], pq[1] - pp[1])
        val ang = imageAngle(cam, p, q)
        val lam = (q - cam.pos).len() / (p - cam.pos).len()
        return Align(target, q, err, ang, lam)
    }

    /** Angle between the on-screen walking directions at P (on [from]) and at Q (both walk +X). */
    fun imageAngle(cam: CamModel, p: Vec, q: Vec): Double {
        val a0 = cam.project(p) ?: return 180.0
        val a1 = cam.project(p + Vec.X * 0.01) ?: return 180.0
        val b0 = cam.project(q) ?: return 180.0
        val b1 = cam.project(q + Vec.X * 0.01) ?: return 180.0
        val ux = a1[0] - a0[0]
        val uy = a1[1] - a0[1]
        val vx = b1[0] - b0[0]
        val vy = b1[1] - b0[1]
        val c = (ux * vx + uy * vy) / (hypot(ux, uy) * hypot(vx, vy) + 1e-12)
        return Math.toDegrees(acos(c.coerceIn(-1.0, 1.0)))
    }

    /** Smallest-error candidate (angle rule applied, tolerance NOT applied). */
    fun nearest(shot: Shot, cam: CamModel, from: Surface, p: Vec): Align? {
        var best: Align? = null
        for (t in shot.surfaces) {
            if (t === from || !t.enterable || t.id == from.next) continue
            val a = alignTo(cam, from, p, t) ?: continue
            if (a.angleDeg > Cfg.MAX_ANGLE) continue
            if (best == null || a.errPx < best.errPx) best = a
        }
        return best
    }

    /** R2: the borrow that would happen now, or null (no seam in the picture). */
    fun borrow(shot: Shot, cam: CamModel, from: Surface, p: Vec): Align? {
        val a = nearest(shot, cam, from, p) ?: return null
        return if (a.errPx <= Cfg.tolPx) a else null
    }

    // ------------------------------------------------------------------ R8：借位吻
    fun manLip(feet: Vec, lam: Double) = feet + Cfg.LIP * lam

    fun kissErr(shot: Shot, cam: CamModel, manFeet: Vec, lam: Double): Double {
        val k = shot.kiss ?: return 1e9
        val a = cam.project(manLip(manFeet, lam)) ?: return 1e9
        val b = cam.project(k.heroLip) ?: return 1e9
        return hypot(a[0] - b[0], a[1] - b[1])
    }

    // ------------------------------------------------------------------ snap points (吸附点)
    /** Every seam (exit lip × entry lip) a rail can see, plus the kiss point. */
    fun snapPoints(shot: Shot, rail: Rail, step: Double = 0.0005): List<SnapPoint> {
        val out = ArrayList<SnapPoint>()
        for (from in shot.surfaces) {
            if (from.kind != Kind.NORMAL || from.next != null) continue
            val p = Vec(from.x1, from.y, from.zMid())
            for (to in shot.surfaces) {
                if (to === from || !to.enterable) continue
                scan(rail, step, { s -> alignTo(rail.cam(s), from, p, to)?.takeIf { it.angleDeg <= Cfg.MAX_ANGLE }?.errPx ?: 1e9 }, Cfg.tolPx) { s, lo, hi ->
                    val a = alignTo(rail.cam(s), from, p, to)!!
                    out += SnapPoint(rail.id, s, "${from.name}→${to.name}", a.lam, lo, hi, false)
                }
            }
        }
        val k = shot.kiss
        if (k != null) {
            val ks = shot.surfaces.first { it.kind == Kind.KISS }
            val feet = Vec(ks.endX(), ks.y, shot.startZ)
            scan(rail, step, { s -> kissErr(shot, rail.cam(s), feet, 1.0) }, Cfg.KISS_TOL_PX) { s, lo, hi ->
                out += SnapPoint(rail.id, s, "吻位：两人嘴对上", k.heroScale, lo, hi, true)
            }
        }
        return out.sortedBy { it.s }
    }

    /** Snap targets for dragging: seams closer than 5 mm are one target. */
    fun snapTargets(shot: Shot, rail: Rail): List<SnapPoint> {
        val res = ArrayList<SnapPoint>()
        for (p in snapPoints(shot, rail)) {
            val last = res.lastOrNull()
            if (last != null && abs(last.s - p.s) < 0.005) res[res.size - 1] = SnapPoint(last.rail, last.s, last.label + " / " + p.label, last.lam, min(last.lo, p.lo), max(last.hi, p.hi), last.kiss || p.kiss)
            else res += p
        }
        return res
    }

    private inline fun scan(rail: Rail, step: Double, err: (Double) -> Double, tol: Double, emit: (Double, Double, Double) -> Unit) {
        var s = rail.xMin
        var inWin = false
        var lo = 0.0
        var bestS = 0.0
        var bestE = 1e9
        while (s <= rail.xMax + 1e-9) {
            val e = err(s)
            if (e <= tol) {
                if (!inWin) {
                    inWin = true
                    lo = s
                    bestE = 1e9
                }
                if (e < bestE) {
                    bestE = e
                    bestS = s
                }
            } else if (inWin) {
                inWin = false
                emit(refine(bestS, step, err), lo, s - step)
            }
            s += step
        }
        if (inWin) emit(refine(bestS, step, err), lo, rail.xMax)
    }

    private inline fun refine(s0: Double, step: Double, err: (Double) -> Double): Double {
        var lo = s0 - step
        var hi = s0 + step
        repeat(40) {
            val m1 = lo + (hi - lo) / 3
            val m2 = hi - (hi - lo) / 3
            if (err(m1) < err(m2)) hi = m2 else lo = m1
        }
        return (lo + hi) / 2
    }

    // ------------------------------------------------------------------ event-based simulation (for the solver)
    class Sim(val ok: Boolean, val reason: String, val log: List<String>, val gapT: List<Double>, val lam: Double, val borrows: Int) {
        /** Key moments (man's feet, λ, rail on air) for the visibility check. */
        val keys = ArrayList<Triple<Vec, Double, Int>>()
    }

    /** [pos] = rail positions; [plan] = which rail index is on air at gap number g (0-based). */
    fun simulate(shot: Shot, pos: DoubleArray, plan: (Int) -> Int): Sim {
        var surf = shot.surf(shot.start)
        var x = shot.startX
        var z = shot.startZ
        var lam = 1.0
        var t = 0.0
        var gap = 0
        val log = ArrayList<String>()
        val gapT = ArrayList<Double>()
        var borrows = 0
        val keys = ArrayList<Triple<Vec, Double, Int>>()
        keys += Triple(Vec(x, surf.y, z), lam, plan(0))
        var lastRi = plan(0)
        fun done(ok: Boolean, why: String) = Sim(ok, why, log, gapT, lam, borrows).also { it.keys += keys }
        repeat(12) {
            t += (surf.endX() - x) / (Cfg.V0 * lam)
            x = surf.endX()
            val feet = Vec(x, surf.y, z)
            if (surf.next == null) keys += Triple(feet, lam, if (surf.kind == Kind.NORMAL) plan(gap) else lastRi)
            when (surf.kind) {
                Kind.GOAL -> return done(true, "到达终点")
                Kind.HOLE ->
                    return if (lam <= Cfg.SIZE_GATE + 1e-9) done(true, "钻进鼠洞（λ=${f2(lam)}）")
                    else done(false, "撞在洞口（λ=${f2(lam)} > ${Cfg.SIZE_GATE}）")
                Kind.KISS -> {
                    val r = shot.rails[plan(gap)]
                    val e = kissErr(shot, r.cam(pos[plan(gap)]), feet, lam)
                    return if (e <= Cfg.KISS_TOL_PX) done(true, "吻上（误差 ${f1(e)} px）")
                    else done(false, "没亲上（误差 ${f1(e)} px）")
                }
                Kind.TRAP -> return done(false, "落在${surf.name}上")
                Kind.NORMAL -> Unit
            }
            val nx = surf.next
            if (nx != null) { // R1
                surf = shot.surf(nx)
                x = surf.x0
                log += "R1 真路 → ${surf.name}"
                return@repeat
            }
            val ri = plan(gap)
            val cam = shot.rails[ri].cam(pos[ri])
            gapT += t
            gap++
            val b = borrow(shot, cam, surf, feet) ?: return done(false, "缺口 $gap 没接上，掉下去（机位 ${shot.rails[ri].id}）")
            val qz = b.q.z
            if (qz < b.target.z0 + Cfg.LIP_MARGIN - 1e-6 || qz > b.target.z1 - Cfg.LIP_MARGIN + 1e-6) return done(false, "落点出界")
            lam *= b.lam
            borrows++
            t += Cfg.BORROW_T
            log += "缺口 $gap：机位 ${shot.rails[ri].id} 借位 ${surf.name}→${b.target.name} λ=${f2(b.lam)} 误差 ${f1(b.errPx)}px"
            surf = b.target
            x = b.q.x
            z = qz
            keys += Triple(b.q, lam, ri)
            lastRi = ri
            if (surf.kind == Kind.TRAP) return done(false, "落在${surf.name}上（陷阱）")
        }
        return done(false, "循环")
    }

    // ------------------------------------------------------------------ self-test / level checker
    class Report(val lines: List<String>, val ok: Boolean)

    fun selfTest(step: Double = 0.001): Report {
        val out = ArrayList<String>()
        var allOk = true
        for (shot in Shots.all) {
            val r = checkShot(shot, step)
            out += r.lines
            allOk = allOk && r.ok
        }
        out += if (allOk) "自检总结：4 个镜头全部通过（默认必 NG、存在解、边界内）" else "自检总结：有镜头未通过，见上面的 ✗"
        return Report(out, allOk)
    }

    fun checkShot(shot: Shot, step: Double): Report {
        val out = ArrayList<String>()
        var ok = true
        fun bad(msg: String) {
            ok = false
            out += "  ✗ $msg"
        }
        out += "── 镜头 ${shot.no}《${shot.title}》"
        shot.design.forEach { out += "  设计：$it" }
        for (s in shot.surfaces) out += "  表面 ${s.name}[${s.id}] x ${f3(s.x0)}→${f3(s.x1)}  y ${f3(s.y)}  z ${f3(s.z0)}…${f3(s.z1)}  ${s.kind}${s.next?.let { " → $it" } ?: ""}"
        for (r in shot.rails) out += "  滑轨 ${r.id}：y ${f3(r.y)} z ${f3(r.z)} x ∈ [${f3(r.xMin)}, ${f3(r.xMax)}]，默认 ${f3(r.def)}，注视点 ${r.look}"
        // ---- bounds
        fun inB(p: Vec) = abs(p.x) <= Cfg.BX + 1e-9 && p.y >= Cfg.BY0 - 1e-9 && p.y <= Cfg.BY1 + 1e-9 && abs(p.z) <= Cfg.BZ + 1e-9
        for (s in shot.surfaces) {
            for (p in listOf(Vec(s.x0, s.y, s.z0), Vec(s.x1, s.y, s.z1), Vec(s.x0, 0.0, s.z1))) if (!inB(p)) bad("表面 ${s.name} 越出 Volume：$p")
            if (s.next != null && abs(shot.surf(s.next).y - s.y) > 1e-9) bad("R1 连接 ${s.id}→${s.next} 高度不同")
        }
        for (d in shot.decos) {
            for (sx in listOf(-1.0, 1.0)) for (sy in listOf(-1.0, 1.0)) for (sz in listOf(-1.0, 1.0)) {
                val p = d.center + Vec(sx * d.size.x / 2, sy * d.size.y / 2, sz * d.size.z / 2)
                if (!inB(p)) {
                    bad("道具 ${d.name} 越出 Volume：$p")
                    break
                }
            }
        }
        for (r in shot.rails) for (s in listOf(r.xMin, r.xMax)) if (!inB(r.pos(s) + Vec(0.0, 0.07, 0.03))) bad("滑轨 ${r.id} 端点 ${f3(s)} 的机位（含把手）越出 Volume")
        shot.kiss?.let { k ->
            val top = k.heroFeet() + Vec(0.0, Cfg.MAN_H * k.heroScale, 0.0)
            if (!inB(k.heroFeet()) || !inB(top)) bad("女主角越出 Volume")
            if (!inB(k.sideCam)) bad("花絮机位越出 Volume")
        }
        // ---- snap points
        for (r in shot.rails) {
            val sp = snapPoints(shot, r, step / 2)
            if (sp.isEmpty()) out += "  机位 ${r.id}：整条轨上没有任何能接通的位置"
            for (p in sp) out += "  机位 ${r.id} 可接通：${p.label}  x* = ${f3(p.s)}（判定区间 ${f3(p.lo)}…${f3(p.hi)}，宽 ${mm(p.hi - p.lo)}），λ = ${f2(p.lam)}"
            for (i in 1 until sp.size) if (sp[i].s - sp[i - 1].s < 0.06) out += "  ⚠ 机位 ${r.id} 两个吸附点间距 ${mm(sp[i].s - sp[i - 1].s)} < 60mm"
        }
        // ---- plans
        val nR = shot.rails.size
        val maxGaps = 3
        val plans = ArrayList<IntArray>()
        val total = pow(nR, maxGaps)
        for (code in 0 until total) {
            val a = IntArray(maxGaps)
            var c = code
            for (g in 0 until maxGaps) {
                a[g] = c % nR
                c /= nR
            }
            plans += a
        }
        fun planName(p: IntArray, gaps: Int) = (0 until max(1, gaps)).joinToString("→") { shot.rails[p[it]].id.toString() }
        // ---- default must NG (for every plan: lazy switching doesn't rescue the default layout)
        val defPos = DoubleArray(nR) { shot.rails[it].def }
        var defOk = true
        for (p in plans) {
            val s = simulate(shot, defPos, { g -> p[min(g, maxGaps - 1)] })
            if (s.ok) defOk = false
        }
        val d0 = simulate(shot, defPos, { 0 })
        out += "  默认摆放（机位 ${shot.rails[0].id} 在播）：${if (d0.ok) "通过" else "NG"} —— ${d0.reason}"
        if (!defOk) bad("默认摆放在某种切播顺序下能通过") else out += "  ✓ 默认摆放：任何切播顺序都 NG"
        // ---- solutions (grid search)
        val grids = shot.rails.map { r -> generateSequence(r.xMin) { it + step }.takeWhile { it <= r.xMax + 1e-9 }.toList() }
        var sols = 0
        var single = 0
        val solRanges = Array(nR) { doubleArrayOf(1e9, -1e9) }
        val planHits = LinkedHashMap<String, Int>()
        var example: Pair<DoubleArray, Sim>? = null
        var exampleP: String? = null
        fun visit(idx: Int, cur: DoubleArray) {
            if (idx == nR) {
                for (p in plans) {
                    val s = simulate(shot, cur, { g -> p[min(g, maxGaps - 1)] })
                    if (!s.ok) continue
                    sols++
                    val pn = planName(p, s.gapT.size)
                    planHits[pn] = (planHits[pn] ?: 0) + 1
                    val usedRails = (0 until max(1, s.gapT.size)).map { p[it] }.toSet()
                    if (usedRails.size == 1) single++
                    for (i in 0 until nR) if (i in usedRails) {
                        solRanges[i][0] = min(solRanges[i][0], cur[i])
                        solRanges[i][1] = max(solRanges[i][1], cur[i])
                    }
                    if (example == null) {
                        example = cur.copyOf() to s
                        exampleP = pn
                    }
                }
                return
            }
            for (v in grids[idx]) {
                cur[idx] = v
                visit(idx + 1, cur)
            }
        }
        visit(0, DoubleArray(nR))
        if (sols == 0) bad("找不到解") else {
            out += "  ✓ 存在解：网格 ${mm(step)} 下共 $sols 个（位置×切播顺序）组合能过"
            for ((k, v) in planHits) out += "    在播顺序 $k：$v 个组合"
            for (i in 0 until nR) if (solRanges[i][0] < 1e8) out += "    机位 ${shot.rails[i].id} 在解里的位置范围 ${f3(solRanges[i][0])}…${f3(solRanges[i][1])}"
            example?.let { (pos, s) ->
                out += "    例解：${pos.indices.joinToString { "${shot.rails[it].id}=${f3(pos[it])}" }}，顺序 $exampleP：${s.reason}，最终 λ=${f2(s.lam)}"
                s.log.forEach { out += "      · $it" }
                if (s.gapT.isNotEmpty()) out += "      · 缺口到达时刻 ${s.gapT.joinToString { f1(it) + "s" }}"
                if (s.gapT.size >= 2) out += "      · 两缺口之间的切播窗口 ≈ ${f1(s.gapT[1] - s.gapT[0] - Cfg.BORROW_T)} s"
            }
        }
        if (nR > 1) {
            if (single > 0) bad("存在只用一台机位的解（$single 个），切播不是必需的") else out += "  ✓ 只用一台机位过不去：必须切播"
        }
        // ---- visibility: every key moment (start, each lip P, each landing Q, the end) must be inside the on-air frame
        example?.let { (pos, sim) ->
            var hidden = 0
            for ((i, key) in sim.keys.withIndex()) {
                val (feet, l, ri) = key
                val cam = shot.rails[ri].cam(pos[ri])
                val head = feet + Vec(0.0, Cfg.MAN_H * l, 0.0)
                if (!cam.inFrame(feet, 4.0) || !cam.inFrame(head, 4.0)) {
                    if (i == 0) out += "    · 起点不在在播画面里（纸人从画外走进来，可以接受）"
                    else {
                        hidden++
                        out += "    ⚠ 机位 ${shot.rails[ri].id} 画面里看不全纸人：脚 $feet"
                    }
                }
            }
            if (hidden == 0) out += "  ✓ 例解里每个唇边、每个落点、终点处的纸人（脚和头）都在在播画面内"
            shot.kiss?.let { k -> if (!shot.rails[0].cam(pos[0]).inFrame(k.heroFeet() + Vec(0.0, Cfg.MAN_H * k.heroScale, 0.0), 4.0)) out += "    ⚠ 女主角头顶不在画面里" }
        }
        shot.kiss?.let { k ->
            val ks = shot.surfaces.first { it.kind == Kind.KISS }
            val feet = Vec(ks.endX(), ks.y, shot.startZ)
            val side = CamModel(k.sideCam, k.sideLook)
            val a = side.project(manLip(feet, 1.0))
            val b = side.project(k.heroLip)
            if (a == null || b == null || !side.inFrame(feet) || !side.inFrame(k.heroFeet())) bad("花絮机位拍不全两个人")
            else out += "  ✓ 花絮机位里两人嘴相距 ${f1(hypot(a[0] - b[0], a[1] - b[1]))} px（片场里相距 ${mm((manLip(feet, 1.0) - k.heroLip).len())}）"
        }
        out += if (ok) "  ✓ 镜头 ${shot.no} 自检通过" else "  ✗ 镜头 ${shot.no} 自检未通过"
        return Report(out, ok)
    }

    private fun pow(a: Int, b: Int): Int {
        var r = 1
        repeat(b) { r *= a }
        return r
    }
}

/**
 * The four shots. Geometry is DERIVED from the intended camera position (x*) so the seams are exact;
 * the self-test then re-finds everything by brute force.
 *
 * Seam formula (lips parallel to Z, rail at height yr): a camera at x = s sees the exit lip (xP, yP) line up with
 * the entry lip at height yQ when that lip sits at xQ = xP + (xP − s)(yP − yQ)/(yr − yP); λ = (yr − yQ)/(yr − yP);
 * the landing depth is zQ = zr + λ(zP − zr).
 */
object Shots {
    private fun landX(s: Double, yr: Double, xP: Double, yP: Double, yQ: Double) = xP + (xP - s) * (yP - yQ) / (yr - yP)

    private fun lam(yr: Double, yP: Double, yQ: Double) = (yr - yQ) / (yr - yP)

    private fun landZ(zr: Double, zP: Double, l: Double) = zr + l * (zP - zr)

    // ---------------------------------------------------------------- 1 一个缺口
    val shot1: Shot by lazy {
        val yr = 0.14
        val zr = 0.17
        val xP = -0.04
        val yP = 0.08
        val zP = 0.0
        val sStar = -0.13
        val yQ = 0.03
        val xQ = landX(sStar, yr, xP, yP, yQ)
        val l = lam(yr, yP, yQ)
        val zQ = landZ(zr, zP, l)
        Shot(
            1, "一个缺口", "一台机位。书堆和后面的低纸盒之间有一道真缝。把机位滑到画面里两段路接成一条，再开拍。",
            listOf(
                Surface("S1", "书堆", -0.27, xP, yP, -0.035, 0.035, color = "#8A9BB0"),
                Surface("S2", "低纸盒", xQ, 0.19, yQ, zQ - 0.045, zQ + 0.045, Kind.GOAL, color = "#C9A97A"),
            ),
            listOf(Rail('A', yr, zr, -0.22, 0.14, Vec(-0.125, 0.088, -0.125), 0.06)),
            "S1", -0.23, zP,
            listOf(Deco("终点×", Vec(0.16, yQ + 0.001, zQ), Vec(0.03, 0.002, 0.03), "#FFFFFF")),
            design = listOf("x*=${f3(sStar)} → 纸盒唇边 x=${f3(xQ)}、y=${f3(yQ)}，λ=${f2(l)}，落点 z=${f3(zQ)}"),
        )
    }

    // ---------------------------------------------------------------- 2 鼠洞
    val shot2: Shot by lazy {
        val yr = 0.14
        val zr = 0.17
        val xP = -0.08
        val yP = 0.06
        val zP = -0.02
        val sNear = 0.05
        val yF = 0.10
        val lF = lam(yr, yP, yF)
        val xF = landX(sNear, yr, xP, yP, yF)
        val zF = landZ(zr, zP, lF)
        val sFar = -0.17
        val yE = 0.015
        val lE = lam(yr, yP, yE)
        val xE = landX(sFar, yr, xP, yP, yE)
        val zE = landZ(zr, zP, lE)
        val face = 0.10
        Shot(
            2, "鼠洞：两种接法", "终点是纸箱上的矮鼠洞（4.5 cm），只有变小的纸人钻得进去。轨上有两处能接上。",
            listOf(
                Surface("S1", "书堆", -0.27, xP, yP, zP - 0.03, zP + 0.03, color = "#8A9BB0"),
                Surface("F", "近处高台", xF, face, yF, zF - 0.03, zF + 0.03, Kind.HOLE, color = "#B7C7A0"),
                Surface("E", "远处矮盒", xE, face, yE, zE - 0.04, zE + 0.04, Kind.HOLE, color = "#C9A97A"),
            ),
            listOf(Rail('A', yr, zr, -0.22, 0.12, Vec(0.03, 0.10, -0.18), -0.05)),
            "S1", -0.24, zP,
            listOf(
                Deco("鼠洞纸箱", Vec(0.16, 0.075, -0.03), Vec(0.12, 0.15, 0.30), "#D8C3A0"),
                Deco("鼠洞·高", Vec(face - 0.002, yF + 0.0225, zF), Vec(0.006, 0.045, 0.035), "#1A1A1A"),
                Deco("鼠洞·低", Vec(face - 0.002, yE + 0.0225, zE), Vec(0.006, 0.045, 0.035), "#1A1A1A"),
            ),
            design = listOf(
                "变小：x*=${f3(sNear)} → 近处高台唇边 x=${f3(xF)} y=${f3(yF)}，λ=${f2(lF)}，落点 z=${f3(zF)}",
                "变大：x*=${f3(sFar)} → 远处矮盒唇边 x=${f3(xE)} y=${f3(yE)}，λ=${f2(lE)}，落点 z=${f3(zE)}",
            ),
        )
    }

    // ---------------------------------------------------------------- 3 两缺口两机位
    val shot3: Shot by lazy {
        val yA = 0.14
        val zA = 0.17
        val yB = 0.19
        val zB = 0.12
        val xP1 = -0.12
        val y1 = 0.06
        val z1 = 0.0
        val a1 = -0.20
        val y2 = 0.036
        val l1 = lam(yA, y1, y2)
        val x2 = landX(a1, yA, xP1, y1, y2)
        val z2 = landZ(zA, z1, l1)
        // ~2.6 s of walking between the gaps (λ1 = 1.3 → 0.078 m/s), across a real ruler bridge (R1)
        val xP2 = x2 + 2.6 * Cfg.V0 * l1
        val b2 = 0.22
        val y3 = 0.0822
        val l2 = lam(yB, y2, y3)
        val x3 = landX(b2, yB, xP2, y2, y3)
        val z3 = landZ(zB, z2, l2)
        val yT = 0.01
        val lT = lam(yA, y2, yT)
        val xT = landX(a1, yA, xP2, y2, yT)
        val zT = landZ(zA, z2, lT)
        Shot(
            3, "两个缺口，两台机位", "A 管第一个缺口，可同一位置在第二个缺口会把纸人送到猫爪垫上；B 只接得上第二个。两缺口之间约 2.6 s。",
            listOf(
                Surface("S1", "书堆", -0.28, xP1, y1, -0.03, 0.03, color = "#8A9BB0"),
                Surface("S2a", "中间纸盒", x2, 0.0, y2, z2 - 0.04, z2 + 0.04, next = "S2b", color = "#C9A97A"),
                Surface("S2b", "尺子（真桥）", 0.0, 0.05, y2, z2 - 0.012, z2 + 0.012, next = "S2c", color = "#E8D27A", style = Style.RULER, enterable = false),
                Surface("S2c", "第二个纸盒", 0.05, xP2, y2, z2 - 0.03, z2 + 0.03, color = "#C9A97A"),
                Surface("S3", "终点台", x3, 0.235, y3, z3 - 0.03, z3 + 0.03, Kind.GOAL, color = "#B7C7A0"),
                Surface("T", "猫爪垫", xT, 0.29, yT, zT - 0.045, zT + 0.045, Kind.TRAP, color = "#E7A0B0", style = Style.MAT),
            ),
            listOf(
                Rail('A', yA, zA, -0.28, -0.02, Vec(-0.21, 0.057, -0.118), -0.12),
                Rail('B', yB, zB, 0.04, 0.28, Vec(0.102, 0.04, -0.111), 0.12),
            ),
            "S1", -0.26, z1,
            listOf(
                Deco("猫身", Vec(0.255, 0.04, -0.185), Vec(0.07, 0.07, 0.05), "#6B6B6B"),
                Deco("猫头", Vec(0.215, 0.085, -0.18), Vec(0.04, 0.035, 0.035), "#6B6B6B"),
                Deco("终点×", Vec(0.205, y3 + 0.001, z3), Vec(0.03, 0.002, 0.03), "#FFFFFF"),
            ),
            design = listOf(
                "缺口 1：A x*=${f3(a1)} → 中间纸盒唇边 x=${f3(x2)} y=${f3(y2)}，λ=${f2(l1)}，落点 z=${f3(z2)}",
                "缺口 2：B x*=${f3(b2)} → 终点台唇边 x=${f3(x3)} y=${f3(y3)}，λ=${f2(l2)}，落点 z=${f3(z3)}",
                "陷阱：A 仍在 x*=${f3(a1)} 时，缺口 2 接到猫爪垫 x=${f3(xT)} y=${f3(yT)}，λ=${f2(lT)}，落点 z=${f3(zT)}",
                "两缺口之间走 ${mm(xP2 - x2)}（含一把真尺子，R1），约 2.6 s",
            ),
        )
    }

    // ---------------------------------------------------------------- 4 借位吻
    val shot4: Shot by lazy {
        val yr = 0.06
        val zr = 0.17
        val sStar = -0.12
        val yK = 0.08
        val zK = 0.025
        val kissX = 0.0
        val k = 2.0
        val manLip = Vec(kissX, yK, zK) + Cfg.LIP
        val c = Vec(sStar, yr, zr)
        val heroLip = c + (manLip - c) * k
        val mid = (manLip + heroLip) * 0.5
        val side = Vec(0.265, 0.225, 0.12)
        val ks = KissSetup(heroLip, k, side, mid)
        val feet = ks.heroFeet()
        Shot(
            4, "借位吻", "女主角站在后面的钟楼上（她其实比纸人大一倍）。把机位滑到画面里两人的嘴对上，开拍，纸人走到吻位。",
            listOf(Surface("K", "吻台", -0.27, kissX, yK, zK - 0.025, zK + 0.025, Kind.KISS, color = "#8A9BB0")),
            listOf(Rail('A', yr, zr, -0.24, 0.10, Vec(-0.03, 0.133, -0.107), 0.02)),
            "K", -0.23, zK,
            listOf(
                Deco("钟楼", Vec(feet.x, feet.y / 2, feet.z), Vec(0.08, feet.y, 0.08), "#A88C7A"),
                Deco("吻位标记", Vec(kissX - 0.005, yK + 0.001, zK), Vec(0.025, 0.002, 0.025), "#FF6FA0"),
            ),
            kiss = ks,
            design = listOf(
                "x*=${f3(sStar)}：机位、纸人嘴 ${manLip}、女主角嘴 $heroLip 共线，女主角距离是 ${f1(k)} 倍、尺寸也是 ${f1(k)} 倍",
                "女主角脚在 $feet（钟楼高 ${mm(feet.y)}），两人嘴在片场里相距 ${mm((heroLip - manLip).len())}",
            ),
        )
    }

    val all: List<Shot> by lazy { listOf(shot1, shot2, shot3, shot4) }
}
