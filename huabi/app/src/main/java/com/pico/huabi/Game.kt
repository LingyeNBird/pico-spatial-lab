package com.pico.huabi

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.random.Random

enum class Phase { NO_STAGE, RITUAL, PLAYING, PAUSED, OVER }

enum class Roll { OPEN, CLOSING, CLOSED, OPENING }

/**
 * Game rules + per-frame simulation. Everything that touches entities runs inside [tick] (driven by the
 * Stage's SceneEvents.Update); gesture callbacks and 黄历 buttons only enqueue work via [post].
 */
object Game {
    // ------------------------------------------------------------------ Compose-visible state (main thread)
    var phase by mutableStateOf(Phase.NO_STAGE)
    var score by mutableIntStateOf(0)
    var lives by mutableIntStateOf(3)
    var insideUi by mutableIntStateOf(0)
    var atFrameUi by mutableIntStateOf(0)
    var wave by mutableIntStateOf(1)
    var banner by mutableStateOf("")
    var ritualStep by mutableIntStateOf(0) // 1 挂画 2 观深 3 试手
    var ritualMsg by mutableStateOf("")
    var stats by mutableStateOf("-")
    var fpsUi by mutableFloatStateOf(0f)
    var rollUi by mutableStateOf(Roll.OPEN)
    val stamps = mutableStateListOf<String>()
    var sealedTotal by mutableIntStateOf(0)
    var flungTotal by mutableIntStateOf(0)
    var bestCombo by mutableIntStateOf(0)

    // ------------------------------------------------------------------ simulation state (tick thread)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ConcurrentLinkedQueue<() -> Unit>()
    private val rnd = Random(System.nanoTime())

    private var root: Entity? = null
    private val yao = ArrayList<Yao>()
    private var nextId = 1
    private var held: Yao? = null
    private var time = 0f
    private var playT = 0f
    private var spawnT = 0f
    private var sScore = 0
    private var sLives = 3
    private var sWave = 1
    private var sPhase = Phase.NO_STAGE
    private var roll = Roll.OPEN
    private var rollT = 0f
    private var closedHold = 1.0f
    private var cutThisRoll = 0
    private var cutShadows = 0
    private var burstShake = 0f
    private var fps = 60f
    private var uiT = 0f
    private var bannerT = 0f
    private var dummyRespawnT = -1f

    private val GRAV = 9.8f
    private val DEEP_GRAV = 2.6f
    private const val MAX_YAO = 9
    private const val BURST_AT = 5

    // ================================================================== commands from UI / gestures

    fun post(cmd: () -> Unit) {
        queue.add(cmd)
    }

    fun onTap(e: Entity?) = post { if (isRoller(e)) requestRoll("点按画轴") }

    fun onDragStart(e: Entity?) = post { dragStart(e) }

    fun onDragDelta(dx: Float, dy: Float, dz: Float, tNanos: Long) = post { dragDelta(dx, dy, dz, tNanos) }

    fun onDragEnd(cancel: Boolean) = post { dragEnd(cancel) }

    private fun isRoller(e: Entity?): Boolean {
        var x = e
        var depth = 0
        while (x != null && depth < 4) {
            if (guard("name") { x!!.getName() } == "Roller") return true
            x = guard("parent") { x!!.getParent() }
            depth++
        }
        return false
    }

    private fun yaoOf(e: Entity?): Yao? {
        var x = e
        var depth = 0
        while (x != null && depth < 4) {
            val n = guard("name") { x!!.getName() } ?: ""
            val idStr = when {
                n.startsWith("YaoHit") -> n.removePrefix("YaoHit")
                n.startsWith("Yao") && n.drop(3).all { it.isDigit() } -> n.removePrefix("Yao")
                else -> null
            }
            if (idStr != null) {
                val id = idStr.toIntOrNull()
                return yao.firstOrNull { it.id == id }
            }
            x = guard("parent") { x!!.getParent() }
            depth++
        }
        return null
    }

    // ================================================================== Stage lifecycle

    fun onStageReady(contentRoot: Entity, anchor: Entity) {
        root = contentRoot
        Painting.build(anchor)
        time = 0f
        Thread { Sfx.loadSpatial() }.start()
        if (!Settings.ritualDone) beginRitual() else startGame()
    }

