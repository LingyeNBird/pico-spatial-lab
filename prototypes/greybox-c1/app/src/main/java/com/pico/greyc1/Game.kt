package com.pico.greyc1

import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Runtime of the greybox. Everything runs on the set Volume's SceneEvents.Update; gestures, monitor taps and
 * panel buttons only enqueue work via [post].
 */
object Game {
    private val queue = ConcurrentLinkedQueue<() -> Unit>()

    fun post(cmd: () -> Unit) {
        queue.add(cmd)
    }

    enum class Phase { SETUP, TAKE, RESULT }

    enum class M { IDLE, WALK, BORROW, TIPTOE, FALL, BUMP, SWAT, POUT, KISS, NG_HOLD, DONE }

    var shot: Shot = Shots.shot1
        private set
    private val pos = DoubleArray(2)
    private val raw = DoubleArray(2)
    private val snapIdx = intArrayOf(-1, -1)
    private var snaps: List<List<SnapPoint>> = listOf(emptyList(), emptyList())
    private var onAir = 0
    private var onAirAtTake = 0
    private var phase = Phase.SETUP

    // ---- paper man
    private var m = M.IDLE
    private var mT = 0.0
    private var surf: Surface = shot.surfaces[0]
    private var mx = 0.0
    private var mz = 0.0
    private var lam = 1.0
    private var feet = Vec(0.0, 0.0, 0.0)
    private var scale = 1.0
    private var roll = 0.0
    private var seenR1 = false

    // ---- borrow in flight
    private var bP = Vec(0.0, 0.0, 0.0)
    private var bC = Vec(0.0, 0.0, 0.0)
    private var bQ = Vec(0.0, 0.0, 0.0)
    private var bLam = 1.0
    private var bLam0 = 1.0
    private var bTarget: Surface? = null
    private var bDur = Cfg.BORROW_T
    private var bSlow = false
    private var ghostT = 0.0
    private var unfreezeAt = -1.0
    private var fallFrom = Vec(0.0, 0.0, 0.0)

    // ---- time & stats (per shot)
    private var time = 0.0
    private var shotT0 = 0.0
    private var attempts = 0
    private var firstBorrowAt = -1.0
    private var borrowsThisShot = 0
    private var switches = 0
    private var switchesInTake = 0
    private var drags = 0
    private var ngs = 0
    private var gapNo = 0

    // ---- drag
    private var dragRail = -1
    private var dragFrom = 0.0
    private val flash = DoubleArray(2)
    private val flashColor = arrayOf("#FFE14D", "#FFE14D")

    private val shownHandle = arrayOf("", "")
    private var shownTally = -1
    private var shownSeam = ""

    private var fpsEma = 0.0
    private var readT = 0.0
    private var ready = false

    private fun st() = "t+${f1(time - shotT0)}s"

    private fun cam(i: Int) = shot.rails[i].cam(pos[i])

    // ================================================================== lifecycle

    fun onSetBuilt() {
        ready = true
        shownHandle[0] = ""
        shownHandle[1] = ""
        shownTally = -1
        shownSeam = ""
        loadShot(shot.no, "片场打开")
    }

    fun onSetClosed() {
        ready = false
        queue.clear()
        dragRail = -1
    }

