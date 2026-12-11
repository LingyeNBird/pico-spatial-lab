package com.pico.greyc2

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** What an island Volume needs to draw this frame (immutable snapshot, published by the master tick). */
class IslView(
    val active: Boolean,
    val sky: Sky,
    val days: Int,
    val riceStage: Int,
    val ripe: Boolean,
    val showRice: Boolean,
    val showPepper: Boolean,
    val pepperFrac: Double,
    val pepperDone: Boolean,
    val showBrocade: Boolean,
    val tier: Int,
    val broken: Boolean,
    val wish: Int, // 0 无 1 稻穗 2 辣椒+日 3 喜鹊
    val wishDone: Boolean,
    val dangerRing: Boolean,
    val other: Vec3?, // 另一座岛的 O，相对本岛 O（本岛本地坐标）
    val bridgeFrac: Double,
    val met: Boolean,
    val sinceMet: Double,
    val sinceRewind: Double,
    val night42: Boolean,
    val guardOn: Boolean, // 1-2：云锦守护生效
) {
    companion object {
        val EMPTY = IslView(false, Sky.NONE, 0, 0, false, false, false, 0.0, false, false, 0, false, 0, false, false, null, 0.0, false, 0.0, 99.0, false, false)
    }
}

/** What the sun Volume needs (sun position itself is [Game.sun]). */
class SunView(val needle: Array<Vec3?>, val needleBand: Array<Band>, val needleRed: BooleanArray, val hint: Boolean)

/**
 * Runtime. The rules run in exactly one Volume's SceneEvents.Update (the "master": 牛郎岛 if open, else 织女岛, else 太阳).
 * Gestures and panel buttons only enqueue work via [post]. Every Volume draws itself from the published snapshots.
 */
object Game {
    private val queue = ConcurrentLinkedQueue<() -> Unit>()

    fun post(cmd: () -> Unit) {
        queue.add(cmd)
    }

    const val SRC_A = 0
    const val SRC_B = 1
    const val SRC_SUN = 2
    private val SRC_CN = arrayOf("牛郎岛", "织女岛", "太阳窗口")

    // ---- published
    @Volatile var sun: Vec3 = C.SUN_START_11
        private set
    @Volatile var isl: Array<IslView> = arrayOf(IslView.EMPTY, IslView.EMPTY)
        private set
    @Volatile var sunView = SunView(arrayOf(null, null), arrayOf(Band.NIGHT, Band.NIGHT), booleanArrayOf(false, false), false)
        private set
    @Volatile var masterSrc = -1
        private set

    // ---- level
    var level = 1
        private set
    private val lv11 = Level11()
    private val lv12 = Level12()
    private val lv42 = Level42()
    private val trackers = arrayOf(SkyTracker(), SkyTracker())
    private val dayCount = arrayOf(DayCounter(), DayCounter())
    private val prevBand = arrayOfNulls<Band>(2)
    private var won = false
    private var wonAt = 0.0
    private var metAt = -1.0
    private var rewindAt = -99.0
    private var sinking = false
    private var sinkT = 0.0
    private var sinkFrom = Vec3.ZERO
    private var sunGone42 = false

    // ---- stats
    private var time = 0.0
    private var frameNo = 0L
    private var levelT0 = 0.0
    private var drags = 0
    private var windowMoves = 0
    private var lastBandSfx = -1.0

    // ---- drag
    private var dragging = false
    private var dragFrom = Vec3.ZERO
    private var dragT0 = 0.0
    private var dragBands = ""
    private var moved = 0.0
    private var lastDragAt = -1.0

    // ---- poses
    private val tSunA = PoseTrack("太阳↔牛郎岛")
    private val tSunB = PoseTrack("太阳↔织女岛")
    private val tAB = PoseTrack("牛郎岛↔织女岛")
    private var wasMoving = booleanArrayOf(false, false, false)
    private var lastPanel = 0.0
    private var lastFpsLog = 0.0
    private var lastSolve = -9.0
    private var solveText = ""

    // ---- per-source fps
    private val fpsN = IntArray(3)
    private val fpsT0 = LongArray(3)

    private fun st() = "t+%.1fs".format(time - levelT0)

    private fun sunAlive() = Hub.sunRoot != null && !sunGone42