    fun onStageDisposed() {
        // the whole subtree is gone with the SpatialView
        yao.clear()
        held = null
        Fx.forget()
        Painting.clear()
        Sfx.releaseEmitters()
        Geo.releaseCaches()
        root = null
        queue.clear()
        changePhase(Phase.NO_STAGE)
        HLog.i("Stage 已关闭：画轴收起")
    }

    // ================================================================== game flow

    fun startGame() {
        clearYao(splash = false)
        Fx.clear()
        sScore = 0
        sLives = 3
        sWave = 1
        playT = 0f
        spawnT = 0.6f
        resetRoll()
        simRitual = 0
        Painting.setFlames(3)
        main.post {
            stamps.clear()
            sealedTotal = 0
            flungTotal = 0
            bestCombo = 0
            ritualStep = 0
        }
        changePhase(Phase.PLAYING)
        say("开卷！妖从画深处走来")
        HLog.ok("新的一局开始（无尽模式）。深 %.0f m，手劲 ×%.1f，瞄准辅助 %.0f%%".format(Settings.depth, Settings.flingGain, Settings.aimAssist * 100))
    }

    fun restart() = post { if (Painting.rig != null) startGame() }

    fun togglePause() = post {
        if (sPhase == Phase.PLAYING) changePhase(Phase.PAUSED) else if (sPhase == Phase.PAUSED) changePhase(Phase.PLAYING)
    }

    private fun gameOver() {
        changePhase(Phase.OVER)
        held = null
        clearYao(splash = true)
        Sfx.play("gong", Painting.paperEmitter)
        val s = sScore
        main.post {
            if (s > Settings.bestScore) {
                Settings.bestScore = s
                Settings.save()
            }
        }
        say("魂灯尽灭 · 得分 $s")
        HLog.w("游戏结束：得分 $s")
    }

    private fun changePhase(p: Phase) {
        sPhase = p
        main.post { phase = p }
    }

    private fun say(s: String) {
        bannerT = 3.2f
        main.post { banner = s }
    }

    // ================================================================== ritual (开卷仪式)

    fun beginRitual() {
        clearYao(splash = false)
        resetRoll()
        changePhase(Phase.RITUAL)
        simRitual = 1
        main.post {
            ritualStep = 1
            ritualMsg = "挂画：用下面的按钮把画挪到合适的位置（最好贴着一面真墙），然后点「挂好了」"
        }
        say("开卷仪式 · 挂画")
    }

    fun ritualRestart() = post { if (Painting.rig != null) beginRitual() }

    fun ritualNext() = post {
        when (simRitual) {
            1 -> {
                Settings.save()
                simRitual = 2
                main.post {
                    ritualStep = 2
                    ritualMsg = "观深：透过画框往最深处看——能看到远处的月亮吗？"
                }
                say("观深 · 能看到月亮吗？")
            }
            2 -> beginTryHand()
            else -> finishRitual()
        }
    }

    private var simRitual = 0

    fun ritualSeeMoon(yes: Boolean) = post {
        if (yes) {
            Settings.save()
            beginTryHand()
        } else {
            val d = Settings.depth
            if (d <= 10.5f) {
                main.post { ritualMsg = "已经是最浅（%.0f m）了。先继续，回头在真机上再看。".format(d) }
                beginTryHand()
            } else {
                val nd = maxOf(10f, d * 0.5f)
                clearYao(splash = false)
                Settings.depth = nd
                Painting.rebuildWorld(nd)
                Settings.save()
                main.post { ritualMsg = "已把画中世界拉近到 %.0f m。现在能看到月亮吗？".format(nd) }
            }
        }
    }

    private fun beginTryHand() {
        main.post {
            ritualStep = 3
            ritualMsg = "试手：画前地上站着一个白色纸人。捏住它，朝画里甩出去（鼠标：按住左键拖动后快速向上一甩再松开）"
        }
        simRitual = 3
        spawnDummy()
        say("试手 · 把纸人甩进画里")
    }

    fun finishRitual() = post {
        clearYao(splash = false)
        main.post {
            Settings.ritualDone = true
            Settings.save()
        }
        startGame()
    }

    fun nudge(dx: Float = 0f, dy: Float = 0f, dz: Float = 0f, dYaw: Float = 0f, dScale: Float = 0f) = post {
        Settings.rigX += dx
        Settings.rigY = (Settings.rigY + dy).coerceIn(-0.5f, 1.0f)
        Settings.rigZ += dz
        Settings.rigYaw += dYaw
        Settings.rigScale = (Settings.rigScale + dScale).coerceIn(0.6f, 1.6f)
        Painting.applyPlacement()
        HLog.i("挂画：位置 (%.2f, %.2f, %.2f) 朝向 %.0f° 缩放 %.2f".format(Settings.rigX, Settings.rigY, Settings.rigZ, Settings.rigYaw, Settings.rigScale))
    }