    fun loadShot(no: Int, why: String = "面板") {
        val s = Shots.all.getOrNull(no - 1) ?: return
        if (phase == Phase.TAKE) GLog.evt("镜头 ${shot.no} 中途离开（$why）")
        shot = s
        if (!ready) return
        SetScene.buildProps(s)
        for (i in s.rails.indices) {
            pos[i] = s.rails[i].def
            raw[i] = pos[i]
            snapIdx[i] = -1
        }
        snaps = s.rails.map { Rules.snapTargets(s, it) }
        onAir = 0
        Hub.pgm = 0
        Hub.pvw = if (s.rails.size > 1) 1 else -1
        applyCaptureRates()
        Hub.setCapture(2, s.kiss != null, 0.2f)
        shotT0 = time
        attempts = 0
        firstBorrowAt = -1.0
        borrowsThisShot = 0
        switches = 0
        switchesInTake = 0
        drags = 0
        ngs = 0
        resetMan()
        phase = Phase.SETUP
        Hub.ui {
            Hub.shotNo = s.no
            Hub.shotBrief = s.brief
            Hub.stamp = ""
            Hub.lookHint = false
        }
        GLog.evt("══ 镜头 ${s.no}《${s.title}》开始（$why）。机位默认位置 ${s.rails.joinToString { "${it.id}=${mm(it.def)}" }}；吸附点 ${snaps.flatten().size} 个")
        snaps.flatten().forEach { GLog.cat("吸附点 ${it.rail}@${mm(it.s)}：${it.label}（λ=${f2(it.lam)}）") }
    }

    private fun resetMan() {
        surf = shot.surf(shot.start)
        mx = shot.startX
        mz = shot.startZ
        lam = 1.0
        m = M.IDLE
        mT = 0.0
        gapNo = 0
        seenR1 = false
        roll = 0.0
        if (Hub.darken || unfreezeAt >= 0) applyCaptureRates() // a reset in the middle of the slow-mo borrow
        unfreezeAt = -1.0
        Hub.darken = false
        Hub.ui { Hub.lookHint = false }
        for (g in SetScene.ghosts) {
            g.on = false
            g.e.enabled = false
        }
    }

    // ================================================================== commands

    fun slate() {
        if (!ready) return
        when (phase) {
            Phase.TAKE -> GLog.i("开拍中，场记板无效")
            Phase.RESULT -> GLog.i("这条已经过了：按「重置」再拍，或换镜头")
            Phase.SETUP -> {
                phase = Phase.TAKE
                attempts++
                onAirAtTake = onAir
                m = M.WALK
                mT = 0.0
                Sfx.play("slate")
                GLog.evt("${st()} 开拍（第 $attempts 次）在播 ${shot.rails[onAir].id}；机位 ${shot.rails.indices.joinToString { "${shot.rails[it].id}=${mm(pos[it])}${if (snapIdx[it] >= 0) "[吸附]" else ""}" }}")
            }
        }
    }

    fun reset(why: String = "按重置") {
        if (!ready) return
        if (phase == Phase.TAKE) GLog.evt("${st()} 中途重置（$why）")
        resetMan()
        if (phase == Phase.TAKE || onAir == 2) setOnAir(if (onAir == 2) 0 else onAirAtTake, null)
        phase = Phase.SETUP
        Hub.ui {
            Hub.stamp = ""
            Hub.lookHint = false
        }
    }

    fun onTap(name: String) {
        when {
            name.startsWith("CamBody_") || name.startsWith("Handle_") -> {
                val i = "AB".indexOf(name.last())
                if (i < 0 || i >= shot.rails.size) return
                if (i == onAir) GLog.i("捏了在播机位 ${shot.rails[i].id}（已经在播）") else switchTo(i, "捏片场里的机位 ${shot.rails[i].id}")
            }
            name == "ManHit" -> {
                GLog.evt("${st()} 捏了纸人（没有作用，记录好奇心）")
                if (m == M.IDLE) roll = 12.0
            }
        }
    }

    fun switchToPvw(why: String) {
        if (shot.rails.size < 2) {
            GLog.i("这个镜头只有一台机位，没有 PVW")
            return
        }
        switchTo(1 - onAir, why)
    }

    private fun switchTo(i: Int, why: String) {
        if (onAir == 2) return // 花絮机位在播（镜头 4 结尾），不切
        if (i == onAir) return
        val from = onAir
        setOnAir(i, why)
        switches++
        if (phase == Phase.TAKE) switchesInTake++
        val where = if (phase == Phase.TAKE) "开拍中，纸人在${surf.name} x=${mm(mx)}，状态 $m" else "开拍前"
        GLog.evt("${st()} 切播 ${shot.rails[from].id}→${shot.rails[i].id}（$why；$where）")
    }

