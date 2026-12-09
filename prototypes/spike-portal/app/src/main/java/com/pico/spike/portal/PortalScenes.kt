@file:OptIn(ExperimentalSpatialApi::class)

package com.pico.spike.portal

import com.pico.spatial.core.annotation.ExperimentalSpatialApi
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.PhysicsVelocityComponent
import com.pico.spatial.core.ecs.PortalComponent
import com.pico.spatial.core.ecs.PortalCrossableComponent
import com.pico.spatial.core.ecs.PortalWorldComponent
import com.pico.spatial.core.ecs.RigidBodyComponent
import com.pico.spatial.core.ecs.portal.PortalBackgroundMode
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.PortalMaterial
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionDetectionMode
import com.pico.spatial.core.ecs.simulation.MassProperties
import com.pico.spatial.core.ecs.simulation.RigidBodyMode
import com.pico.spatial.core.math.Color3
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Items 1, 2, 3: PortalComponent in Volume / Stage, crossing, PASSTHROUGH background. */
object PortalScenes {

    private val NAVY = Color3(0.02f, 0.03f, 0.08f)
    private val PANEL_COLORS = listOf(NAVY, Color3(0f, 0f, 0f), Color3(0.5f, 0.05f, 0.05f), Color3(0.05f, 0.4f, 0.1f))
    private var panelColorIdx = 0

    // ------------------------------------------------------------------ portal construction

    fun world(parent: Entity, name: String, pos: Vector3, euler: EulerAngles? = null): Entity {
        val w = Geo.group(name, pos, euler)
        w.components.set(PortalWorldComponent())
        parent.addChild(w)
        return w
    }

    /**
     * A portal surface (plane, faces +Z before [euler]) that shows [target]. Must be parent or sibling of
     * the world entity (here: sibling).
     */
    fun door(
        parent: Entity,
        name: String,
        target: Entity,
        pos: Vector3,
        w: Float,
        h: Float,
        euler: EulerAngles? = null,
        doubleSide: Boolean = false,
        background: PortalBackgroundMode = PortalBackgroundMode.SOLID_COLOR,
        panelColor: Color3 = NAVY,
    ): Entity {
        val e = Geo.group(name, pos, euler)
        e.components.set(ModelComponent(Geo.plane(w, h), PortalMaterial()))
        // (targetEntity, enable, doubleSide, allowClipping, allowEntityCrossing)
        e.components.set(PortalComponent(target, true, doubleSide, true, true))
        parent.addChild(e)
        e.components.get<PortalComponent>()?.let { pc ->
            guard("$name.panelColor (experimental)") { pc.panelColor = panelColor }
            guard("$name.backgroundMode=$background (experimental)") { pc.backgroundMode = background }
        }
        Spike.portals += e
        Spike.portalCount = Spike.portals.size
        return e
    }

    fun crossable(e: Entity): Entity {
        e.components.set(PortalCrossableComponent())
        return e
    }

    // ------------------------------------------------------------------ global toggles (all live portals)

    private fun forEachPortal(what: String, f: (PortalComponent) -> String) {
        val live = Spike.portals.filter { guard("valid") { it.valid } ?: false }
        if (live.isEmpty()) return SpikeLog.w("没有活动的门：先打开某个门场景")
        live.forEach { e ->
            guard("$what on ${e.getName()}") {
                val pc = e.components.get<PortalComponent>() ?: return@guard
                // mutate in place, exactly like the official FullSpacePortalSample
                val r = f(pc)
                SpikeLog.i("[门] ${e.getName()}: $r")
            }
        }
    }

    fun toggleBackground() {
        var target: PortalBackgroundMode? = null
        forEachPortal("backgroundMode") { pc ->
            val t = target ?: (if (pc.backgroundMode == PortalBackgroundMode.PASSTHROUGH) PortalBackgroundMode.SOLID_COLOR else PortalBackgroundMode.PASSTHROUGH).also { target = it }
            pc.backgroundMode = t
            "backgroundMode → ${pc.backgroundMode}"
        }
    }