    fun resetPlacement() = post {
        Settings.resetPlacement()
        Painting.applyPlacement()
    }

    private fun spawnDummy() {
        val room = Painting.room ?: return
        if (held?.dummy == true) held = null
        yao.filter { it.dummy }.forEach { it.destroy() }
        yao.removeAll { it.dummy }
        val y = Yao(nextId++, dummy = true)
        room.addChild(y.root)
        y.inWorld = false
        y.p.set(-0.15f, 0f, 1.0f)
        y.yaw = 0f
        y.set(YaoState.IDLE)
        yao += y
        dummyRespawnT = -1f
    }

    // ================================================================== frame

    fun tick(dtRaw: Float) {
        val dt = dtRaw.coerceIn(0f, 0.05f)
        if (dtRaw > 0f) fps = fps * 0.95f + (1f / dtRaw) * 0.05f
        time += dt
        // drain commands (gestures, UI)
        var guardN = 0
        while (guardN++ < 200) {
            val c = queue.poll() ?: break
            guard("cmd") { c() }
        }
        if (Painting.rig == null) return

        val running = sPhase == Phase.PLAYING || sPhase == Phase.RITUAL
        if (running) {
            if (sPhase == Phase.PLAYING) {
                playT += dt
                val w = 1 + (playT / 40f).toInt()
                if (w != sWave) {
                    sWave = w
                    say("第 $w 波 · 妖更多更快")
                    HLog.i("第 $w 波")
                }
                spawnLogic(dt)
            }
            updateRoll(dt)
            updateYao(dt)
            if (sPhase == Phase.PLAYING) checkBurst()
            if (sPhase == Phase.RITUAL && dummyRespawnT >= 0f) {
                dummyRespawnT -= dt
                if (dummyRespawnT < 0f) spawnDummy()
            }
        }
        // render (even when paused, so poses stay valid)
        for (y in yao) y.render(if (running) dt else 0f, time)
        Fx.tick(dt)

        val inside = yao.count { it.inside && !it.dummy }
        val atFrame = yao.count { !it.dummy && it.inWorld && (it.state == YaoState.PEEK || it.state == YaoState.EMERGE) }
        Painting.setPressure(inside)
        burstShake = maxOf(0f, burstShake - dt)
        val shake = when {
            burstShake > 0f -> 0.03f
            inside >= 4 -> 0.012f
            inside >= 3 -> 0.004f
            else -> 0f
        }
        Painting.shake(shake, time)

        if (bannerT > 0f) {
            bannerT -= dt
            if (bannerT <= 0f) main.post { banner = "" }
        }
        uiT -= dt
        if (uiT <= 0f) {
            uiT = 0.12f
            val sc = sScore
            val lv = sLives
            val wv = sWave
            val r = roll
            val f = fps
            val st = "妖 ${yao.size}（画内 $inside）· 墨迹 ${Fx.live} · 帧率 %.0f · 深 %.0f m · 卷轴 ${r.name}".format(f, Painting.builtDepth)
            main.post {
                score = sc
                lives = lv
                wave = wv
                insideUi = inside
                atFrameUi = atFrame
                rollUi = r
                fpsUi = f
                stats = st
            }
        }
    }

    // ================================================================== spawning

    private fun spawnLogic(dt: Float) {
        spawnT -= dt
        if (spawnT > 0f) return
        val w = sWave
        val interval = maxOf(1.3f, 4.0f - 0.35f * (w - 1))
        spawnT = interval * (0.75f + rnd.nextFloat() * 0.5f)
        if (yao.count { !it.dummy } >= MAX_YAO) return
        spawnYao()
    }

    fun debugSpawn() = post { if (Painting.rig != null) spawnYao(near = true) }