    private fun setOnAir(i: Int, why: String?) {
        if (i == onAir) return
        onAir = i
        Hub.pgm = i
        Hub.pvw = if (shot.rails.size > 1 && i < 2) 1 - i else -1
        applyCaptureRates()
        if (why != null) Sfx.play("pa")
    }

    fun reapplyRates() = applyCaptureRates()

    fun recomputeSnaps() {
        snaps = shot.rails.map { Rules.snapTargets(shot, it) }
        for (i in shot.rails.indices) snapIdx[i] = -1
        GLog.i("吸附点已按容差 ${Cfg.tolPx.toInt()} px 重算：${snaps.flatten().joinToString { "${it.rail}@${mm(it.s)}" }}")
    }

    private fun applyCaptureRates() {
        for (i in shot.rails.indices) {
            val live = i == onAir || !Exp.pvwLowFps
            Hub.setCapture(i, true, if (live) 0f else 0.1f)
        }
        if (shot.rails.size < 2) Hub.setCapture(1, false, 0f)
    }

    // ---- drag
    fun dragStart(name: String) {
        if (!ready || !name.startsWith("Handle_")) return
        val i = "AB".indexOf(name.last())
        if (i < 0 || i >= shot.rails.size) return
        if (phase == Phase.TAKE && i == onAir && !Exp.dragOnAir) {
            dragRail = -1
            flash[i] = 0.5
            flashColor[i] = "#FF4040"
            Sfx.play("deny", SetScene.emitter)
            GLog.evt("${st()} 拖动被拒：开拍后在播机位 ${shot.rails[i].id} 锁定（实验开关可放开）")
            return
        }
        dragRail = i
        dragFrom = pos[i]
        raw[i] = pos[i]
        drags++
        GLog.evt("${st()} 拖动开始 机位 ${shot.rails[i].id} @${mm(pos[i])}${if (phase == Phase.TAKE) "（开拍中${if (i == onAir) "，在播" else "，不在播"}）" else ""}")
    }

    fun dragDelta(dxMeters: Double) {
        val i = dragRail
        if (i < 0) return
        val r = shot.rails[i]
        raw[i] = (raw[i] + dxMeters * Exp.dragGain).coerceIn(r.xMin, r.xMax)
        applySnap(i)
    }

    private fun applySnap(i: Int) {
        val sp = snaps[i]
        if (!Exp.snap) {
            pos[i] = raw[i]
            snapIdx[i] = -1
            return
        }
        val cur = snapIdx[i]
        if (cur >= 0 && cur < sp.size && abs(raw[i] - sp[cur].s) <= Cfg.SNAP_RELEASE) {
            pos[i] = sp[cur].s
            return
        }
        snapIdx[i] = -1
        pos[i] = raw[i]
        for ((k, p) in sp.withIndex()) {
            if (abs(raw[i] - p.s) < Cfg.SNAP_CAPTURE) {
                snapIdx[i] = k
                pos[i] = p.s
                flash[i] = 0.35
                flashColor[i] = "#FFE14D"
                Sfx.play("ka", SetScene.emitter)
                break
            }
        }
    }

    fun dragEnd(cancel: Boolean) {
        val i = dragRail
        if (i < 0) return
        dragRail = -1
        val sp = snapIdx[i].takeIf { it >= 0 }?.let { snaps[i].getOrNull(it) }
        val gap = gapInfo(i)
        val k = snapIdx[i]
        GLog.evt("${st()} 拖动结束 机位 ${shot.rails[i].id}：${mm(dragFrom)}→${mm(pos[i])}${if (cancel) "（取消）" else ""}，${if (sp != null) "吸附在 ${shot.rails[i].id}${k + 1} 号点" else "未吸附"}${if (Exp.debugNums) "；$gap" else ""}")
        GLog.cat("拖动结束详情 机位 ${shot.rails[i].id}@${mm(pos[i])}：${sp?.label ?: "未吸附"}；$gap")
    }