    // ================================================================== frame entry (every Volume calls this)

    fun frame(src: Int, dt: Float) {
        val now = System.nanoTime()
        if (fpsT0[src] == 0L) fpsT0[src] = now
        fpsN[src]++
        val el = (now - fpsT0[src]) / 1e9
        if (el >= 1.0) {
            val f = (fpsN[src] / el).toFloat()
            if (src == SRC_SUN) Hub.fpsSun = f else Hub.fpsIsl[src] = f
            fpsN[src] = 0
            fpsT0[src] = now
        }
        val m = when {
            Hub.islandRoot[0] != null -> SRC_A
            Hub.islandRoot[1] != null -> SRC_B
            else -> SRC_SUN
        }
        if (m != masterSrc) {
            masterSrc = m
            GLog.i("规则改由「${SRC_CN[m]}」的 Update 驱动")
        }
        if (src != m) return
        try {
            tick(dt.toDouble().coerceIn(0.0, 0.1))
        } catch (t: Throwable) {
            GLog.e("tick", t)
        }
    }

    fun clearFps(src: Int) {
        fpsN[src] = 0
        fpsT0[src] = 0L
        if (src == SRC_SUN) Hub.fpsSun = 0f else Hub.fpsIsl[src] = 0f
    }

    // ================================================================== commands

    private var started = false

    fun onIslandBuilt(i: Int) =
        post {
            if (!started) {
                started = true
                loadLevel(1, "启动")
            } else if (level == 2 && i == 1) GLog.evt("${st()} 织女岛已打开，1-2 开始计算")
        }

    fun loadLevel(n: Int, why: String = "面板") {
        if (level != n || !won) {
            if (time - levelT0 > 0.5 && !won) GLog.evt("关卡 ${title(level)} 中途离开（$why），已玩 %.1f s".format(time - levelT0))
        }
        level = n
        won = false
        metAt = -1.0
        rewindAt = -99.0
        lv11.reset()
        lv12.reset()
        lv42.reset()
        for (i in 0..1) {
            trackers[i].reset()
            dayCount[i].reset()
            prevBand[i] = null
        }
        levelT0 = time
        drags = 0
        windowMoves = 0
        sinking = false
        sunGone42 = false
        when (n) {
            1 -> {
                sun = C.SUN_START_11
                Hub.ui {
                    Hub.wantSun = true
                    Hub.wantA = true
                }
            }
            2 -> {
                sun = C.SUN_START_12
                Hub.ui {
                    Hub.wantSun = true
                    Hub.wantA = true
                    Hub.wantB = true
                }
            }
            3 -> {
                Hub.ui {
                    Hub.wantA = true
                    Hub.wantB = true
                }
                if (Hub.sunRoot != null) {
                    sinking = true
                    sinkT = 0.0
                    sinkFrom = sun
                    Sfx.play("sunset")
                    GLog.evt("七夕：太阳落山（太阳窗口会自己关闭）")
                } else {
                    sunGone42 = true
                }
            }
        }
        Sfx.play("start", 0.6f)
        Hub.ui {
            Hub.levelNo = n
            Hub.levelTitle = title(n)
            Hub.won = false
        }
        GLog.evt("══ 关卡 ${title(n)} 开始（$why）。太阳 ${sun.cm()} cm")
    }

    fun title(n: Int) =
        when (n) {
            1 -> "1-1 搓日"
            2 -> "1-2 天上人间"
            else -> "4-2 鹊桥"
        }

    fun reset() = loadLevel(level, "按重置")

    fun dragStart() {
        if (sinking || (level == 3 && !sunAlive())) {
            Sfx.play("deny")
            GLog.evt("${st()} 拖太阳被拒：太阳在落山")
            return
        }
        dragging = true
        dragFrom = sun
        dragT0 = time
        moved = 0.0
        drags++
        dragBands = bandsLine()
        lastDragAt = time
    }

    fun dragDelta(dx: Double, dy: Double, dz: Double) {
        if (!dragging) return
        val g = Exp.dragGain.toDouble()
        val zMax = if (Exp.zDrag) C.SUN_Z else 0.0
        val n = Vec3((sun.x + dx * g).coerceIn(-C.SUN_X, C.SUN_X), (sun.y + dy * g).coerceIn(-C.SUN_Y, C.SUN_Y), (sun.z + dz * g).coerceIn(-zMax, zMax))
        moved += (n - sun).len()
        sun = n
    }

