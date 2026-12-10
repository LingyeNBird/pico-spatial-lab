package com.pico.huabi

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Ink splashes, ink puffs and severed halves. Simple manual ballistics (no physics engine), hard cap on
 * live entities so a 30-minute session cannot grow without bound.
 */
object Fx {
    private const val MAX = 70
    private val rnd = Random(11)

    private class Piece(val e: Entity, val p: V, val v: V, var life: Float, val r: Float, val floorY: Float, val spin: Float, val splashOnLand: Boolean) {
        var landed = false
        var t = 0f
        var rot = 0f
    }

    private val pieces = ArrayList<Piece>()
    val live: Int get() = pieces.size

    fun clear() {
        pieces.forEach { Geo.destroy(it.e) }
        pieces.clear()
    }

    /** Forget without destroying (the Stage subtree is already gone). */
    fun forget() = pieces.clear()

    private fun add(pc: Piece) {
        pieces += pc
        while (pieces.size > MAX) Geo.destroy(pieces.removeAt(0).e)
    }

    /** A burst of [n] ink drops at [at] (rig coords) under [parent]; [up] scales the vertical kick. */
    fun splash(parent: Entity?, at: V, n: Int, speed: Float = 1.6f, up: Float = 1f, floorY: Float = 0f, dirZ: Float = 0f) {
        if (parent == null) return
        guard("Fx.splash") {
            for (i in 0 until n) {
                val r = 0.015f + rnd.nextFloat() * 0.03f
                val e = Geo.model(parent, "Ink", Geo.unitSphere, Geo.unlit(InkWorld.INK), at.vec(), scale = Vector3(r * 2f))
                val a = rnd.nextFloat() * 6.283f
                val s = speed * (0.4f + rnd.nextFloat() * 0.8f)
                val v = V(cos(a) * s, up * (1.2f + rnd.nextFloat() * 2.2f), sin(a) * s * 0.6f + dirZ * (0.5f + rnd.nextFloat()))
                add(Piece(e, at.copy(), v, 2.6f, r, floorY, 0f, false))
            }
        }
    }

    /** A flat ink stain on the floor that fades (shrinks) away. */
    fun stain(parent: Entity?, at: V, size: Float, floorY: Float = 0f) {
        if (parent == null) return
        guard("Fx.stain") {
            val e = Geo.model(parent, "Stain", Geo.unitSphere, Geo.unlit(InkWorld.INK), v3(at.x, floorY + 0.004f, at.z), scale = v3(size, 0.008f, size * 0.8f))
            val pc = Piece(e, V(at.x, floorY + 0.004f, at.z), V(), 2.2f, size, floorY, 0f, false)
            pc.landed = true
            add(pc)
        }
    }

    /** The outside half of a 妖 cut by the scroll: head + clawing arm tumbling to the floor. */
    fun severed(parent: Entity?, at: V, yaw: Float) {
        if (parent == null) return
        guard("Fx.severed") {
            val g = Geo.group("Severed", at.vec(), EulerAngles(0f, yaw, 0f))
            val ink = Geo.unlit("#151414")
            Geo.model(g, "SevHead", Geo.unitSphere, ink, v3(0f, 0.5f, 0.06f), scale = v3(0.22f, 0.19f, 0.2f))
            Geo.model(g, "SevEyeL", Geo.sphere(0.022f), Geo.unlit(InkWorld.VERMILION), v3(-0.05f, 0.51f, 0.15f))
            Geo.model(g, "SevEyeR", Geo.sphere(0.022f), Geo.unlit(InkWorld.VERMILION), v3(0.05f, 0.51f, 0.15f))
            Geo.model(g, "SevFront", Geo.unitSphere, ink, v3(0f, 0.28f, 0.06f), scale = v3(0.3f, 0.34f, 0.12f))
            Geo.model(g, "SevArmL", Geo.capsule(0.2f, 0.028f), ink, v3(-0.15f, 0.36f, 0.14f), euler = EulerAngles(80f, 0f, 0f))
            Geo.model(g, "SevArmR", Geo.capsule(0.2f, 0.028f), ink, v3(0.15f, 0.36f, 0.14f), euler = EulerAngles(80f, 0f, 0f))
            parent.addChild(g)
            add(Piece(g, at.copy(), V(0f, 0.6f, 0.9f), 3.0f, 0.25f, 0f, 260f, true))
        }
    }

    fun tick(dt: Float) {
        if (pieces.isEmpty()) return
        val it = pieces.iterator()
        val spawn = ArrayList<V>()
        while (it.hasNext()) {
            val pc = it.next()
            pc.t += dt
            pc.life -= dt
            if (!pc.e.valid || pc.life <= 0f) {
                Geo.destroy(pc.e)
                it.remove()
                continue
            }
            if (!pc.landed) {
                pc.v.y -= 9.8f * dt
                pc.p.add(pc.v, dt)
                pc.rot += pc.spin * dt
                if (pc.p.y <= pc.floorY) {
                    pc.p.y = pc.floorY
                    pc.landed = true
                    if (pc.splashOnLand) {
                        spawn += pc.p.copy()
                        pc.life = 0.01f
                    } else {
                        pc.life = minOf(pc.life, 1.6f)
                    }
                }
                Geo.tf(pc.e)?.apply {
                    position = pc.p.vec()
                    if (pc.spin != 0f) eulerAngles = EulerAngles(pc.rot, 0f, pc.rot * 0.3f)
                    else if (pc.landed) scaleVector = v3(pc.r * 3.2f, 0.01f, pc.r * 3.2f)
                }
            } else {
                // stains shrink away during their last second
                val k = (pc.life / 1f).coerceIn(0f, 1f)
                if (k < 1f) {
                    val s = pc.r * (if (pc.e.getName() == "Stain") 1f else 3.2f) * k
                    Geo.tf(pc.e)?.scaleVector = v3(s, 0.008f, s * 0.8f)
                }
            }
        }
        val fx = Painting.fxRoot
        spawn.forEach { at ->
            splash(fx, at, 7, speed = 1.2f, up = 0.5f)
            stain(fx, at, 0.35f)
        }
    }
}