    fun toggleDoubleSide() {
        var target: Boolean? = null
        forEachPortal("doubleSide") { pc ->
            val t = target ?: (!pc.doubleSide).also { target = it }
            pc.doubleSide = t
            "doubleSide → ${pc.doubleSide}"
        }
    }

    fun toggleClipping() {
        var target: Boolean? = null
        forEachPortal("allowClipping") { pc ->
            val t = target ?: (!pc.allowClipping).also { target = it }
            pc.allowClipping = t
            "allowClipping → ${pc.allowClipping}"
        }
    }

    fun toggleCrossing() {
        var target: Boolean? = null
        forEachPortal("allowEntityCrossing") { pc ->
            val t = target ?: (!pc.allowEntityCrossing).also { target = it }
            pc.allowEntityCrossing = t
            "allowEntityCrossing → ${pc.allowEntityCrossing}"
        }
    }

    fun cyclePanelColor() {
        panelColorIdx = (panelColorIdx + 1) % PANEL_COLORS.size
        val c = PANEL_COLORS[panelColorIdx]
        forEachPortal("panelColor") { pc ->
            pc.panelColor = c
            "panelColor → (${c.red}, ${c.green}, ${c.blue})"
        }
    }

    // ------------------------------------------------------------------ deep "corridor" world content

    private val NEAR = Geo.hex("#E8B06A")
    private val FAR = Geo.hex("#2B3A5C")
    private val MARKER_COLORS = listOf("#FFE14D", "#FF9A2E", "#FF4D4D", "#E04DFF", "#4DD2FF", "#FFFFFF")

    /**
     * Corridor running from local z=0 to z=-[depth] (meters), ground at y=[groundY]. Pillars every 1.5 m
     * with distance-faded colors (manual fog), bright arches every 5 m (5 m yellow, 10 orange, 15 red,
     * 20 magenta, 25 cyan, 30+ white) and a big moon at the far end. All Unlit → no lighting needed.
     */
    fun corridor(world: Entity, depth: Float, groundY: Float, halfWidth: Float, pillarH: Float) {
        val ground = Geo.unlit(Geo.hex("#3E4A3A"))
        Geo.model(world, "ground", Geo.box(halfWidth * 2f + 2f, 0.02f, depth + 1f), ground, v3(0f, groundY - 0.01f, -(depth + 1f) / 2f + 0.5f))
        var z = -0.6f
        var i = 0
        while (z > -depth) {
            val t = (-z / depth)
            val c = Geo.lerp(NEAR, FAR, t)
            val m = Geo.unlit(c)
            val pw = 0.12f + 0.1f * t
            Geo.model(world, "pillarL$i", Geo.box(pw, pillarH, pw), m, v3(-halfWidth, groundY + pillarH / 2f, z))
            Geo.model(world, "pillarR$i", Geo.box(pw, pillarH, pw), m, v3(halfWidth, groundY + pillarH / 2f, z))
            z -= 1.5f
            i++
        }
        var d = 5
        var k = 0
        while (d <= depth + 0.01f) {
            val m = Geo.unlit(Geo.hex(MARKER_COLORS[minOf(k, MARKER_COLORS.size - 1)]))
            val zz = -d.toFloat()
            Geo.model(world, "arch${d}m", Geo.box(halfWidth * 2f + 0.4f, 0.18f, 0.18f), m, v3(0f, groundY + pillarH + 0.1f, zz))
            Geo.model(world, "archL${d}m", Geo.box(0.18f, pillarH, 0.18f), m, v3(-halfWidth - 0.2f, groundY + pillarH / 2f, zz))
            Geo.model(world, "archR${d}m", Geo.box(0.18f, pillarH, 0.18f), m, v3(halfWidth + 0.2f, groundY + pillarH / 2f, zz))
            d += 5
            k++
        }
        Geo.model(world, "moon", Geo.sphere(maxOf(0.3f, depth * 0.08f)), Geo.unlit(Geo.hex("#FFF3C4")), v3(0f, groundY + pillarH + depth * 0.1f, -depth))
    }