    private fun spawnYao(near: Boolean = false) {
        val world = Painting.world ?: return
        // 影妖 (only its shadow is visible) from wave 2 on
        val shadow = !near && sWave >= 2 && rnd.nextFloat() < 0.3f
        val y = Yao(nextId++, shadow = shadow)
        world.addChild(y.root)
        y.inWorld = true
        val lanes = floatArrayOf(-0.38f, 0f, 0.38f)
        y.laneX = lanes[rnd.nextInt(3)] + (rnd.nextFloat() - 0.5f) * 0.08f
        val z = if (near) -4f else -Painting.spawnZ(Painting.builtDepth)
        y.p.set(y.laneX * 2.5f, Painting.SILL, z)
        val w = sWave
        y.speed = minOf(2.8f, 1.6f + 0.15f * (w - 1)) * (0.85f + rnd.nextFloat() * 0.3f)
        y.peekDur = maxOf(1.3f, 2.8f - 0.15f * (w - 1))
        if (shadow) {
            y.speed *= 0.8f
            HLog.i("影妖#${y.id} 出现（只见影子）")
        }
        y.set(YaoState.WALK)
        yao += y
        y.render(0f, time)
        Sfx.play("spawn", Painting.paperEmitter, 0.5f)
    }

    private fun clearYao(splash: Boolean) {
        held = null
        for (y in yao) {
            if (splash) {
                if (y.inWorld) Fx.splash(Painting.world, y.p.copy().also { it.y += 0.3f }, 4, floorY = Painting.SILL)
                else Fx.splash(Painting.fxRoot, y.p.copy().also { it.y += 0.3f }, 6)
            }
            y.destroy()
        }
        yao.clear()
    }

    // ================================================================== the scroll (铡 / 封)

    private fun resetRoll() {
        roll = Roll.OPEN
        rollT = 0f
        Painting.setCover(0f)
        Painting.setRoller(Painting.ROLLER_REST, 0f)
        Painting.showStamp(false)
        Painting.showCrack(false)
    }

    fun debugRoll() = post { requestRoll("黄历按钮") }

    private fun requestRoll(src: String) {
        if (sPhase != Phase.PLAYING) {
            if (sPhase == Phase.RITUAL) say("仪式中：先完成或跳过仪式")
            return
        }
        if (roll != Roll.OPEN) return
        roll = Roll.CLOSING
        rollT = 0f
        cutThisRoll = 0
        cutShadows = 0
        Sfx.play("roll", Painting.paperEmitter)
        HLog.i("卷轴（$src）：画内 ${yao.count { it.inside }} 只")
    }

    private fun updateRoll(dt: Float) {
        rollT += dt
        val top = Painting.TOP + 0.03f
        when (roll) {
            Roll.OPEN -> {}
            Roll.CLOSING -> {
                val dur = 0.32f
                val f = ease(rollT / dur)
                val ry = lerpF(Painting.ROLLER_REST, top, f)
                Painting.setRoller(ry, f * 900f)
                val cover = ((ry - Painting.SILL) / Painting.OH).coerceIn(0f, 1f)
                Painting.setCover(cover)
                // the guillotine: anyone half out of the frame below the roller is cut
                val coverTop = Painting.SILL + cover * Painting.OH
                for (y in yao.toList()) {
                    if (!y.inWorld) continue
                    if ((y.state == YaoState.PEEK || y.state == YaoState.EMERGE) && coverTop >= Painting.SILL + 0.26f) cut(y)
                }
                if (rollT >= dur) {
                    roll = Roll.CLOSED
                    rollT = 0f
                    // a miss jams the scroll a little longer, so spamming it is a gamble
                    closedHold = if (cutThisRoll == 0) 2.2f else 0.8f
                    seal()
                }
            }
            Roll.CLOSED -> {
                if (rollT >= closedHold) {
                    roll = Roll.OPENING
                    rollT = 0f
                    Painting.showStamp(false)
                    Painting.showCrack(false)
                }
            }
            Roll.OPENING -> {
                val dur = 0.55f
                val f = ease(rollT / dur)
                val ry = lerpF(top, Painting.ROLLER_REST, f)
                Painting.setRoller(ry, (1f - f) * 900f)
                Painting.setCover(((ry - Painting.SILL) / Painting.OH).coerceIn(0f, 1f))
                if (rollT >= dur) {
                    roll = Roll.OPEN
                    rollT = 0f
                    Painting.setCover(0f)
                    Painting.setRoller(Painting.ROLLER_REST, 0f)
                }
            }
        }
    }

    private fun ease(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * (3f - 2f * x)
    }