    fun dragEnd(cancel: Boolean) {
        if (!dragging) return
        dragging = false
        Sfx.hum(0f)
        lastDragAt = time
        GLog.evt("${st()} 拖太阳 #$drags${if (cancel) "（取消）" else ""}：${dragFrom.cm()} → ${sun.cm()} cm，用时 %.2f s；时辰 $dragBands → ${bandsLine()}".format(time - dragT0))
    }

    private fun bandsLine() = (0..1).filter { Hub.islandRoot[it] != null }.joinToString("，") { "${Hub.ISL_CN[it]}${trackers[it].sky.band.cn}" }

    // ================================================================== tick (master only)

    private var lastSunPos = Vec3.ZERO

    private fun tick(dt: Double) {
        time += dt
        frameNo++
        while (true) {
            val c = queue.poll() ?: break
            guard("cmd") { c() }
        }

        // ---- 4-2 sunset
        if (sinking) {
            sinkT += dt
            val u = (sinkT / 1.5).coerceIn(0.0, 1.0)
            val k = u * u * (3 - 2 * u)
            sun = Vec3(sinkFrom.x * (1 - k), sinkFrom.y + (-C.SUN_Y - sinkFrom.y) * k, 0.0)
            if (sinkT >= 1.9) {
                sinking = false
                sunGone42 = true
                Hub.ui { Hub.wantSun = false }
                GLog.evt("${st()} 太阳窗口关闭（落山）：两座岛都入夜")
            }
        }

        // ---- drag hum
        if (dragging) {
            val sp = (sun - lastSunPos).len() / max(dt, 1e-3)
            Sfx.hum((sp / 0.5).toFloat().coerceIn(0.05f, 1f))
        }
        lastSunPos = sun

        // ---- skies
        val sr = Hub.sunRoot
        val roots = arrayOf(Hub.islandRoot[0], Hub.islandRoot[1])
        val skies = Array(2) { Sky.NONE }
        for (i in 0..1) {
            val ir = roots[i]
            if (ir == null) {
                trackers[i].reset()
                prevBand[i] = null
                continue
            }
            val v = if (sr != null && sunAlive()) guard("sun→岛") { sr.convertPositionTo(sun.v3(), ir).d() - C.O_LOCAL } else null
            skies[i] = trackers[i].update(v)
            val b = skies[i].band
            val pb = prevBand[i]
            if (pb != null && pb != b) onBand(i, pb, b, skies[i])
            prevBand[i] = b
            dayCount[i].update(b)
        }

        // ---- window poses
        samplePoses(sr, roots[0], roots[1])

        // ---- other island (for 4-2 + facing)
        var vAB: Vec3? = null
        var vBA: Vec3? = null
        val a = roots[0]
        val b = roots[1]
        if (a != null && b != null) {
            vAB = guard("B→A") { b.convertPositionTo(C.O_LOCAL.v3(), a).d() - C.O_LOCAL }
            vBA = guard("A→B") { a.convertPositionTo(C.O_LOCAL.v3(), b).d() - C.O_LOCAL }
        }

        // ---- level rules
        val evs = ArrayList<Ev>()
        if (!won) {
            when (level) {
                1 -> if (a != null) evs += lv11.step(skies[0])
                2 -> if (a != null && b != null && sr != null) evs += lv12.step(skies[0], skies[1], dt)
                3 -> if (a != null && b != null) evs += lv42.step(skies[0].dark, skies[1].dark, vAB?.len(), vAB?.y)
            }
        }
        for (e in evs) onEvent(e)

        // ---- hint arrow (1-1: nobody has touched the sun for 5 s)
        val hint = level == 1 && !won && drags == 0 && time - levelT0 > 5.0

        // ---- publish
        val dAB = vAB?.len()
        val l42 = level == 3
        val views =
            Array(2) { i ->
                val sky = skies[i]
                val other = if (i == 0) vAB else vBA
                val dark = sky.dark
                IslView(
                    active = roots[i] != null,
                    sky = sky,
                    days = dayCount[i].days,
                    riceStage = if (level == 1) lv11.stage else 3,
                    ripe = level != 1 || lv11.ripe,
                    showRice = i == 0,
                    showPepper = i == 0 && level == 2,
                    pepperFrac = lv12.pepperFrac,
                    pepperDone = level == 2 && lv12.phase == Level12.Phase.WON,
                    showBrocade = i == 1,
                    tier = if (level == 2) lv12.tier else 0,
                    broken = level == 2 && lv12.phase == Level12.Phase.BROKEN,
                    wish = if (i == 0) (when (level) { 1 -> 1; 2 -> 2; else -> 3 }) else (if (level == 3) 3 else 0),
                    wishDone = won,
                    dangerRing = i == 1 && level == 2 && lv12.fails >= 2,
                    other = other,
                    bridgeFrac = if (l42) lv42.bridgeFrac(dark, dAB) else 0.0,
                    met = l42 && lv42.st == Level42.St.MET,
                    sinceMet = if (metAt >= 0) time - metAt else 0.0,
                    sinceRewind = time - rewindAt,
                    night42 = l42,
                    guardOn = i == 1 && level == 2,
                )
            }
        isl = views

        // needles (sun-local direction toward each island O)
        val nd = arrayOfNulls<Vec3>(2)
        for (i in 0..1) {
            val ir = roots[i] ?: continue
            if (sr == null) continue
            nd[i] = guard("岛→sun") { ir.convertPositionTo(C.O_LOCAL.v3(), sr).d() - sun }
        }
        val red = booleanArrayOf(false, level == 2 && skies[1].bask)
        sunView = SunView(nd, arrayOf(skies[0].band, skies[1].band), red, hint)

        // ---- panel (5 Hz)
        if (time - lastPanel >= 0.2) {
            lastPanel = time
            publishPanel(skies, sr, a, b, vAB)
        }
    }