    // ------------------------------------------------------------------ item 1: Volume deep portal

    fun volumeDeep(depthM: Float) {
        val h = Spike.volume ?: return SpikeLog.w("[1] 先打开 Volume")
        guard("[1] volumeDeep") {
            val V = h.unitM
            val s = h.newScene("1 深门 %.1fm".format(depthM))
            val doorW = 0.6f * V
            val doorH = 0.6f * V
            val doorPos = v3(0f, 0.05f * V, -0.1f * V)
            val w = world(s, "World1-deep", doorPos)
            // corridor: ground slightly below the door's lower edge; size in absolute meters
            corridor(w, depthM, groundY = -doorH / 2f - 0.05f, halfWidth = maxOf(0.35f * V, 0.8f), pillarH = maxOf(0.6f * V, 1.6f))
            door(s, "Door1-volume", w, doorPos, doorW, doorH)
            Geo.frame(s, "Door1-frame", doorPos, doorW, doorH, 0.025f * V, 0.04f * V, Geo.hex("#6B4A2E"))

            // crossing fish: swims from 2 m inside the world out to the front part of the Volume and back
            val fish = Geo.fish(w, "Fish1", 0.14f * V, Geo.hex("#FF7A2E"), v3(0f, 0f, -2f))
            crossable(fish)
            val front = 0.45f * V - doorPos.z // world-local z of a point still inside the Volume front
            var lastSide = 0
            h.addTicker("fish1") { _ ->
                val ph = (h.time * 2f * PI.toFloat() / 9f)
                val z = -2f + (front + 2f) * (0.5f - 0.5f * cos(ph))
                val y = 0.08f * V * sin(ph * 3f)
                Geo.setPos(fish, v3(0.1f * V * sin(ph * 2f), y, z))
                Geo.setEuler(fish, EulerAngles(0f, if (sin(ph) >= 0f) 180f else 0f, 0f))
                val side = if (z > 0f) 1 else -1
                if (side != lastSide) {
                    lastSide = side
                    SpikeLog.i("[1] 鱼 ${if (side > 0) "穿出门 → Volume 内（应在门外可见）" else "回到门内世界"}  z_local=%.2f".format(z))
                }
            }
            // baseline: a normal (non-portal) bar that sticks 1 m out of the Volume's right face
            Geo.model(s, "Baseline-bar", Geo.box(1.0f + 0.2f * V, 0.04f * V, 0.04f * V), Geo.pbr(Geo.hex("#D23C3C")), v3(0.4f * V + 0.5f, -0.38f * V, 0.2f * V))
            SpikeLog.ok(
                "[1] Volume 深门：门 %.2f×%.2f m @%s；门后走廊深 %.1f m（Volume 边长 %.2f m，是其 %.0f 倍）。拱门颜色：5m黄 10m橙 15m红 20m紫 25m青 30m白；尽头有月亮。对照物：红色横杆伸出 Volume 右侧 1 m（普通实体）"
                    .format(doorW, doorH, doorPos.fmt(), depthM, V, depthM / V)
            )
        }
    }

    // ------------------------------------------------------------------ item 2: Stage wall + floor portals

    val WALL_DOOR_POS = v3(-0.7f, 1.15f, -3.0f)
    const val WALL_DOOR_W = 1.2f
    const val WALL_DOOR_H = 1.9f
    private var wallWorld: Entity? = null
    private var floorWorld: Entity? = null
    private val balls = ArrayList<Entity>()

