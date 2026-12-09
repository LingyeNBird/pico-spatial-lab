package com.pico.spike.portal

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.PhysicsVelocityComponent
import com.pico.spatial.core.ecs.RigidBodyComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionDetectionMode
import com.pico.spatial.core.ecs.simulation.MassProperties
import com.pico.spatial.core.ecs.simulation.RigidBodyMode
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.abs

/**
 * Item 7: a Dynamic ball leaves the Volume through its front face at speed and continues in the Stage.
 * Handover = official moveAcrossContainersTo recipe (convert*To + setParent + TransformComponent) plus a
 * manual PhysicsVelocityComponent with the velocity converted into Stage space.
 */
object BreakOut {
    private val mat = PhysicsMaterialResource(0.5f, 0.4f, 0.5f)
    private var ball: Entity? = null
    var resetRigidBody = false
    private var launchNanos = 0L

    fun buildVolume() {
        val h = Spike.volume ?: return SpikeLog.w("[7] 先打开 Volume")
        guard("[7] breakout scene") {
            val V = h.unitM
            val s = h.newScene("7 破窗")
            // a back "shelf" floor inside the Volume (collider + visible)
            val fy = -0.4f * V
            val floor = Geo.model(s, "VolFloor", Geo.box(0.9f * V, 0.02f * V, 0.5f * V), Geo.pbr(Geo.hex("#8D6E63")), v3(0f, fy, -0.2f * V))
            floor.components.set(CollisionComponent(listOf(ShapeResource.createBox(v3(0.9f * V, 0.02f * V, 0.5f * V))), mat))
            // a "window" frame drawn on the front face, to show where the boundary is
            Geo.frame(s, "FrontWindow", v3(0f, 0f, 0.47f * V), 0.86f * V, 0.86f * V, 0.02f * V, 0.01f * V, Geo.hex("#90CAF9"))
            h.onSceneClear { ball = null }
            SpikeLog.ok("[7] 破窗场景已建：Volume 后部有木台，前面蓝框 = Volume 前边界。建议先开 Stage(Mixed)，再点「发射」")
        }
    }

    fun launch(alsoOpenStage: Boolean = false) {
        val h = Spike.volume ?: return SpikeLog.w("[7] 先打开 Volume")
        val s = h.scene
        if (s == null || Spike.volumeScene != "7 破窗") buildVolume()
        val scene = h.scene ?: return
        guard("[7] launch") {
            ball?.let { old -> guard("destroy old ball") { if (old.valid) old.destroy(true) } }
            val V = h.unitM
            val r = 0.035f * V
            val b = Geo.model(scene, "BreakBall", Geo.sphere(r), Geo.pbr(Geo.hex("#FF7043"), 0.35f), v3(0f, -0.25f * V, -0.3f * V))
            b.components.set(CollisionComponent(listOf(ShapeResource.createSphere(r)), mat))
            b.components.set(rigidBody())
            val v0 = v3(0.1f * V, 1.8f, 2.2f * V)
            b.components.set(PhysicsVelocityComponent(v0, v3(3f, 0f, 0f)))
            ball = b
            launchNanos = System.nanoTime()
            SpikeLog.ok("[7] 发射：v0(Volume)=${v0.fmt()} m/s，Stage ${if (Spike.stageOpen) "已打开" else "未打开"}；转移策略=${if (resetRigidBody) "重设 RigidBody+Collision" else "只设速度"}")
            track(h, b)
        }
    }

    private fun rigidBody() =
        RigidBodyComponent().apply {
            massProperties = MassProperties(0.3f, Vector3.ZERO, Vector3(0.002f, 0.002f, 0.002f), Quat.identity())
            rigidBodyMode = RigidBodyMode.DYNAMIC
            isAffectedByGravity = true
            collisionDetectionMode = CollisionDetectionMode.CONTINUOUS
        }

    /** Volume-side tracker: velocity estimate from Δp/dt, boundary detection, handover. */
    private fun track(h: Host, b: Entity) {
        val V = h.unitM
        val lim = 0.46f * V
        var prev: Vector3? = null
        var vEst = Vector3.ZERO
        var t = 0f
        var missedLogged = false
        h.removeTicker("breakout")
        h.addTicker("breakout") { dt ->
            if (!b.valid || b !== ball) return@addTicker h.removeTicker("breakout")
            t += dt
            val p = b.convertPositionTo(Vector3.ZERO, h.root)
            prev?.let { if (dt > 0f) vEst = (p - it) / dt }
            prev = p
            val out = p.z > lim || abs(p.x) > lim || p.y > lim || p.y < -lim
            if (!out) return@addTicker
            val st = Spike.stage
            if (st == null) {
                if (!missedLogged) {
                    missedLogged = true
                    SpikeLog.w("[7] 球在 t=%.2fs 到达 Volume 边界 %s，但 Stage 还没就绪 → 无法转移（球会被 Volume 边界裁掉）".format(t, p.fmt()))
                }
                if (t > 4f) h.removeTicker("breakout")
                return@addTicker
            }
            h.removeTicker("breakout")
            handover(b, h, st, p, vEst, t)
        }
    }