    private fun onBand(i: Int, from: Band, to: Band, s: Sky) {
        val what =
            when {
                from == Band.NIGHT && to == Band.DUSK -> "（日出）"
                from.ordinal >= Band.DAY.ordinal && to == Band.DUSK -> "（日落）"
                else -> ""
            }
        GLog.evt("${st()} ${Hub.ISL_CN[i]} 时辰 ${from.cn} → ${to.cn}$what  仰角 %.1f°".format(s.e))
        if (time - lastBandSfx > 0.12) {
            lastBandSfx = time
            when {
                from == Band.NIGHT && to == Band.DUSK -> Sfx.play("sunrise", 0.8f)
                else ->
                    when (to) {
                        Band.NIGHT -> Sfx.play("night", 0.5f)
                        Band.DUSK -> Sfx.play("dusk", 0.5f)
                        Band.DAY -> Sfx.play("day", 0.5f)
                        Band.NOON -> Sfx.play("noon", 0.6f)
                    }
            }
        }
    }

    private fun onEvent(e: Ev) {
        GLog.evt("${st()} ${e.msg}")
        when (e.k) {
            K.DAY -> Sfx.play("grow")
            K.RICE_RIPE -> Sfx.play("ripe")
            K.PEPPER_DONE -> Sfx.play("pepper")
            K.FADE -> Sfx.play("fade", 0.8f)
            K.BROKEN, K.FAIL_FADED -> {
                Sfx.play("broken")
                GLog.evt("${st()} 失败 #${lv12.fails}：1.5 s 后时光倒流")
            }
            K.REWIND -> {
                Sfx.play("rewind")
                rewindAt = time
            }
            K.BRIDGE_HALF -> Sfx.play("bridge")
            K.BRIDGE_RETRACT -> Sfx.play("deny", 0.5f)
            K.MEET -> {
                Sfx.play("meet")
                metAt = time
            }
            K.WIN -> {
                won = true
                wonAt = time
                Hub.ui { Hub.won = true }
                val extra = if (level == 2) "，失败 ${lv12.fails} 次" else ""
                GLog.ok("★ ${title(level)} 过关！用时 %.1f s，拖太阳 $drags 次，检测到窗口移动 $windowMoves 段$extra".format(time - levelT0))
            }
        }
    }

    // ================================================================== window poses

