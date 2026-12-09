package com.pico.spike.portal

import com.pico.spatial.core.ecs.DynamicShadowComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SpotLightComponent
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Item 4: "shadow arrives first". A paper screen + floor receive dynamic shadows from a spot light;
 * between them a "monster" whose parts have DynamicShadowComponent(shadowOnly=true): invisible body,
 * visible shadow. A normal visible cube casts a reference shadow.
 */
object ShadowScene {
    private val monsterParts = ArrayList<Entity>()
    private var light: Entity? = null
    private var shadowOnly = true
    private var intensityIdx = 1
    private val INTENSITIES = floatArrayOf(5000f, 20000f, 80000f, 300000f)

    fun build(inStage: Boolean) {
        val h = (if (inStage) Spike.stage else Spike.volume) ?: return SpikeLog.w("[4] 先打开 ${if (inStage) "Stage" else "Volume"}")
        guard("[4] shadow scene") {
            val u = if (inStage) 2.0f else h.unitM
            val c = if (inStage) v3(0f, 1.3f, -2.2f) else Vector3.ZERO
            val s = h.newScene("4 shadowOnly")
            monsterParts.clear()
            shadowOnly = true

            // receivers
            val paper = Geo.model(s, "PaperScreen", Geo.plane(1.1f * u, 0.8f * u), Geo.pbr(Geo.hex("#F2E8D5"), 1f), c + v3(0f, 0.05f * u, -0.42f * u))
            paper.components.set(DynamicShadowComponent(false, true, false))
            val floor = Geo.model(s, "ShadowFloor", Geo.box(1.1f * u, 0.02f * u, 0.85f * u), Geo.pbr(Geo.hex("#9A948A"), 1f), c + v3(0f, -0.36f * u, 0f))
            floor.components.set(DynamicShadowComponent(false, true, false))

            // spot light in front, shining along its default -Z toward the screen
            val l = Geo.group("SpotLight", c + v3(0f, 0.08f * u, 0.46f * u), EulerAngles(-4f, 0f, 0f))
            l.components.set(SpotLightComponent(Color4(1f, 0.92f, 0.8f, 1f), INTENSITIES[intensityIdx], 3f * u, 25f, 40f, true))
            s.addChild(l)
            light = l
            // tiny visible bulb so the user sees where the light is
            Geo.model(l, "bulb", Geo.sphere(0.02f * u), Geo.unlit(Geo.hex("#FFF6C0")), v3(0f, 0f, 0.03f * u))
                .components.set(DynamicShadowComponent(false, false, false))

            // the shadow-only monster (body, head, two ears, two arms)
            val m = Geo.group("Monster", c)
            s.addChild(m)
            val mat = Geo.pbr(Geo.hex("#3C7A3C"))
            fun part(name: String, mesh: com.pico.spatial.core.ecs.resource.MeshResource, p: Vector3, e: EulerAngles? = null) {
                val pe = Geo.model(m, name, mesh, mat, p, e)
                pe.components.set(DynamicShadowComponent(true, false, true))
                monsterParts += pe
            }
            part("body", Geo.sphere(0.09f * u), v3(0f, 0f, 0f))
            part("head", Geo.sphere(0.06f * u), v3(0f, 0.13f * u, 0f))
            part("earL", Geo.box(0.025f * u, 0.08f * u, 0.02f * u), v3(-0.04f * u, 0.2f * u, 0f), EulerAngles(0f, 0f, 20f))
            part("earR", Geo.box(0.025f * u, 0.08f * u, 0.02f * u), v3(0.04f * u, 0.2f * u, 0f), EulerAngles(0f, 0f, -20f))
            part("armL", Geo.box(0.12f * u, 0.025f * u, 0.025f * u), v3(-0.13f * u, 0.03f * u, 0f), EulerAngles(0f, 0f, 30f))
            part("armR", Geo.box(0.12f * u, 0.025f * u, 0.025f * u), v3(0.13f * u, 0.03f * u, 0f), EulerAngles(0f, 0f, -30f))

            // reference: a normal visible cube casting a normal shadow
            val ref = Geo.model(s, "RefCube", Geo.box(0.08f * u, 0.08f * u, 0.08f * u), Geo.pbr(Geo.hex("#D9534F")), c + v3(0.33f * u, -0.05f * u, -0.1f * u))
            ref.components.set(DynamicShadowComponent(true, false, false))

            var lastNear = false
            h.addTicker("monster") { _ ->
                // 10 s cycle: from near the screen (small sharp shadow) to near the light (huge shadow)
                val t = (h.time * 2f * PI.toFloat() / 10f)
                val k = 0.5f - 0.5f * cos(t)
                val z = -0.32f * u + k * 0.6f * u
                Geo.setPos(m, c + v3(0.08f * u * sin(t * 1.7f), 0.02f * u, z))
                Geo.setEuler(m, EulerAngles(0f, 15f * sin(t * 2.3f), 8f * sin(t * 3.1f)))
                Geo.setEuler(ref, EulerAngles(h.time * 30f, h.time * 45f, 0f))
                val near = k > 0.8f
                if (near != lastNear) {
                    lastNear = near
                    SpikeLog.i("[4] 怪物${if (near) "靠近灯 → 屏上影子应变大变虚" else "远离灯 → 影子变小变清晰"}（本体应始终不可见）")
                }
            }
            h.onSceneClear { monsterParts.clear(); light = null }
            SpikeLog.ok(
                "[4] shadowOnly 场景（${if (inStage) "Stage" else "Volume"}，u=%.2f m）：SpotLight(intensity=%.0f, castsShadow=true) → 绿怪物 6 个部件 DynamicShadowComponent(casts,!receives,shadowOnly=true)；纸屏+地板 receives；右侧红方块为普通投影对照"
                    .format(u, INTENSITIES[intensityIdx])
            )
        }
    }

    fun toggleShadowOnly() {
        if (monsterParts.isEmpty()) return SpikeLog.w("[4] 先打开 shadowOnly 场景")
        shadowOnly = !shadowOnly
        monsterParts.forEach { p ->
            guard("set shadowOnly") {
                val d = p.components.get<DynamicShadowComponent>() ?: DynamicShadowComponent(true, false, shadowOnly)
                d.shadowOnlyEnabled = shadowOnly
                p.components.set(d)
            }
        }
        val readBack = guard("read") { monsterParts.first().components.get<DynamicShadowComponent>()?.shadowOnlyEnabled }
        SpikeLog.ok("[4] shadowOnly → $shadowOnly（读回 $readBack）：${if (shadowOnly) "怪物本体应隐身，只剩影子" else "怪物本体应可见"}")
    }

    fun cycleIntensity() {
        val l = light ?: return SpikeLog.w("[4] 先打开 shadowOnly 场景")
        intensityIdx = (intensityIdx + 1) % INTENSITIES.size
        guard("set intensity") {
            val sc = l.components.get<SpotLightComponent>() ?: return@guard
            sc.intensity = INTENSITIES[intensityIdx]
            l.components.set(sc)
            SpikeLog.i("[4] SpotLight intensity → %.0f（读回 %.0f）".format(INTENSITIES[intensityIdx], sc.intensity))
        }
    }
}
