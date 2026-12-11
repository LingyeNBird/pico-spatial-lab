package com.pico.greyc2

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import kotlin.math.min
import kotlin.math.sin

/** 太阳窗口（竖长 Volume 0.40 × 0.70 × 0.16）：一个发光的太阳球，应用内 3D 拖动，逐帧跟手。 */
@Composable
fun SunContent() {
    val context = LocalContext.current
    val density = LocalDensity.current
    val converter = LocalPhysicalLengthConverter.current
    val mPerPx = with(density) { converter.dpToLength(1000f.toDp(), LengthUnit.Meters) } / 1000f
    DisposableEffect(Unit) {
        Hub.ui { Hub.sunOpen = true }
        GLog.i("太阳窗口 Volume 已打开（拖动换算：每像素 %.5f m）".format(mPerPx))
        onDispose { SunScene.dispose() }
    }
    SpatialView(
        modifier =
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectSpatialTapGesture(context, TargetEntity.any { e -> (guard("n") { e.getName() } ?: "") == "SunHit" }) { _ ->
                        GLog.evt("捏了一下太阳（没拖）")
                    }
                }
                .pointerInput(Unit) {
                    detectSpatialDragGesture(
                        context,
                        TargetEntity.any { e -> (guard("n") { e.getName() } ?: "") == "SunHit" },
                        onDragStart = { _, _ -> Game.post { Game.dragStart() } },
                        onDragEnd = { Game.post { Game.dragEnd(false) } },
                        onDragCancel = { Game.post { Game.dragEnd(true) } },
                    ) { v ->
                        val d = v.dragAmount
                        // px → m. x as is, y flipped (same convention as greybox-c1 / official HomeStage). z: SDK says the
                        // delta is 3D; sign unverified → only used when the "前后拖动" switch is on.
                        val dx = (d.x * mPerPx).toDouble()
                        val dy = (-d.y * mPerPx).toDouble()
                        val dz = if (Exp.zDrag) (d.z * mPerPx).toDouble() else 0.0
                        Game.post { Game.dragDelta(dx, dy, dz) }
                    }
                },
    ) { content, _ ->
        SunScene.build(content)
    }
}

object SunScene {
    private val subs = ArrayList<Cancellable>()
    private var root: Entity? = null
    private var sunG: Entity? = null
    private var halo: Entity? = null
    private var arrow: Entity? = null
    private val needle = arrayOfNulls<Entity>(2)
    private val needleMat = arrayOfNulls<UnlitMaterial>(2)
    private val needleShown = arrayOfNulls<String>(2)
    private val stick = arrayOfNulls<Entity>(2)
    private val bead = arrayOfNulls<Entity>(2)
    private var t = 0.0