    /** Readable state of the upcoming gap for rail [i] (used in logs / debug readout). */
    private fun gapInfo(i: Int): String {
        val cam = cam(i)
        if (shot.kiss != null) {
            val ks = shot.surfaces.first { it.kind == Kind.KISS }
            val e = Rules.kissErr(shot, cam, Vec(ks.endX(), ks.y, shot.startZ), 1.0)
            return "吻位误差 ${f1(e)} px${if (e <= Cfg.KISS_TOL_PX) "（对上）" else ""}"
        }
        val ex = upcomingExit() ?: return "当前没有缺口"
        val a = Rules.nearest(shot, cam, ex, Vec(ex.x1, ex.y, mz)) ?: return "缺口：画面里找不到候选"
        return "当前缺口（${ex.name}尽头）最近候选 ${a.target.name} 误差 ${f1(a.errPx)} px${if (a.errPx <= Cfg.tolPx) "（接上，λ=${f2(a.lam)}）" else ""}"
    }

    /** The surface whose exit lip is the next gap (follows R1 bridges). */
    private fun upcomingExit(): Surface? {
        var s = surf
        var n = 0
        while (s.next != null && n++ < 6) s = shot.surf(s.next!!)
        return if (s.kind == Kind.NORMAL) s else null
    }

    // ================================================================== tick

    fun tick(dtRaw: Float) {
        val dt = dtRaw.toDouble().coerceIn(0.0, 0.05)
        if (dtRaw > 0f) fpsEma = if (fpsEma == 0.0) 1.0 / dtRaw else fpsEma * 0.95 + (1.0 / dtRaw) * 0.05
        Hub.setFps = fpsEma.toFloat()
        var n = 0
        while (n++ < 200) {
            val c = queue.poll() ?: break
            guard("cmd") { c() }
        }
        if (!ready || SetScene.root == null) return
        time += dt
        stepMan(dt)
        if (unfreezeAt in 0.0..time) {
            unfreezeAt = -1.0
            Hub.darken = false
            applyCaptureRates()
            Hub.ui { Hub.lookHint = false }
        }
        visuals(dt)
        readT -= dt
        if (readT <= 0) {
            readT = 0.25
            readouts()
        }
    }