    fun stageDoors() {
        val h = Spike.stage ?: return SpikeLog.w("[2] 先打开 Stage（Mixed）")
        guard("[2] stageDoors") {
            val s = h.newScene("2 墙门+地洞")
            balls.clear()
            // ---- vertical door "in the wall"
            val wallBase = v3(WALL_DOOR_POS.x, 0f, WALL_DOOR_POS.z)
            val w1 = world(s, "World2-wall", wallBase)
            corridor(w1, 40f, groundY = 0f, halfWidth = 2.2f, pillarH = 3.2f)
            // world-side ground collider (local z 0..-40) so balls launched inside roll on something
            w1.addChild(
                Geo.group("World2-wall-groundCol", v3(0f, -0.05f, -20f)).apply {
                    components.set(CollisionComponent(listOf(ShapeResource.createBox(v3(6f, 0.1f, 40f))), PhysicsMaterialResource(0.6f, 0.5f, 0.35f)))
                }
            )
            door(s, "Door2-wall", w1, WALL_DOOR_POS, WALL_DOOR_W, WALL_DOOR_H)
            Geo.frame(s, "Door2-wall-frame", WALL_DOOR_POS, WALL_DOOR_W, WALL_DOOR_H, 0.08f, 0.12f, Geo.hex("#7A5A3A"))
            wallWorld = w1
            // 3 fish swim from 10 m deep, through the door, 2 m into the room, and back
            val wallFish = (0 until 3).map { i ->
                crossable(Geo.fish(w1, "WallFish$i", 0.35f, Geo.hex(listOf("#FF7A2E", "#FFD23F", "#5BC0EB")[i]), v3(0f, 1.2f, -10f)))
            }
            val sides = IntArray(3)
            h.addTicker("wallFish") { _ ->
                wallFish.forEachIndexed { i, f ->
                    val ph = (h.time + i * 2.3f) * 2f * PI.toFloat() / 12f
                    val z = -10f + 12f * (0.5f - 0.5f * cos(ph)) // -10 .. +2 (local; door at 0)
                    Geo.setPos(f, v3(0.35f * sin(ph * 2f + i), 1.0f + 0.25f * i + 0.15f * sin(ph * 3f), z))
                    Geo.setEuler(f, EulerAngles(0f, if (sin(ph) >= 0f) 180f else 0f, 0f))
                    val side = if (z > 0f) 1 else -1
                    if (side != sides[i]) {
                        sides[i] = side
                        if (side > 0) SpikeLog.i("[2] 墙门鱼$i 穿门进入房间（allowEntityCrossing）")
                    }
                }
            }

            // ---- horizontal door on the floor ("凿洞")
            val hc = Spike.FLOOR_HOLE_CENTER
            val w2 = world(s, "World2-floor", hc)
            shaft(w2, 30f, Spike.FLOOR_HOLE + 0.2f)
            // plane faces +Z; pitch -90° → faces +Y (up). doubleSide=false: invisible from below.
            door(s, "Door2-floor", w2, v3(hc.x, 0.004f, hc.z), Spike.FLOOR_HOLE, Spike.FLOOR_HOLE, euler = EulerAngles(-90f, 0f, 0f))
            Geo.frame(s, "Door2-floor-rim", v3(hc.x, 0.015f, hc.z), Spike.FLOOR_HOLE, Spike.FLOOR_HOLE, 0.07f, 0.03f, Geo.hex("#5A5148"), euler = EulerAngles(-90f, 0f, 0f))
            floorWorld = w2
            // fish circling deep in the shaft
            val deep = (0 until 6).map { i -> Geo.fish(w2, "Deep$i", 0.3f, Geo.hex(listOf("#7FD1FF", "#B28DFF", "#FF8FB1", "#9BFF8F", "#FFE08F", "#8FFFF0")[i]), v3(0f, -3f - i * 3.5f, 0f)) }
            // 2 jumping fish (crossable) leap out of the floor into the room
            val jumpers = (0 until 2).map { i -> crossable(Geo.fish(w2, "Jumper$i", 0.32f, Geo.hex(if (i == 0) "#FF5E3A" else "#FFC23A"), v3(0f, -8f, 0f))) }
            val jSide = IntArray(2)
            h.addTicker("floorFish") { _ ->
                deep.forEachIndexed { i, f ->
                    val a = h.time * (0.6f + 0.1f * i) + i
                    Geo.setPos(f, v3(0.45f * cos(a), -3f - i * 3.5f, 0.45f * sin(a)))
                    Geo.setEuler(f, EulerAngles(0f, -a * 180f / PI.toFloat(), 0f))
                }
                jumpers.forEachIndexed { i, f ->
                    // 7 s cycle: rise from -8 m to +1.6 m above the floor and fall back (parabola-ish)
                    val t = ((h.time + i * 3.5f) % 7f) / 7f
                    val y = -8f + 9.6f * sin(t * PI.toFloat())
                    val x = (t - 0.5f) * 0.9f * (if (i == 0) 1f else -1f)
                    Geo.setPos(f, v3(x, y, 0.15f * (if (i == 0) 1f else -1f)))
                    Geo.setEuler(f, EulerAngles(if (t < 0.5f) 70f else -70f, 90f, 0f))
                    val side = if (y > 0f) 1 else -1
                    if (side != jSide[i]) {
                        jSide[i] = side
                        if (side > 0) SpikeLog.i("[2] 地洞鱼$i 跃出地面（y_local=%.2f）".format(y))
                    }
                }
            }
            h.onCollision { a, b -> onBallCollision(a, b) }
            SpikeLog.ok(
                "[2] Stage 门已建：墙门 ${WALL_DOOR_W}×${WALL_DOOR_H} m @${WALL_DOOR_POS.fmt()}（后面 40 m 走廊）；地洞 ${Spike.FLOOR_HOLE}×${Spike.FLOOR_HOLE} m @${hc.fmt()}（水平门 doubleSide=false，下面 30 m 深井）"
            )
        }
    }