    fun build(content: SpatialViewContent) {
        guard("build sun") {
            val r = Geo.group("SunRoot")
            content.addEntity(r)
            root = r
            // travel frame (behind the sun) so the reach is readable
            val fm = Geo.unlit("#4A4F60")
            val fx = (C.SUN_X + C.SUN_R).toFloat()
            val fy = (C.SUN_Y + C.SUN_R).toFloat()
            val z = -0.045f
            Geo.model(r, "FrameT", Geo.box(2 * fx, 0.003f, 0.003f), fm, Vector3(0f, fy, z))
            Geo.model(r, "FrameB", Geo.box(2 * fx, 0.003f, 0.003f), fm, Vector3(0f, -fy, z))
            Geo.model(r, "FrameL", Geo.box(0.003f, 2 * fy, 0.003f), fm, Vector3(-fx, 0f, z))
            Geo.model(r, "FrameR", Geo.box(0.003f, 2 * fy, 0.003f), fm, Vector3(fx, 0f, z))
            val g = Geo.group("Sun", Game.sun.v3())
            r.addChild(g)
            Geo.model(g, "SunBall", Geo.sphere(C.SUN_R.toFloat()), Geo.unlit("#FFC233"), Vector3.ZERO)
            Geo.model(g, "SunCore", Geo.sphere(C.SUN_R.toFloat() * 0.7f), Geo.unlit("#FFF3C0"), Vector3(0f, 0f, 0.012f))
            halo = Geo.model(g, "SunHalo", Geo.sphere(C.HALO_R.toFloat()), Geo.mist(Geo.hex("#FFD966"), 0.28f).also { it.toGlobal() }, Vector3.ZERO)
            val hit = Geo.group("SunHit")
            g.addChild(hit)
            Geo.hittable(hit, Vector3(0.09f, 0.09f, 0.09f))
            sunG = g
            // "drag me up" ghost arrow
            val a = Geo.group("Arrow")
            r.addChild(a)
            val am = Geo.mist(Geo.hex("#FFFFFF"), 0.55f).also { it.toGlobal() }
            Geo.model(a, "ArrowHead", Geo.cone(0.03f, 0.016f), am, Vector3(0f, 0.03f, 0f))
            Geo.model(a, "ArrowShaft", Geo.cylinder(0.035f, 0.005f), am, Vector3(0f, 0f, 0f))
            a.enabled = false
            arrow = a
            // light needles (optional, design §2.2): a short stick from the sun toward each island, coloured by its 时辰
            for (i in 0..1) {
                val ng = Geo.group("Needle$i")
                g.addChild(ng)
                val m = Geo.unlitOwn(Geo.hex("#FFFFFF")).also { it.toGlobal() }
                needleMat[i] = m
                stick[i] = Geo.model(ng, "NeedleStick$i", Geo.cylinder(1f, 0.0025f), m, Vector3(0f, 0f, 0.04f), EulerAngles(90f, 0f, 0f), Vector3(1f, 0.08f, 1f))
                bead[i] = Geo.model(ng, "NeedleBead$i", Geo.sphere(0.006f), Geo.unlit(if (i == 0) "#3A6FD8" else "#E05A9A"), Vector3(0f, 0f, 0.08f))
                ng.enabled = false
                needle[i] = ng
            }
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        Game.frame(Game.SRC_SUN, ev.deltaTime)
                        tick(ev.deltaTime.toDouble())
                    } catch (t: Throwable) {
                        GLog.e("sun tick", t)
                    }
                }
            Hub.sunRoot = r
            GLog.ok("太阳窗口场景就绪")
        }
    }

    private fun tick(dt: Double) {
        t += dt
        val g = sunG ?: return
        val s = Game.sun
        Geo.setPos(g, s.v3())
        halo?.let { Geo.setScale(it, 1f + 0.07f * sin(t * 2.4).toFloat()) }
        val sv = Game.sunView
        arrow?.let { a ->
            if (a.enabled != sv.hint) a.enabled = sv.hint
            if (sv.hint) Geo.setPos(a, s.x.toFloat(), (s.y + 0.075 + 0.02 * kotlin.math.abs(sin(t * 3))).toFloat().coerceAtMost(0.31f), s.z.toFloat())
        }
        for (i in 0..1) {
            val ng = needle[i] ?: continue
            val dir = sv.needle[i]
            val on = Exp.needles && dir != null && dir.len() > 1e-6
            if (ng.enabled != on) ng.enabled = on
            if (!on) continue
            val u = dir!!.norm()
            // design §12.1: L = min(0.08, t_exit − 0.055), t_exit = sun centre → sun Volume boundary along u
            var tExit = Double.MAX_VALUE
            fun ax(p: Double, du: Double, half: Double) {
                if (du > 1e-9) tExit = min(tExit, (half - p) / du) else if (du < -1e-9) tExit = min(tExit, (-half - p) / du)
            }
            ax(s.x, u.x, C.SUN_W / 2)
            ax(s.y, u.y, C.SUN_H / 2)
            ax(s.z, u.z, C.SUN_D / 2)
            val len = min(0.08, tExit - 0.055).coerceAtLeast(0.0)
            Geo.setQuat(ng, Geo.zTo(u))
            // the stick starts at the sun surface
            Geo.setPos(ng, (u.x * C.SUN_R).toFloat(), (u.y * C.SUN_R).toFloat(), (u.z * C.SUN_R).toFloat())
            val lf = len.toFloat().coerceAtLeast(0.001f)
            stick[i]?.let {
                Geo.setPos(it, 0f, 0f, lf / 2)
                Geo.setScale(it, 1f, lf, 1f)
            }
            bead[i]?.let { Geo.setPos(it, 0f, 0f, lf) }
            val c =
                if (sv.needleRed[i]) "#FF2020"
                else when (sv.needleBand[i]) {
                    Band.NIGHT -> "#3040A0"
                    Band.DUSK -> "#FF8A3D"
                    Band.DAY -> "#FFFFFF"
                    Band.NOON -> "#FFC400"
                }
            if (needleShown[i] != c) {
                needleShown[i] = c
                guard("needle colour") { needleMat[i]?.setBaseColor(Geo.hex(c)) }
            }
        }
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        Hub.sunRoot = null
        root = null
        sunG = null
        for (i in 0..1) {
            needle[i] = null
            needleShown[i] = null
        }
        Game.clearFps(Game.SRC_SUN)
        Game.post { Game.dragEnd(true) }
        Hub.ui { Hub.sunOpen = false }
        GLog.i("太阳窗口 Volume 已关闭")
    }
}