    // ------------------------------------------------------------------ man state machine
    private fun stepMan(dt: Double) {
        mT += dt
        when (m) {
            M.IDLE -> {
                feet = Vec(mx, surf.y, mz)
                scale = lam
                roll *= 0.9
                roll += 3.0 * sin(time * 2.0) * dt * 4
            }
            M.WALK -> {
                mx += Cfg.V0 * lam * dt
                val end = surf.endX()
                if (mx >= end) {
                    mx = end
                    feet = Vec(mx, surf.y, mz)
                    atEnd()
                } else feet = Vec(mx, surf.y, mz)
                scale = lam
                roll = 5.0 * sin(time * 14.0)
            }
            M.BORROW -> {
                val e = smooth(mT / bDur)
                val k = 1 + (bLam - 1) * e
                feet = bC + (bP - bC) * k
                scale = bLam0 * k
                roll = 0.0
                if (bSlow) {
                    ghostT -= dt
                    if (ghostT <= 0) {
                        ghostT = 0.1
                        spawnGhost(feet, scale, 1.4)
                    }
                }
                if (mT >= bDur) land()
            }
            M.TIPTOE -> {
                roll = 12.0 * sin(mT * 22.0)
                feet = Vec(mx, surf.y + 0.004 * lam * abs(sin(mT * 11.0)), mz)
                // grace period: a cut to a camera that has the seam still saves the take
                val b = tryBorrow()
                if (b != null) {
                    GLog.evt("${st()} 踮脚宽限期内救回（在播 ${shot.rails[onAir].id}）")
                    startBorrow(b)
                } else if (mT >= Cfg.TIPTOE_T) {
                    m = M.FALL
                    mT = 0.0
                    fallFrom = feet
                    Sfx.play("fall", SetScene.emitter)
                }
            }
            M.FALL -> {
                val t = (mT / Cfg.FALL_T).coerceAtMost(1.0)
                val drop = fallFrom.y * (t * t * 0.6 + t * 0.4)
                feet = Vec(fallFrom.x + 0.02 * lam * sin(t * PI * 3) + 0.01 * t, fallFrom.y - drop, fallFrom.z)
                roll = 70.0 * sin(t * PI * 4) + 80 * t
                if (mT >= Cfg.FALL_T) ng("缺口 $gapNo 画面里没接上，纸人掉下去")
            }
            M.BUMP -> {
                val t = (mT / 0.5).coerceAtMost(1.0)
                feet = Vec(mx - 0.015 * lam * sin(t * PI), surf.y, mz)
                roll = -20 * sin(t * PI)
                if (mT >= 0.6) ng("纸人太大（λ=${f2(lam)}），撞在鼠洞口")
            }
            M.SWAT -> {
                val t = (mT / 0.8).coerceAtMost(1.0)
                feet = Vec(mx - 0.08 * t, surf.y + 0.12 * sin(t * PI), mz + 0.05 * t)
                roll = 540 * t
                if (mT >= 0.9) ng("落在猫爪垫上，被猫拍飞")
            }
            M.POUT -> {
                roll = 6 * sin(mT * 9)
                if (mT >= 1.2) ng("走到吻位，画面里两人没对上：纸人对着空气噘嘴")
            }
            M.KISS -> {
                if (mT >= 1.6 && onAir != 2) {
                    setOnAir(2, null)
                    Hub.setCapture(2, true, 0f)
                    Sfx.play("pa")
                    Hub.ui {
                        Hub.stamp = ""
                        Hub.onAirText = "● 花絮机位（侧面，不可操作）"
                    }
                    GLog.evt("${st()} 自动切到花絮机位：片场里两人相隔 ${mm((Rules.manLip(feet, lam) - shot.kiss!!.heroLip).len())}")
                }
                if (mT >= 5.0) pass("借位吻拍成")
            }
            M.NG_HOLD -> if (mT >= Cfg.NG_HOLD) {
                resetMan()
                setOnAir(onAirAtTake, null)
                phase = Phase.SETUP
                Hub.ui { Hub.stamp = "" }
            }
            M.DONE -> Unit
        }
    }

    private fun smooth(t: Double): Double {
        val x = t.coerceIn(0.0, 1.0)
        return x * x * (3 - 2 * x)
    }