    private fun cut(y: Yao) {
        cutThisRoll++
        if (y.shadow) cutShadows++
        val at = y.p.copy()
        Fx.severed(Painting.fxRoot, V(at.x, at.y - 0.02f, at.z + 0.05f), y.yaw)
        Fx.splash(Painting.fxRoot, V(at.x, at.y + 0.3f, at.z + 0.12f), 8, speed = 1.2f, dirZ = 1.2f)
        Sfx.play("cut", Painting.paperEmitter)
        y.destroy()
        yao.remove(y)
        HLog.i("铡！妖#${y.id} 半身探出被卷轴截断")
    }

    /** Scores one roll. Only yao cut at the frame count; the ones deeper in are untouched and keep coming. */
    private fun seal() {
        val n = cutThisRoll
        val shadows = cutShadows
        if (n <= 0) {
            say("空卷 · 没铡到（卷轴卡住片刻）")
            Sfx.play("seal", Painting.paperEmitter, 0.4f)
            HLog.i("空卷：画框边没有妖，画里 ${yao.count { it.inside }} 只不受影响")
            return
        }
        val pts = 10 * n * n + 20 * shadows
        sScore += pts
        Painting.showStamp(true)
        Sfx.play("seal", Painting.paperEmitter)
        val name = if (n == 1) "铡" else "${cn(n)}连铡"
        if (n >= 2) {
            Sfx.play("stamp", Painting.paperEmitter)
            main.post {
                stamps.add(0, name)
                while (stamps.size > 60) stamps.removeAt(stamps.size - 1)
            }
        }
        main.post {
            sealedTotal += n
            if (n > bestCombo) bestCombo = n
        }
        say(if (shadows > 0) "$name（含影妖 $shadows）！+$pts" else "$name！+$pts")
        HLog.ok("一卷铡 $n 只 → +$pts，总分 $sScore")
    }

    private fun checkBurst() {
        if (roll != Roll.OPEN) return
        val inside = yao.filter { it.inside && !it.dummy }
        if (inside.size < BURST_AT) return
        // the painting bursts
        for (y in inside) {
            Fx.splash(Painting.fxRoot, V(y.p.x.coerceIn(-0.6f, 0.6f), Painting.CY, 0.06f), 5, speed = 1.4f, up = 0.6f, dirZ = 2.2f)
            y.destroy()
            yao.remove(y)
        }
        sLives--
        Painting.setFlames(sLives)
        burstShake = 0.7f
        roll = Roll.CLOSED
        rollT = 0f
        closedHold = 1.8f
        Painting.setCover(1f)
        Painting.setRoller(Painting.TOP + 0.03f, 0f)
        Painting.showCrack(true)
        Sfx.play("burst", Painting.paperEmitter)
        say("画被撑破了！魂灯 -1")
        HLog.w("画内满 $BURST_AT 只 → 撑破，魂灯剩 $sLives")
        if (sLives <= 0) gameOver()
    }

    // ================================================================== yao behaviour

    private fun updateYao(dt: Float) {
        val D = Painting.builtDepth
        for (y in yao.toList()) {
            if (y.dead) {
                yao.remove(y)
                continue
            }
            y.advance(dt)
            when (y.state) {
                YaoState.WALK -> walk(y, dt)
                YaoState.PEEK -> {
                    if (!y.peekSounded) {
                        y.peekSounded = true
                        Sfx.play("peek", Painting.paperEmitter)
                    }
                    val climb = 0.35f
                    if (y.stateT < climb) y.p.z = lerpF(-0.4f, 0.02f, y.stateT / climb)
                    else y.p.z = 0.02f
                    y.p.y = Painting.SILL
                    y.yaw = 0f
                    if (y.stateT >= climb + y.peekDur) y.set(YaoState.EMERGE)
                }
                YaoState.EMERGE -> {
                    y.p.z = lerpF(0.02f, 0.34f, y.stateT / 0.35f)
                    if (y.stateT >= 0.35f) {
                        reparent(y, toWorld = false)
                        y.vel.set(0f, 0.6f, 0.7f)
                        y.set(YaoState.DROP)
                        HLog.i("妖#${y.id} 爬出画框，落进房间")
                    }
                }
                YaoState.DROP -> ballistic(y, dt, GRAV) { land(y) }
                YaoState.LAND -> if (y.stateT > 0.45f) y.set(YaoState.RUN)
                YaoState.RUN -> run(y, dt)
                YaoState.EAT -> eat(y)
                YaoState.HELD -> {
                    y.pitch = 0f
                    // pushed straight through the frame by hand → it goes in
                    if (y.p.z < 0.06f && inOpening(y.p)) enterPainting(y, V(0f, 1f, -3f))
                }
                YaoState.FLY -> fly(y, dt)
                YaoState.DEEP -> {
                    y.vel.y -= DEEP_GRAV * dt
                    y.p.add(y.vel, dt)
                    y.pitch += 420f * dt
                    if (y.p.z < -(D - 1.5f)) {
                        y.p.z = -(D - 1.5f)
                        y.vel.z = 0f
                    }
                    if ((y.p.y <= Painting.SILL && y.p.z < -1f) || y.stateT > 4f) {
                        y.p.y = Painting.SILL
                        y.pitch = 0f
                        y.set(YaoState.STUN)
                        Fx.splash(Painting.world, y.p.copy(), 5, floorY = Painting.SILL)
                        Fx.stain(Painting.world, y.p, 0.5f, Painting.SILL)
                    }
                }
                YaoState.STUN -> if (y.stateT > 1.3f) {
                    y.laneX = y.p.x.coerceIn(-0.4f, 0.4f)
                    y.peekSounded = false
                    y.set(YaoState.WALK)
                }
                YaoState.IDLE -> {
                    y.p.y = 0f
                    y.yaw = 0f
                }
            }
            if (!y.p.ok()) {
                HLog.w("妖#${y.id} 坐标异常 → 移除")
                y.destroy()
                yao.remove(y)
            }
        }
    }