    /** Vertical shaft from y=0 down to -depth, square cross-section [size], rings every 3 m, glow at the bottom. */
    private fun shaft(world: Entity, depth: Float, size: Float) {
        val top = Geo.hex("#2E8FA8")
        val bottom = Geo.hex("#06142E")
        val seg = 2f
        var y = 0f
        var i = 0
        while (y > -depth) {
            val t = -y / depth
            val m = Geo.unlit(Geo.lerp(top, bottom, t))
            val cy = y - seg / 2f
            Geo.model(world, "wallN$i", Geo.box(size, seg, 0.05f), m, v3(0f, cy, -size / 2f))
            Geo.model(world, "wallS$i", Geo.box(size, seg, 0.05f), m, v3(0f, cy, size / 2f))
            Geo.model(world, "wallW$i", Geo.box(0.05f, seg, size), m, v3(-size / 2f, cy, 0f))
            Geo.model(world, "wallE$i", Geo.box(0.05f, seg, size), m, v3(size / 2f, cy, 0f))
            y -= seg
            i++
        }
        var ry = -3f
        var k = 0
        while (ry > -depth) {
            Geo.frame(world, "ring$k", v3(0f, ry, 0f), size - 0.16f, size - 0.16f, 0.06f, 0.06f, Geo.lerp(Geo.hex("#7FFFE6"), Geo.hex("#2A5FFF"), -ry / depth), euler = EulerAngles(-90f, 0f, 0f), isUnlit = true)
            ry -= 3f
            k++
        }
        Geo.model(world, "abyssGlow", Geo.sphere(0.5f), Geo.unlit(Geo.hex("#FFF0A0")), v3(0f, -depth, 0f))
    }

    // ------------------------------------------------------------------ item 2b: physics balls through portals

    private val ballMat = PhysicsMaterialResource(0.5f, 0.4f, 0.55f)