    private fun atEnd() {
        when (surf.kind) {
            Kind.GOAL -> pass("到达终点")
            Kind.HOLE ->
                if (lam <= Cfg.SIZE_GATE + 1e-9) pass("变小后钻进鼠洞（λ=${f2(lam)}）")
                else {
                    m = M.BUMP
                    mT = 0.0
                    Sfx.play("dong", SetScene.emitter)
                    GLog.evt("${st()} 撞洞口：λ=${f2(lam)} > ${Cfg.SIZE_GATE}")
                }
            Kind.KISS -> {
                val e = if (onAir < shot.rails.size) Rules.kissErr(shot, cam(onAir), feet, lam) else 1e9
                if (e <= Cfg.KISS_TOL_PX) {
                    m = M.KISS
                    mT = 0.0
                    Sfx.play("kiss")
                    Hub.ui { Hub.stamp = "吻上！" }
                    GLog.evt("${st()} 吻上！画面里嘴的误差 ${f1(e)} px（机位 ${shot.rails[onAir].id}@${mm(pos[onAir])}）")
                } else {
                    m = M.POUT
                    mT = 0.0
                    GLog.evt("${st()} 到吻位，没对上：误差 ${f1(e)} px")
                }
            }
            Kind.TRAP -> Unit
            Kind.NORMAL -> {
                val nx = surf.next
                if (nx != null) {
                    surf = shot.surf(nx)
                    mx = surf.x0
                    if (!seenR1) GLog.evt("${st()} R1 真路：三维里连着，直接走上${surf.name}")
                    seenR1 = true
                    return
                }
                gapNo++
                val b = tryBorrow()
                if (b != null) startBorrow(b)
                else {
                    m = M.TIPTOE
                    mT = 0.0
                    val info = if (onAir < shot.rails.size) gapInfo(onAir) else ""
                    GLog.evt("${st()} 缺口 $gapNo：在播 ${shot.rails.getOrNull(onAir)?.id ?: "C"} 画面里没接上，踮脚 ${f1(Cfg.TIPTOE_T)} s")
                    GLog.cat("缺口 $gapNo 详情：$info")
                }
            }
        }
    }

    private fun tryBorrow(): Align? {
        if (onAir >= shot.rails.size) return null
        val b = Rules.borrow(shot, cam(onAir), surf, Vec(mx, surf.y, mz)) ?: return null
        val t = b.target
        if (b.q.z < t.z0 + Cfg.LIP_MARGIN - 1e-6 || b.q.z > t.z1 - Cfg.LIP_MARGIN + 1e-6) return null
        return b
    }

    private fun startBorrow(b: Align) {
        bP = Vec(mx, surf.y, mz)
        bC = cam(onAir).pos
        bQ = b.q
        bLam = b.lam
        bLam0 = lam
        bTarget = b.target
        bSlow = Exp.slowmo && borrowsThisShot == 0
        bDur = if (bSlow) Cfg.SLOWMO_T else Cfg.BORROW_T
        ghostT = 0.0
        m = M.BORROW
        mT = 0.0
        SetScene.emitter?.let { Geo.setPos(it, bP.v3()) }
        Sfx.play("ding", SetScene.emitter)
        if (firstBorrowAt < 0) {
            firstBorrowAt = time - shotT0
            GLog.evt("${st()} 本镜头第一次借位：距镜头开始 ${f1(firstBorrowAt)} s（第 $attempts 次开拍）")
        }
        GLog.evt("${st()} 借位：缺口 $gapNo，机位 ${shot.rails[onAir].id}@${mm(pos[onAir])}，${surf.name}→${b.target.name}，λ ${f2(b.lam)}（累计 ${f2(lam * b.lam)}），画面误差 ${f1(b.errPx)} px，片场里跳 ${mm((b.q - bP).len())}${if (bSlow) "，慢动作 ${f1(bDur)} s" else ""}")
        if (bSlow) {
            spawnGhost(bP, lam, 2.0) // faint "original position"
            Hub.darken = true
            Hub.setCapture(onAir, false, 0f) // freeze the on-air picture
            Hub.ui { Hub.lookHint = true }
        }
    }

    private fun land() {
        val t = bTarget ?: return
        lam = bLam0 * bLam
        surf = t
        mx = bQ.x
        mz = bQ.z
        feet = bQ
        scale = lam
        borrowsThisShot++
        if (bSlow) unfreezeAt = time + 0.3
        if (t.kind == Kind.TRAP) {
            m = M.SWAT
            mT = 0.0
            Sfx.play("swat", SetScene.emitter)
            GLog.evt("${st()} 落在${t.name}上（陷阱）")
        } else {
            m = M.WALK
            mT = 0.0
        }
    }