    private fun handover(b: Entity, vol: Host, st: Host, pVol: Vector3, vVol: Vector3, tFlight: Float) {
        guard("[7] handover") {
            val anchor = st.root
            val t0 = System.nanoTime()
            val vComp = guard("read PhysicsVelocityComponent") { b.components.get<PhysicsVelocityComponent>()?.linearVelocity }
            val pS = b.convertPositionTo(Vector3.ZERO, anchor)
            val rS = b.convertRotationTo(Quat.identity(), anchor)
            val sS = b.convertScaleTo(Vector3.ONE, anchor)
            val vS = vol.root.convertPositionTo(pVol + vVol, anchor) - vol.root.convertPositionTo(pVol, anchor)
            val parented = b.setParent(anchor)
            b.components.set(
                TransformComponent().apply {
                    position = pS
                    quaternion = rS
                    scaleVector = sS
                }
            )
            if (resetRigidBody) {
                b.components.remove(RigidBodyComponent::class.java)
                b.components.set(CollisionComponent(listOf(ShapeResource.createSphere(0.035f * vol.unitM)), mat))
                b.components.set(rigidBody())
            }
            b.components.set(PhysicsVelocityComponent(vS, v3(3f, 0f, 0f)))
            val ms = (System.nanoTime() - t0) / 1e6
            val hasRb = b.components.get<RigidBodyComponent>() != null
            SpikeLog.ok(
                "[7] 转移完成 (%.2f ms) 飞行 %.2fs：setParent=%s RigidBody仍在=%s\n  Volume: p=%s v估=%s |v|=%.2f  PhysicsVelocityComponent读回=%s\n  Stage : p=%s v=%s |v|=%.2f scale=%s"
                    .format(ms, tFlight, parented, hasRb, pVol.fmt(), vVol.fmt(), vVol.length(), vComp?.fmt(), pS.fmt(), vS.fmt(), vS.length(), sS.fmt())
            )
            followInStage(st, b, pS, vS)
        }
    }

    /** Stage-side check: is the first Stage frame continuous with the handover pose/velocity? */
    private fun followInStage(st: Host, b: Entity, p0: Vector3, v0: Vector3) {
        var frame = 0
        var t = 0f
        var prev = p0
        var nextLog = 0.25f
        var landed = false
        st.removeTicker("breakout-follow")
        st.onCollision { a, c ->
            if (!landed && (a === b || c === b)) {
                landed = true
                SpikeLog.ok("[7] Stage 中落地（CollisionEvents.Enter）t=%.2fs @%s".format(t, b.convertPositionTo(Vector3.ZERO, st.root).fmt()))
            }
        }
        st.addTicker("breakout-follow") { dt ->
            if (!b.valid) return@addTicker st.removeTicker("breakout-follow")
            frame++
            t += dt
            val p = b.convertPositionTo(Vector3.ZERO, st.root)
            val v = if (dt > 0f) (p - prev) / dt else Vector3.ZERO
            if (frame <= 3) {
                val expected = p0 + v0 * t
                SpikeLog.i(
                    "[7] Stage 第${frame}帧 dt=%.1fms p=%s 预期≈%s 偏差=%.3f m  v实测=%s |v|=%.2f"
                        .format(dt * 1000f, p.fmt(), expected.fmt(), (p - expected).length(), v.fmt(), v.length())
                )
                if (frame == 3) {
                    val stalled = v.length() < 0.2f * v0.length()
                    if (stalled) SpikeLog.e("[7] 转移后速度几乎为 0 → 刚体状态被重置/速度未生效（试试「转移策略：重设 RigidBody」）")
                    else SpikeLog.ok("[7] 转移后物理继续运动（|v| %.2f → %.2f）".format(v0.length(), v.length()))
                }
            } else if (t >= nextLog) {
                nextLog += 0.25f
                SpikeLog.i("[7] Stage t=%.2fs p=%s".format(t, p.fmt()))
            }
            prev = p
            if (t > 3f) st.removeTicker("breakout-follow")
        }
    }
}