    private fun physicsBall(world: Entity, name: String, localPos: Vector3, v: Vector3, color: String): Entity {
        val r = 0.12f
        val b = Geo.model(world, name, Geo.sphere(r), Geo.pbr(Geo.hex(color), 0.4f), localPos)
        b.components.set(CollisionComponent(listOf(ShapeResource.createSphere(r)), ballMat))
        b.components.set(
            RigidBodyComponent().apply {
                massProperties = MassProperties(0.4f, Vector3.ZERO, Vector3(0.004f, 0.004f, 0.004f), Quat.identity())
                rigidBodyMode = RigidBodyMode.DYNAMIC
                isAffectedByGravity = true
                collisionDetectionMode = CollisionDetectionMode.CONTINUOUS
            }
        )
        crossable(b)
        b.components.set(PhysicsVelocityComponent(v, Vector3(0f, 2f, 0f)))
        balls += b
        while (balls.size > 12) {
            val old = balls.removeAt(0)
            guard("destroy old ball") { if (old.valid) old.destroy(true) }
        }
        return b
    }

    /** Logs where a ball is (Stage frame) every 0.25 s for 3 s, plus the frame where it crosses the door plane. */
    private fun traceBall(h: Host, b: Entity, label: String, crossed: (Vector3) -> Boolean) {
        val tag = "trace-${b.id}"
        var t = 0f
        var nextLog = 0f
        var didCross = false
        h.addTicker(tag) { dt ->
            t += dt
            if (!b.valid) return@addTicker h.removeTicker(tag)
            val p = b.convertPositionTo(Vector3.ZERO, h.root)
            if (!didCross && crossed(p)) {
                didCross = true
                SpikeLog.ok("[2] $label 穿过门平面 @t=%.2fs pos=%s（物理继续？看下一行位置是否连续变化）".format(t, p.fmt()))
            }
            if (t >= nextLog) {
                nextLog += 0.25f
                SpikeLog.i("[2] $label t=%.2fs pos(Stage)=%s".format(t, p.fmt()))
            }
            if (t > 3f) h.removeTicker(tag)
        }
    }

    private fun onBallCollision(a: Entity?, b: Entity?) {
        val ball = listOfNotNull(a, b).firstOrNull { it in balls } ?: return
        val other = listOfNotNull(a, b).firstOrNull { it !== ball }
        val h = Spike.stage ?: return
        SpikeLog.ok("[2] 球碰撞 Enter：${ball.getName()} ↔ ${other?.getName()} @Stage ${ball.convertPositionTo(Vector3.ZERO, h.root).fmt()}")
    }

    fun launchWallBall() {
        val h = Spike.stage ?: return SpikeLog.w("[2] 先打开 Stage")
        val w = wallWorld?.takeIf { it.valid } ?: return SpikeLog.w("[2] 先点「建墙门+地洞」")
        guard("[2] wall ball") {
            val b = physicsBall(w, "WallBall${balls.size}", v3(0f, 0.8f, -4f), v3(0.3f, 4.0f, 6.0f), "#E8E8E8")
            SpikeLog.i("[2] 墙门物理球：从门后 4 m 以 v=(0.3,4,6) 射出（Dynamic + PortalCrossable + PhysicsVelocity），预计约 0.67 s 时穿门、约 1 s 落在房间地面")
            traceBall(h, b, "墙门球") { p -> p.z > WALL_DOOR_POS.z }
        }
    }

    fun launchFloorBall() {
        val h = Spike.stage ?: return SpikeLog.w("[2] 先打开 Stage")
        val w = floorWorld?.takeIf { it.valid } ?: return SpikeLog.w("[2] 先点「建墙门+地洞」")
        guard("[2] floor ball") {
            val b = physicsBall(w, "FloorBall${balls.size}", v3(0f, -5f, 0f), v3(0.9f, 11f, 0.4f), "#FFB0D0")
            SpikeLog.i("[2] 地洞物理球：从地下 5 m 以 v=(0.9,11,0.4) 向上射出，预计 0.63 s 穿出地面、最高约 1.2 m、约 1.6 s 落在洞旁地板上")
            traceBall(h, b, "地洞球") { p -> p.y > 0f }
        }
    }