    private fun ng(reason: String) {
        m = M.NG_HOLD
        mT = 0.0
        ngs++
        Sfx.play("dong", SetScene.emitter)
        Hub.ui { Hub.stamp = "NG" }
        GLog.evt("${st()} NG：$reason（第 $attempts 次开拍，本镜头 NG 共 $ngs 次）")
    }

    private fun pass(reason: String) {
        m = M.DONE
        phase = Phase.RESULT
        Sfx.play("pass")
        Hub.ui { Hub.stamp = if (shot.kiss != null) "过！（吻戏）" else "过！" }
        GLog.evt("${st()} 通过：$reason。镜头 ${shot.no} 尝试 $attempts 次，用时 ${f1(time - shotT0)} s，首次借位 ${if (firstBorrowAt >= 0) f1(firstBorrowAt) + " s" else "—"}，切播 $switches 次（开拍中 $switchesInTake 次），拖动 $drags 次，NG $ngs 次")
    }

    // ------------------------------------------------------------------ visuals
    private fun spawnGhost(at: Vec, sc: Double, life: Double) {
        val g = SetScene.ghosts.firstOrNull { !it.on } ?: SetScene.ghosts.minByOrNull { it.life - it.t } ?: return
        g.on = true
        g.t = 0.0
        g.life = life
        g.e.enabled = true
        Geo.setPos(g.e, at.v3())
        Geo.setScale(g.e, sc.toFloat())
    }

    private fun visuals(dt: Double) {
        // cameras
        for (i in 0..1) {
            val grp = SetScene.camGroup[i] ?: continue
            if (i >= shot.rails.size) continue
            val r = shot.rails[i]
            Geo.setPos(grp, pos[i].toFloat(), r.y.toFloat(), r.z.toFloat())
            val cm = cam(i)
            SetScene.camCap[i]?.let { Geo.tf(it)?.quaternion = Geo.lookQuat(cm.f, cm.r, cm.u) }
            flash[i] = (flash[i] - dt).coerceAtLeast(0.0)
            val locked = phase == Phase.TAKE && i == onAir && !Exp.dragOnAir
            val col = when {
                flash[i] > 0 -> flashColor[i]
                locked -> "#6A6A6A"
                else -> SetScene.HANDLE_COLOR[i]
            }
            if (shownHandle[i] != col) {
                shownHandle[i] = col
                SetScene.handleMat[i]?.let { guard("handle color") { it.setBaseColor(Geo.hex(col)) } }
            }
        }
        if (shownTally != onAir) {
            shownTally = onAir
            for (i in 0..2) SetScene.tallyMat[i]?.let { guard("tally") { it.setBaseColor(Geo.hex(if (i == onAir) "#FF2020" else "#3A1A1A")) } }
        }
        // man
        SetScene.man?.let {
            Geo.setPos(it, feet.v3())
            Geo.setScale(it, scale.toFloat())
            Geo.tf(it)?.eulerAngles = EulerAngles(0f, 0f, roll.toFloat())
        }
        // afterimages
        for (g in SetScene.ghosts) {
            if (!g.on) continue
            g.t += dt
            val a = (1 - g.t / g.life).coerceIn(0.0, 1.0)
            if (a <= 0) {
                g.on = false
                g.e.enabled = false
            } else g.mats.forEach { mt -> guard("ghost opacity") { mt.setOpacity((0.5 * a).toFloat()) } }
        }
        seamLine()
    }