    private fun walk(y: Yao, dt: Float) {
        // queue behind whoever is ahead in the same lane
        val blocked = yao.any { o -> o !== y && o.inWorld && (o.state == YaoState.WALK || o.state == YaoState.PEEK || o.state == YaoState.EMERGE || o.state == YaoState.STUN) && kotlin.math.abs(o.p.x - y.p.x) < 0.3f && o.p.z > y.p.z && o.p.z - y.p.z < 0.55f }
        if (!blocked) y.p.z += y.speed * dt
        y.p.x += (y.laneX - y.p.x) * minOf(1f, dt * 0.8f)
        y.p.y = Painting.SILL
        y.yaw = 0f
        if (y.p.z >= -0.4f) {
            y.p.z = -0.4f
            y.p.x = y.laneX
            y.set(YaoState.PEEK)
            HLog.i("妖#${y.id} 半身探出画框（${"%.1f".format(y.peekDur)} s 后爬出）")
        }
    }

    private fun run(y: Yao, dt: Float) {
        val dx = Painting.LANTERN.x - y.p.x
        val dz = Painting.LANTERN.z - y.p.z
        val d = sqrt(dx * dx + dz * dz)
        y.p.y = 0f
        y.pitch = 0f
        y.yaw = Math.toDegrees(atan2(dx, dz).toDouble()).toFloat()
        if (d < 0.16f) {
            y.vel.set(y.p.x, y.p.y, y.p.z) // remember start of the jump
            y.set(YaoState.EAT)
            return
        }
        val sp = minOf(0.5f, 0.24f + 0.025f * (sWave - 1))
        val step = minOf(d, sp * dt)
        y.p.x += dx / d * step
        y.p.z += dz / d * step
    }

    private fun eat(y: Yao) {
        val t = (y.stateT / 0.5f).coerceIn(0f, 1f)
        val sx = y.vel.x
        val sz = y.vel.z
        y.p.x = lerpF(sx, Painting.LANTERN.x, t)
        y.p.z = lerpF(sz, Painting.LANTERN.z, t)
        y.p.y = 0.75f * t + 0.5f * kotlin.math.sin(t * Math.PI.toFloat())
        if (t >= 1f) {
            Fx.splash(Painting.fxRoot, V(Painting.LANTERN.x, 1.0f, Painting.LANTERN.z), 10, speed = 1.3f)
            Sfx.play("eat", Painting.lanternEmitter)
            y.destroy()
            yao.remove(y)
            if (sPhase == Phase.PLAYING) {
                sLives--
                Painting.setFlames(sLives)
                say("魂灯被吃掉一盏！剩 $sLives")
                HLog.w("妖#${y.id} 吃掉一盏魂灯，剩 $sLives")
                if (sLives <= 0) gameOver()
            }
        }
    }

    private inline fun ballistic(y: Yao, dt: Float, g: Float, onFloor: () -> Unit) {
        y.vel.y -= g * dt
        y.p.add(y.vel, dt)
        if (y.p.y <= 0f) {
            y.p.y = 0f
            onFloor()
        }
    }