    // ------------------------------------------------------------------ item 3: PASSTHROUGH background

    /**
     * Three doors side by side in Volume or Stage: A = sparse world + PASSTHROUGH, C = same world + SOLID_COLOR
     * (reference), B = EMPTY world + PASSTHROUGH placed in front of a virtual sphere (occluder test).
     */
    fun passthrough(inStage: Boolean) {
        val h = (if (inStage) Spike.stage else Spike.volume) ?: return SpikeLog.w("[3] 先打开 ${if (inStage) "Stage" else "Volume"}")
        guard("[3] passthrough") {
            val u = if (inStage) 2.0f else h.unitM
            val c = if (inStage) v3(0f, 1.3f, -2.4f) else Vector3.ZERO
            val s = h.newScene("3 PASSTHROUGH 门")
            fun sparse(name: String, pos: Vector3): Entity {
                val w = world(s, name, pos)
                listOf("#FF5E5E", "#5EFF9B", "#5EB0FF", "#FFD25E").forEachIndexed { i, col ->
                    val cube = Geo.model(w, "$name-cube$i", Geo.box(0.06f * u, 0.06f * u, 0.06f * u), Geo.unlit(Geo.hex(col)), v3((i - 1.5f) * 0.07f * u, 0.04f * u * sin(i.toFloat()), -0.25f * u - i * 0.15f * u))
                    h.addTicker("spin$name$i") { _ -> Geo.setEuler(cube, EulerAngles(h.time * 40f + i * 20f, h.time * 60f, 0f)) }
                }
                return w
            }
            val dw = 0.32f * u
            val pa = c + v3(-0.24f * u, 0.14f * u, -0.05f * u)
            val pc = c + v3(0.24f * u, 0.14f * u, -0.05f * u)
            val wa = sparse("WorldA", pa)
            val wc = sparse("WorldC", pc)
            door(s, "DoorA-PASSTHROUGH", wa, pa, dw, dw, background = PortalBackgroundMode.PASSTHROUGH)
            door(s, "DoorC-SOLID", wc, pc, dw, dw, background = PortalBackgroundMode.SOLID_COLOR)
            Geo.frame(s, "FrameA", pa, dw, dw, 0.015f * u, 0.02f * u, Geo.hex("#3FA9F5"))
            Geo.frame(s, "FrameC", pc, dw, dw, 0.015f * u, 0.02f * u, Geo.hex("#AAAAAA"))
            // occluder test: empty world, PASSTHROUGH, in front of an orange sphere
            val pb = c + v3(0f, -0.22f * u, 0.12f * u)
            val wb = world(s, "WorldB-empty", pb)
            door(s, "DoorB-empty-PASSTHROUGH", wb, pb, 0.16f * u, 0.16f * u, background = PortalBackgroundMode.PASSTHROUGH)
            val ball = Geo.model(s, "Occludee", Geo.sphere(0.13f * u), Geo.pbr(Geo.hex("#FF8A1F"), 0.5f), c + v3(0f, -0.22f * u, -0.12f * u))
            h.addTicker("occludee") { _ -> Geo.setPos(ball, c + v3(0.12f * u * sin(h.time * 0.8f), -0.22f * u, -0.12f * u)) }
            val where = if (inStage) "Stage（${Spike.stageMode}）" else "Volume（Shared Space）"
            SpikeLog.ok("[3] $where：左=A 稀疏世界+PASSTHROUGH（蓝框），右=C 同世界+SOLID_COLOR（灰框），下=B 空世界+PASSTHROUGH 挡在橙球前（遮挡体测试）")
            Spike.portals.filter { it.valid }.forEach { e ->
                guard("read bg") { SpikeLog.i("[3] ${e.getName()} backgroundMode 读回 = ${e.components.get<PortalComponent>()?.backgroundMode}") }
            }
        }
    }
}