    private fun seamLine() {
        val e = SetScene.seam ?: return
        var from: Vec? = null
        var to: Vec? = null
        var color = "#FFC400"
        if (Exp.seamLine && onAir < shot.rails.size) {
            when {
                m == M.BORROW -> {
                    from = bC
                    to = bQ
                }
                m == M.IDLE || m == M.WALK || m == M.TIPTOE -> {
                    val c = cam(onAir)
                    if (shot.kiss != null) {
                        val ks = shot.surfaces.first { it.kind == Kind.KISS }
                        val f = Vec(ks.endX(), ks.y, mz)
                        if (Rules.kissErr(shot, c, f, lam) <= Cfg.KISS_TOL_PX) {
                            from = c.pos
                            to = shot.kiss!!.heroLip
                            color = "#FF6FA0"
                        }
                    } else {
                        // only the CURRENT seam (review: never draw where later gaps would lead)
                        val ex = upcomingExit()
                        if (ex != null) {
                            val b = Rules.borrow(shot, c, ex, Vec(ex.x1, ex.y, mz))
                            if (b != null) {
                                from = c.pos
                                to = b.q
                            }
                        }
                    }
                }
            }
        }
        if (from == null || to == null) {
            if (e.enabled) e.enabled = false
            return
        }
        val dir = (to - from).norm()
        val a = from + dir * 0.03 // start just in front of the lens
        val d = to - a
        val len = d.len()
        Geo.tf(e)?.let {
            it.position = (a + d * 0.5).v3()
            it.quaternion = Geo.zTo(d)
            it.scaleVector = Vector3(0.003f, 0.003f, len.toFloat())
        }
        if (shownSeam != color) {
            shownSeam = color
            SetScene.seamMat?.let { guard("seam color") { it.setBaseColor(Geo.hex(color)) } }
        }
        if (!e.enabled) e.enabled = true
    }

    private fun readouts() {
        val sb = StringBuilder()
        for (i in shot.rails.indices) {
            val sp = snapIdx[i].takeIf { it >= 0 }?.let { snaps[i].getOrNull(it) }
            sb.append("机位 ${shot.rails[i].id}${if (i == onAir) "（在播）" else ""}：x = ${mm(pos[i])}  ${if (sp == null) "未吸附" else if (Exp.debugNums) "已吸附「${sp.label}」" else "已吸附（${shot.rails[i].id}${snapIdx[i] + 1} 号点）"}")
            if (Exp.debugNums) sb.append("\n    ").append(gapInfo(i))
            sb.append('\n')
        }
        val phaseTxt = when (phase) {
            Phase.SETUP -> "布置中（拖把手球摆机位，捏机位或 PVW 切播，然后按场记板）"
            Phase.TAKE -> "开拍中"
            Phase.RESULT -> "已通过"
        }
        val status = "镜头 ${shot.no}《${shot.title}》· $phaseTxt\n纸人：${surf.name}，λ = ${f2(lam)}，状态 $m · 第 $attempts 次开拍 · 用时 ${f1(time - shotT0)} s"
        val setF = Hub.setFps
        val monF = Hub.monFps
        fun camF(i: Int): String {
            if (Hub.darken && i == onAir) return "定格"
            val iv = if (i < shot.rails.size && i != onAir && Exp.pvwLowFps) 0.1f else 0f
            val f = if (iv > 0f) minOf(setF, 1f / iv) else setF
            return "%.0f".format(f)
        }
        val fps = "片场 Volume 更新 %.0f fps · 监视器 Volume 更新 %.0f fps\n相机实际帧率估计（LOOP 每帧 = 片场更新率）：A ≈ %s".format(setF, monF, camF(0)) +
            (if (shot.rails.size > 1) " · B ≈ ${camF(1)}" else "") + (if (shot.kiss != null) " · 花絮 C ≈ ${if (onAir == 2) "%.0f".format(setF) else "5"}" else "")
        val onAirTxt = if (onAir == 2) "● 花絮机位（侧面，不可操作）" else "● ON AIR  机位 ${shot.rails[onAir].id}"
        val pvwTxt = if (shot.rails.size > 1 && onAir < 2) "PVW 机位 ${shot.rails[1 - onAir].id} · 捏一下切播" else ""
        Hub.ui {
            Hub.camInfo = sb.toString().trimEnd()
            Hub.status = status
            Hub.fpsText = fps
            Hub.onAirText = onAirTxt
            Hub.pvwText = pvwTxt
        }
    }
}