    private fun land(y: Yao) {
        y.pitch = 0f
        y.roll = 0f
        y.vel.set(0f, 0f, 0f)
        y.set(if (y.dummy) YaoState.IDLE else YaoState.LAND)
        Fx.stain(Painting.fxRoot, y.p, 0.22f)
        Sfx.play("splash", Painting.roomEmitter, 0.7f)
        if (y.dummy && sPhase == Phase.RITUAL) dummyRespawnT = 1.0f
    }

    private fun inOpening(p: V) =
        kotlin.math.abs(p.x) < Painting.OW / 2f - 0.04f && p.y + 0.25f > Painting.SILL + 0.02f && p.y + 0.25f < Painting.TOP - 0.02f

    private fun fly(y: Yao, dt: Float) {
        val prevZ = y.p.z
        y.vel.y -= GRAV * dt
        y.p.add(y.vel, dt)
        y.pitch += 360f * dt
        // crossing the painting plane
        if (prevZ > 0.02f && y.p.z <= 0.02f) {
            if (inOpening(y.p)) {
                enterPainting(y, y.vel)
                return
            }
            // hit the wall / mounting: bounce off and fall
            y.p.z = 0.03f
            y.vel.z = -y.vel.z * 0.3f
            y.vel.x *= 0.5f
            Sfx.play("splash", Painting.roomEmitter, 0.5f)
            HLog.i("妖#${y.id} 撞在画框/墙上，弹回")
        }
        // room bounds
        if (kotlin.math.abs(y.p.x) > 4f) { y.p.x = y.p.x.coerceIn(-4f, 4f); y.vel.x = 0f }
        if (y.p.z > 5f) { y.p.z = 5f; y.vel.z = 0f }
        if (y.p.y > 4f) { y.p.y = 4f; y.vel.y = 0f }
        if (y.p.y <= 0f || y.stateT > 4f) {
            y.p.y = 0f
            land(y)
        }
    }

    private fun enterPainting(y: Yao, v: V) {
        reparent(y, toWorld = true)
        y.vel.set(v.x * 0.2f, maxOf(1.6f, v.y * 0.4f + 1.2f), -9f)
        y.p.z = minOf(y.p.z, -0.02f)
        y.set(YaoState.DEEP)
        Sfx.play("fall", Painting.paperEmitter)
        if (y.dummy) {
            say("好手劲！纸人飞进了画里")
            HLog.ok("试手：纸人进画")
            // the dummy is destroyed once it is deep; respawn for another try
            y.destroy()
            yao.remove(y)
            dummyRespawnT = 1.2f
            return
        }
        sScore += 5
        main.post { flungTotal += 1 }
        say("打回画中！+5（画内 ${yao.count { it.inside && !it.dummy }} 只）")
        HLog.ok("妖#${y.id} 被甩回画中，坠向深处")
    }

    private fun reparent(y: Yao, toWorld: Boolean) {
        val target = (if (toWorld) Painting.world else Painting.room) ?: return
        guard("reparent") {
            val ok = y.root.setParent(target)
            if (!ok) {
                y.root.removeFromParent()
                target.addChild(y.root)
            }
        }
        y.inWorld = toWorld
        y.render(0f, time)
    }

    // ================================================================== drag & fling

    private fun dragStart(e: Entity?) {
        if (isRoller(e)) {
            requestRoll("拖动画轴")
            return
        }
        val y = yaoOf(e)
        if (y == null) {
            HLog.i("拖拽开始：未命中妖（${guard("n") { e?.getName() }}）")
            return
        }
        if (!y.grabbable) {
            HLog.i("妖#${y.id} 当前 ${y.state} 不能抓")
            return
        }
        held = y
        y.set(YaoState.HELD)
        y.pitch = 0f
        y.roll = 0f
        y.p.y += 0.04f
        y.samples.addLast(floatArrayOf(System.nanoTime() / 1e9f, y.p.x, y.p.y, y.p.z))
        Sfx.play("grab", Painting.roomEmitter, 0.6f)
    }