    private fun rel(x: Entity, frameOf: Entity): Pair<Vec3, DoubleArray>? =
        guard("位姿") {
            val p = x.convertPositionTo(Vector3.ZERO, frameOf).d()
            val q = x.convertRotationTo(Quat.identity(), frameOf)
            p to doubleArrayOf(q.x.toDouble(), q.y.toDouble(), q.z.toDouble(), q.w.toDouble())
        }

    private fun samplePoses(sr: Entity?, a: Entity?, b: Entity?) {
        val tracks = arrayOf(tSunA, tSunB, tAB)
        val pairs = arrayOf(sr to a, sr to b, a to b)
        for (k in 0..2) {
            val (f, x) = pairs[k]
            val tr = tracks[k]
            if (f == null || x == null) {
                tr.reset()
                continue
            }
            val r = rel(x, f) ?: continue
            // A↔B is redundant while the sun window is open: keep it quiet then (stats still shown on the panel)
            val loud = k < 2 || sr == null
            tr.sample(time, frameNo, r.first, r.second, { if (loud) GLog.pose(it) }, { if (loud) GLog.cat(it) })
        }
        // who moved? one log line per movement start
        val mv = BooleanArray(3) { tracks[it].moving }
        val started = (0..2).any { mv[it] && !wasMoving[it] }
        if (started) {
            val who =
                when {
                    sr == null -> "某座岛（太阳窗口已关）"
                    mv[0] && mv[1] && !mv[2] -> "太阳窗口"
                    mv[0] && mv[1] && mv[2] -> "不止一个窗口"
                    mv[0] -> "牛郎岛"
                    mv[1] -> "织女岛"
                    else -> "某座岛"
                }
            windowMoves++
            val where = (0..1).filter { mv[it] }.joinToString("；") { "${tracks[it].name} ${tracks[it].current.cm()} cm" }
            GLog.evt("${st()} 检测到窗口开始移动：$who${if (where.isNotEmpty()) "（$where）" else ""}")
        }
        for (k in 0..2) wasMoving[k] = mv[k]
    }

    // ================================================================== panel text