    private fun dragDelta(dx: Float, dy: Float, dz: Float, tNanos: Long) {
        val y = held ?: return
        if (y.state != YaoState.HELD) return
        val r = root ?: return
        val d = Painting.deltaToRig(r, dx, dy, dz)
        y.p.add(d)
        y.p.x = y.p.x.coerceIn(-4f, 4f)
        y.p.y = y.p.y.coerceIn(0.02f, 3f)
        y.p.z = y.p.z.coerceAtMost(4f)
        // cannot be pushed into the wall except through the opening
        if (y.p.z < 0.06f && !inOpening(y.p)) y.p.z = 0.06f
        val t = tNanos / 1e9f
        y.samples.addLast(floatArrayOf(t, y.p.x, y.p.y, y.p.z))
        while (y.samples.size > 2 && t - y.samples.first()[0] > 0.3f) y.samples.removeFirst()
    }

    private fun dragEnd(cancel: Boolean) {
        val y = held ?: return
        held = null
        if (y.state != YaoState.HELD) return
        val raw = V()
        val s = y.samples
        if (s.size >= 2) {
            val last = s.last()
            val now = System.nanoTime() / 1e9f
            // a hand that stopped before letting go = no fling
            val stale = now - last[0] > 0.15f
            var old = s.first()
            for (i in s.indices.reversed()) {
                if (last[0] - s[i][0] >= 0.1f) {
                    old = s[i]
                    break
                }
            }
            val dt = last[0] - old[0]
            if (dt > 0.008f && !stale) raw.set((last[1] - old[1]) / dt, (last[2] - old[2]) / dt, (last[3] - old[3]) / dt)
        }
        val rawSpeed = raw.len()
        if (y.dummy) {
            if (rawSpeed > 0.15f) {
                val g = (4.2f / rawSpeed).coerceIn(0.8f, 6f)
                main.post {
                    Settings.flingGain = g
                    Settings.save()
                    ritualMsg = "测得你的甩动速度 %.2f m/s → 手劲系数 ×%.1f。可以再甩几次，满意后点「完成仪式」".format(rawSpeed, g)
                }
                Settings.flingGain = g
                HLog.ok("试手：原始速度 %.2f m/s → 手劲系数 ×%.2f".format(rawSpeed, g))
            } else {
                main.post { ritualMsg = "没测到甩动（速度 %.2f m/s）。松手前要快速一甩哦，再试一次".format(rawSpeed) }
            }
        }
        val user = V(raw.x * Settings.flingGain, raw.y * Settings.flingGain, raw.z * Settings.flingGain)
        val speed = user.len()
        val target = V(0f, Painting.CY - 0.2f, -0.3f)
        val to = V(target.x - y.p.x, target.y - (y.p.y + 0.25f), target.z - y.p.z)
        val dist = to.len()
        val align = if (speed > 0.01f && dist > 0.01f) user.dot(to) / (speed * dist) else 0f
        // mouse-friendly: a quick flick that is mostly upward or into the wall counts as "aimed at the painting"
        val forwardish = user.z <= 0.35f * speed && kotlin.math.abs(user.x) <= 0.8f * speed && (user.y >= 0.35f * speed || -user.z >= 0.35f * speed)
        val aimed = !cancel && speed >= 1.3f && (align >= 0.25f || forwardish)
        if (aimed) {
            val T = (dist / maxOf(speed, 3.2f)).coerceIn(0.28f, 0.7f)
            val sol = V(to.x / T, to.y / T + 0.5f * GRAV * T, to.z / T)
            val a = Settings.aimAssist
            y.vel.set(lerpF(user.x, sol.x, a), lerpF(user.y, sol.y, a), lerpF(user.z, sol.z, a))
        } else {
            val k = if (speed > 5f) 5f / speed else 1f
            y.vel.set(user.x * k, user.y * k, user.z * k)
        }
        y.set(YaoState.FLY)
        if (speed > 0.8f) Sfx.play("throw", Painting.roomEmitter)
        HLog.i("甩出：原始 %.2f m/s ×%.1f → %.2f m/s，对准度 %.2f → %s".format(rawSpeed, Settings.flingGain, speed, align, if (aimed) "瞄准画框（辅助 %.0f%%）".format(Settings.aimAssist * 100) else "没对准/太慢，掉地上"))
    }

    // ================================================================== debug

    fun rebuildDepth(d: Float) = post {
        clearYao(splash = false)
        Fx.clear()
        Painting.rebuildWorld(d)
    }

    fun debugClear() = post {
        clearYao(splash = true)
        Fx.clear()
    }

    private fun cn(n: Int): String {
        val d = arrayOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十")
        return if (n in 0..10) d[n] else n.toString()
    }
}