    private fun publishPanel(skies: Array<Sky>, sr: Entity?, a: Entity?, b: Entity?, vAB: Vec3?) {
        val dbg = Exp.debugNums
        val sb = StringBuilder()
        for (i in 0..1) {
            if (Hub.islandRoot[i] == null) continue
            val s = skies[i]
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(Hub.ISL_CN[i]).append("：")
            if (!s.has) sb.append("无日（太阳窗口不在）→ 夜")
            else sb.append("仰角 %+.1f°，时辰 %s".format(s.e, s.band.cn))
            sb.append("｜过了 ${dayCount[i].days} 天")
            if (dbg && s.has) sb.append("｜距 %.2f m（%s）方位 %.0f°%s%s".format(s.d, s.dist.cn, s.az, if (s.bask) "｜晒" else "", if (s.scorch) "｜烈" else ""))
        }
        val islandText = sb.toString().ifEmpty { "（岛窗口还没打开）" }

        val st =
            buildString {
                append(title(level)).append("｜")
                if (won) append("过关！用时 %.1f s".format(wonAt - levelT0))
                else {
                    append("进行中 %.0f s".format(time - levelT0))
                    when (level) {
                        1 -> append("｜稻子 ${lv11.stage}/3")
                        2 -> {
                            if (b == null) append("｜等织女岛打开")
                            else {
                                append("｜失败 ${lv12.fails} 次")
                                if (lv12.phase == Level12.Phase.BROKEN) append("｜倒流中…")
                            }
                        }
                        3 -> append(if (sinking) "｜太阳落山中" else "｜${lv42.st.cnName()}")
                    }
                }
                append("｜拖太阳 $drags 次｜窗口移动 $windowMoves 段")
            }

        val lay =
            buildString {
                append("实测窗口中心（相对太阳窗口中心，cm，x 右 y 上 z 向你）：")
                if (sr == null) append("太阳窗口已关闭")
                if (sr != null && a != null) append("\n牛郎岛 ${tSunA.current.cm()}")
                if (sr != null && b != null) append("\n织女岛 ${tSunB.current.cm()}")
                if (vAB != null) append("\n两岛岛面中心相距 %.1f cm，高差 %+.1f cm（织女岛 − 牛郎岛）".format(vAB.len() * 100, vAB.y * 100))
                if (sr != null && a != null && level <= 2 && abs(tSunA.current.y) > 0.05)
                    append("\n⚠（给测试者）牛郎岛中心比太阳窗口中心${if (tSunA.current.y > 0) "高" else "低"} %.0f cm：设计按等高摆放，先把牛郎岛拖到和太阳窗口中心大致等高".format(abs(tSunA.current.y) * 100))
            }

        if (dbg) {
            if (level == 2 && sr != null && a != null && b != null && time - lastSolve > 1.0) {
                lastSolve = time
                val mA = affine(sr, a)
                val mB = affine(sr, b)
                solveText =
                    if (mA != null && mB != null) {
                        val z = Robot.zone12(mA, mB, step = 0.005)
                        "当前布局：A 烈区 %.1f cm²；可解区 %.1f cm²（最坏滞回 %.1f cm²）%s".format(z.scorchA, z.solvable, z.robust, z.bestPoint?.let { "；建议太阳停在 ${it.cm()} cm" } ?: "")
                    } else ""
            }
            val d =
                buildString {
                    append("太阳 ${sun.cm()} cm")
                    if (level == 2) append("｜辣椒 烈 %.2f / %.1f s｜云锦 晒 %.2f / %.1f s（第 ${lv12.tier} 档）".format(lv12.pepperT, C.PEPPER_NEED, lv12.brocadeT, C.BROCADE_BREAK))
                    if (level == 3 && vAB != null) append("｜鹊桥：d %.2f m（<%.2f 伸桥，<%.2f 相会），|Δy| %.2f（<%.2f）".format(vAB.len(), C.BRIDGE_D, C.MEET_D, abs(vAB.y), C.BRIDGE_DY))
                    if (level == 2 && solveText.isNotEmpty()) append("\n").append(solveText)
                }
            Hub.ui { Hub.debugText = d }
        }

        val pose =
            buildString {
                append("窗口相对位姿更新统计（每帧读取 convertPositionTo / convertRotationTo）：")
                for (t in arrayOf(tSunA, tSunB, tAB)) {
                    if (t.secFrames == 0 && !t.moving && t.lastSummary.isEmpty()) continue
                    append("\n").append(t.line())
                    if (t.lastSummary.isNotEmpty()) append("\n   上一段：").append(t.lastSummary.substringAfter("一段移动："))
                }
            }
        if (time - lastFpsLog >= 5.0) {
            lastFpsLog = time
            GLog.cat("FPS t=%.1f sun=%.1f A=%.1f B=%.1f panel=%.1f master=%d".format(time, Hub.fpsSun, Hub.fpsIsl[0], Hub.fpsIsl[1], Hub.panelFps, masterSrc))
        }
        val fps = "帧率：太阳窗口 %.0f｜牛郎岛 %.0f｜织女岛 %.0f｜面板 %.0f（规则由 %s 驱动）".format(Hub.fpsSun, Hub.fpsIsl[0], Hub.fpsIsl[1], Hub.panelFps, SRC_CN.getOrElse(masterSrc) { "?" })
        Hub.ui {
            Hub.islandText = islandText
            Hub.status = st
            Hub.layoutText = lay
            Hub.poseText = pose
            Hub.fpsText = fps
        }
    }

    private fun Level42.St.cnName() =
        when (this) {
            Level42.St.NONE -> "两岛还没搭桥"
            Level42.St.HALF -> "半座桥已伸出"
            Level42.St.MET -> "相会"
        }

    /** Sun-Volume-local → island-local rigid map, measured from 4 point conversions. */
    private fun affine(sr: Entity, ir: Entity): Affine? =
        guard("affine") {
            val t = sr.convertPositionTo(Vector3.ZERO, ir).d()
            val x = sr.convertPositionTo(Vector3(1f, 0f, 0f), ir).d() - t
            val y = sr.convertPositionTo(Vector3(0f, 1f, 0f), ir).d() - t
            val z = sr.convertPositionTo(Vector3(0f, 0f, 1f), ir).d() - t
            Affine(t, x, y, z)
        }

    @Suppress("unused")
    private fun clamp01(x: Double) = min(1.0, max(0.0, x))
}
