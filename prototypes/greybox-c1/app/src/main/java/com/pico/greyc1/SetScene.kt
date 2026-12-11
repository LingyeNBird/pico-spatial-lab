package com.pico.greyc1

import android.os.Looper
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.DynamicShadowComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureFilterMode
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.RenderTextureDescriptor
import com.pico.spatial.core.ecs.resource.TexturePixelFormat
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter

fun Vec.v3() = Vector3(x.toFloat(), y.toFloat(), z.toFloat())

/** 片场 Volume：桌面小片场、纸人、两台（镜头 4 是一台）可操作机位、一台花絮机位。 */
@Composable
fun SetContent() {
    val context = LocalContext.current
    val density = LocalDensity.current
    val converter = LocalPhysicalLengthConverter.current
    val mPerPx = with(density) { converter.dpToLength(1000f.toDp(), LengthUnit.Meters) } / 1000f
    DisposableEffect(Unit) {
        Hub.ui { Hub.setOpen = true }
        GLog.i("片场 Volume 已打开（每像素 %.5f m）".format(mPerPx))
        onDispose { SetScene.dispose() }
    }

    fun nameOf(e: Entity?): String {
        var x = e
        var depth = 0
        while (x != null && depth < 4) {
            val n = guard("name") { x!!.getName() } ?: ""
            if (n.startsWith("Handle_") || n.startsWith("CamBody_") || n == "ManHit") return n
            x = guard("parent") { x!!.getParent() }
            depth++
        }
        return ""
    }

    SpatialView(
        modifier =
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectSpatialTapGesture(
                        context,
                        TargetEntity.any { e -> val n = guard("n") { e.getName() } ?: ""; n.startsWith("CamBody_") || n.startsWith("Handle_") || n == "ManHit" },
                    ) { v ->
                        val n = nameOf(v.targetEntity)
                        Game.post { Game.onTap(n) }
                    }
                }
                .pointerInput(Unit) {
                    detectSpatialDragGesture(
                        context,
                        TargetEntity.any { e -> (guard("n") { e.getName() } ?: "").startsWith("Handle_") },
                        onDragStart = { _, v ->
                            val n = nameOf(v.targetEntity)
                            Game.post { Game.dragStart(n) }
                        },
                        onDragEnd = { Game.post { Game.dragEnd(false) } },
                        onDragCancel = { Game.post { Game.dragEnd(true) } },
                    ) { v ->
                        val d = v.dragAmount
                        // px → m (as in huabi / official HomeStage: x as is, y flipped). Only x moves a rail.
                        val dx = d.x * mPerPx
                        Game.post { Game.dragDelta(dx.toDouble()) }
                    }
                },
    ) { content, _ ->
        SetScene.build(content)
    }
}

class Ghost(val e: Entity, val mats: List<UnlitMaterial>) {
    var t = 0.0
    var life = 0.0
    var on = false
}

object SetScene {
    /** Volume is 0.66 × 0.40 × 0.48 m; table top sits 0.16 m below the Volume centre. */
    const val TABLE_Y = -0.16f

    private val subs = ArrayList<Cancellable>()
    var root: Entity? = null
    var props: Entity? = null
    var man: Entity? = null
    var manHit: Entity? = null
    val camGroup = arrayOfNulls<Entity>(3)
    val camCap = arrayOfNulls<Entity>(3)
    /** Visible parts of each camera rig: hidden from that camera's own capture (it would block the lens). */
    private val ownVis = Array(3) { ArrayList<Entity>() }
    val handleMat = arrayOfNulls<UnlitMaterial>(2)
    val tallyMat = arrayOfNulls<UnlitMaterial>(3)
    var seam: Entity? = null
    var seamMat: UnlitMaterial? = null
    var ghostRoot: Entity? = null
    val ghosts = ArrayList<Ghost>()
    var emitter: Entity? = null
    var builtOnMain = false

    val CAM_COLOR = arrayOf("#4C8DF0", "#3DBE6A", "#9A9A9A")
    val HANDLE_COLOR = arrayOf("#8FB8FF", "#8FE3A8")

    fun build(content: SpatialViewContent) {
        guard("build set") {
            builtOnMain = Looper.myLooper() == Looper.getMainLooper()
            val r = Geo.group("SetRoot", Vector3(0f, TABLE_Y, 0f))
            content.addEntity(r)
            root = r
            // light (lit materials + shadows in both your view and the camera feeds)
            val l = Geo.group("Sun", euler = EulerAngles(-55f, -30f, 0f))
            l.components.set(DirectionalLightComponent(Color4.WHITE, 2200f, true))
            r.addChild(l)
            val table = Geo.model(r, "Table", Geo.box(0.62f, 0.02f, 0.42f), Geo.pbr("#EDE6D6"), Vector3(0f, -0.01f, 0f))
            guard("table shadow") { table.components.set(DynamicShadowComponent(false, true, false)) }
            // table edge strip toward the player (reads as "front")
            Geo.model(r, "TableLip", Geo.box(0.62f, 0.006f, 0.006f), Geo.pbr("#B9AE98"), Vector3(0f, 0.0f, 0.207f))

            buildMan(r)
            buildSeam(r)
            buildGhosts(r)
            for (i in 0..1) buildCam(r, i)
            buildSideCam(r)
            emitter = Geo.group("SfxEmitter").also {
                r.addChild(it)
                Sfx.makeEmitter(it)
            }
            for (i in 0..2) guard("capture $i") { buildCapture(i) }
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        Game.tick(ev.deltaTime)
                    } catch (t: Throwable) {
                        GLog.e("set tick", t)
                    }
                }
            Thread { Sfx.loadSpatial() }.start()
            GLog.ok("片场场景就绪（build 在${if (builtOnMain) "主线程" else "非主线程"}）")
            Game.post { Game.onSetBuilt() }
        }
    }

    private fun caster(e: Entity) = guard("shadow") { e.components.set(DynamicShadowComponent(true, true, false)) }

    // ------------------------------------------------------------------ paper man (feet pivot, faces +X, flat toward +Z)
    private fun buildMan(r: Entity) {
        val g = Geo.group("Man")
        r.addChild(g)
        figure(g, "Man", "#E8453C", facing = 1f)
        // generous collider so a curious tap on him is logged
        val hit = Geo.group("ManHit", Vector3(0f, 0.035f, 0f))
        g.addChild(hit)
        Geo.hittable(hit, Vector3(0.04f, 0.075f, 0.02f))
        man = g
        manHit = hit
    }

    /** Flat paper figure, 7 cm at scale 1: body + round head + a little "lip" on the facing side, white border. */
    fun figure(parent: Entity, name: String, color: String, facing: Float) {
        val white = Geo.unlit("#FFFFFF")
        val c = Geo.unlit(color)
        Geo.model(parent, "$name-back", Geo.box(0.032f, 0.050f, 0.0015f), white, Vector3(0f, 0.024f, -0.0016f))
        Geo.model(parent, "$name-headBack", Geo.cylinder(0.0015f, 0.0145f), white, Vector3(0f, 0.058f, -0.0016f), EulerAngles(90f, 0f, 0f))
        Geo.model(parent, "$name-body", Geo.box(0.026f, 0.046f, 0.003f), c, Vector3(0f, 0.023f, 0f))
        Geo.model(parent, "$name-head", Geo.cylinder(0.003f, 0.012f), c, Vector3(0f, 0.058f, 0f), EulerAngles(90f, 0f, 0f))
        Geo.model(parent, "$name-lip", Geo.box(0.006f, 0.004f, 0.0035f), Geo.unlit("#7A1010"), Vector3(0.012f * facing, 0.056f, 0.0005f))
        Geo.model(parent, "$name-eye", Geo.box(0.003f, 0.003f, 0.0035f), Geo.unlit("#1A1A1A"), Vector3(0.005f * facing, 0.061f, 0.0005f))
    }

    // ------------------------------------------------------------------ seam line + afterimages (both hidden from all cameras)
    private fun buildSeam(r: Entity) {
        val m = Geo.unlitOwn(Geo.hex("#FFC400"))
        m.toGlobal()
        seamMat = m
        val e = Geo.model(r, "SeamLine", Geo.unitBox, m, Vector3.ZERO)
        e.enabled = false
        seam = e
    }

    private fun buildGhosts(r: Entity) {
        val gr = Geo.group("GhostRoot")
        r.addChild(gr)
        ghostRoot = gr
        ghosts.clear()
        for (i in 0 until 12) {
            val g = Geo.group("Ghost$i")
            gr.addChild(g)
            val body = Geo.mist(Geo.hex("#E8453C"), 0.45f).also { it.toGlobal() }
            val head = Geo.mist(Geo.hex("#E8453C"), 0.45f).also { it.toGlobal() }
            Geo.model(g, "Ghost$i-body", Geo.box(0.026f, 0.046f, 0.002f), body, Vector3(0f, 0.023f, 0f))
            Geo.model(g, "Ghost$i-head", Geo.cylinder(0.002f, 0.012f), head, Vector3(0f, 0.058f, 0f), EulerAngles(90f, 0f, 0f))
            g.enabled = false
            ghosts += Ghost(g, listOf(body, head))
        }
    }

    // ------------------------------------------------------------------ cameras
    private fun buildCam(r: Entity, i: Int) {
        val id = "AB"[i]
        val g = Geo.group("Cam_$id")
        r.addChild(g)
        val cap = Geo.group("CamCap_$id")
        g.addChild(cap)
        // the capture camera looks along −Z: keep the body behind the lens (and excluded from its own render list)
        val vis = ownVis[i]
        vis.clear()
        vis += Geo.model(cap, "CamBox_$id", Geo.box(0.03f, 0.024f, 0.036f), Geo.pbr("#2A2A2E", 0.5f), Vector3(0f, 0f, 0.02f))
        vis += Geo.model(cap, "CamBand_$id", Geo.box(0.031f, 0.005f, 0.037f), Geo.unlit(CAM_COLOR[i]), Vector3(0f, 0.012f, 0.02f))
        vis += Geo.model(cap, "CamLens_$id", Geo.cone(0.016f, 0.011f), Geo.pbr("#111111", 0.3f), Vector3(0f, 0f, -0.004f), EulerAngles(-90f, 0f, 0f))
        // tally light, handle stick, handle ball (drag), invisible body collider (tap = 切播)
        val tm = Geo.unlitOwn(Geo.hex("#3A1A1A")).also { it.toGlobal() }
        tallyMat[i] = tm
        vis += Geo.model(g, "Tally_$id", Geo.sphere(0.0055f), tm, Vector3(0f, 0.022f, 0.012f))
        vis += Geo.model(g, "Stick_$id", Geo.cylinder(0.03f, 0.0022f), Geo.unlit("#777777"), Vector3(0f, 0.034f, 0f))
        val hm = Geo.unlitOwn(Geo.hex(HANDLE_COLOR[i])).also { it.toGlobal() }
        handleMat[i] = hm
        val h = Geo.model(g, "Handle_$id", Geo.sphere(0.015f), hm, Vector3(0f, 0.058f, 0f))
        Geo.hittable(h, Vector3(0.045f, 0.045f, 0.045f))
        vis += h
        val body = Geo.group("CamBody_$id", Vector3(0f, 0f, 0.012f))
        g.addChild(body)
        Geo.hittable(body, Vector3(0.05f, 0.04f, 0.06f))
        camGroup[i] = g
        camCap[i] = cap
    }

    private fun buildSideCam(r: Entity) {
        val g = Geo.group("Cam_C")
        r.addChild(g)
        val cap = Geo.group("CamCap_C")
        g.addChild(cap)
        ownVis[2].clear()
        ownVis[2] += Geo.model(cap, "CamBox_C", Geo.box(0.026f, 0.02f, 0.03f), Geo.pbr("#555555", 0.5f), Vector3(0f, 0f, 0.018f))
        ownVis[2] += Geo.model(cap, "CamLens_C", Geo.cone(0.012f, 0.009f), Geo.pbr("#111111", 0.3f), Vector3(0f, 0f, -0.003f), EulerAngles(-90f, 0f, 0f))
        val tm = Geo.unlitOwn(Geo.hex("#3A1A1A")).also { it.toGlobal() }
        tallyMat[2] = tm
        ownVis[2] += Geo.model(g, "Tally_C", Geo.sphere(0.005f), tm, Vector3(0f, 0.018f, 0.01f))
        g.enabled = false
        camGroup[2] = g
        camCap[2] = cap
    }

    private fun buildCapture(i: Int) {
        val cap = camCap[i] ?: return
        var tex = Hub.camTex[i]
        var mat = Hub.camMat[i]
        if (tex == null || !tex.valid) {
            val fmt =
                listOf(TexturePixelFormat.RGBA8_SRGB, TexturePixelFormat.RGBA8_UNORM).firstOrNull { TextureResource.isRenderTexturePixelFormatSupported(it) }
                    ?: return GLog.w("没有可用的 RenderTexture 格式")
            tex = TextureResource.createRenderTexture(RenderTextureDescriptor(640, 360, fmt), "greyc1 cam $i")
            tex.toGlobal()
            Hub.camTex[i] = tex
            mat = UnlitMaterial.create(BlendingMode.OPAQUE)
            mat.toGlobal()
            mat.setBaseColor(Color4.WHITE)
            mat.setBaseColorTextureParameter(MaterialTextureParameter(tex))
            guard("cull none") { mat.setCullingMode(com.pico.spatial.core.ecs.resource.MaterialCullingMode.NONE) }
            GLog.i("机位 ${"ABC"[i]}：RenderTexture 640×360 $fmt")
        }
        val c = SceneCaptureComponent()
        c.captureMode = SceneCaptureMode.MANUAL
        cap.components.set(c)
        c.setPerspectiveCameraParameters(Cfg.VFOV.toFloat(), 16f / 9f, 0.005f, 5f)
        c.backgroundColor = Color4(0.09f, 0.10f, 0.13f, 1f)
        c.shadowingEnabled = true
        c.filterMode = SceneCaptureFilterMode.EXCLUDE_RENDER_LIST
        for (e in ownVis[i]) c.addEntityToRenderList(e, true) // own body / lens / handle / tally
        seam?.let { c.addEntityToRenderList(it, true) }
        ghostRoot?.let { c.addEntityToRenderList(it, true) }
        val bound = c.setColorRenderTarget(tex)
        cap.captureSceneOnce()
        c.captureIntervalSeconds = 0f
        c.captureMode = if (i == 2) SceneCaptureMode.MANUAL else SceneCaptureMode.LOOP
        Hub.caps[i] = c
        Hub.camMat = Hub.camMat.copyOf().also { it[i] = mat }
        GLog.i("机位 ${"ABC"[i]}：SceneCapture 绑定=$bound，LOOP 间隔 0（每帧）")
    }

    // ------------------------------------------------------------------ per-shot props
    fun buildProps(shot: Shot) {
        val r = root ?: return
        Geo.destroy(props)
        val p = Geo.group("Props${shot.no}")
        r.addChild(p)
        props = p
        for (s in shot.surfaces) {
            val len = (s.x1 - s.x0).toFloat()
            val dep = (s.z1 - s.z0).toFloat()
            val cx = ((s.x0 + s.x1) / 2).toFloat()
            val cz = s.zMid().toFloat()
            val y = s.y.toFloat()
            when (s.style) {
                Style.BOX -> {
                    caster(Geo.model(p, "Surf_${s.id}", Geo.box(len, y, dep), Geo.pbr(s.color), Vector3(cx, y / 2, cz)))
                    // pale top edge strip at the exit lip and the entry lip so the "唇边" reads
                    Geo.model(p, "Lip0_${s.id}", Geo.box(0.003f, 0.0015f, dep), Geo.unlit("#F7F1E3"), Vector3(s.x0.toFloat() + 0.0015f, y + 0.0008f, cz))
                    Geo.model(p, "Lip1_${s.id}", Geo.box(0.003f, 0.0015f, dep), Geo.unlit("#F7F1E3"), Vector3(s.x1.toFloat() - 0.0015f, y + 0.0008f, cz))
                }
                Style.RULER -> {
                    caster(Geo.model(p, "Surf_${s.id}", Geo.box(len + 0.02f, 0.003f, dep), Geo.pbr(s.color, 0.5f), Vector3(cx, y - 0.0015f, cz)))
                    for (k in 0..4) Geo.model(p, "Tick_${s.id}_$k", Geo.box(0.001f, 0.0008f, dep * 0.4f), Geo.unlit("#333333"), Vector3(s.x0.toFloat() + k * len / 4f, y + 0.0004f, cz - dep * 0.3f))
                }
                Style.MAT -> {
                    caster(Geo.model(p, "Surf_${s.id}", Geo.box(len, y, dep), Geo.pbr(s.color), Vector3(cx, y / 2, cz)))
                    // paw prints
                    for (k in 0..2) Geo.model(p, "Paw_${s.id}_$k", Geo.cylinder(0.001f, 0.009f), Geo.unlit("#B0506A"), Vector3(s.x0.toFloat() + 0.02f + k * 0.03f, y + 0.0005f, cz + if (k % 2 == 0) -0.015f else 0.015f))
                }
            }
        }
        for (d in shot.decos) caster(Geo.model(p, "Deco_${d.name}", Geo.box(d.size.x.toFloat(), d.size.y.toFloat(), d.size.z.toFloat()), Geo.pbr(d.color), d.center.v3()))
        // rails: a bar under each camera + two posts
        for (rl in shot.rails) {
            val y = (rl.y - 0.02).toFloat()
            val len = (rl.xMax - rl.xMin).toFloat() + 0.03f
            val cx = ((rl.xMin + rl.xMax) / 2).toFloat()
            Geo.model(p, "Rail_${rl.id}", Geo.box(len, 0.004f, 0.008f), Geo.pbr("#5A5A60", 0.4f), Vector3(cx, y, rl.z.toFloat()))
            for (sx in listOf(-1f, 1f)) Geo.model(p, "RailPost_${rl.id}$sx", Geo.cylinder(y, 0.002f), Geo.pbr("#5A5A60", 0.4f), Vector3(cx + sx * len / 2f, y / 2f, rl.z.toFloat()))
        }
        // heroine (shot 4)
        shot.kiss?.let { k ->
            val f = k.heroFeet()
            val h = Geo.group("Heroine", f.v3(), scale = Vector3(k.heroScale.toFloat(), k.heroScale.toFloat(), k.heroScale.toFloat()))
            p.addChild(h)
            figure(h, "Hero", "#3355CC", facing = -1f)
            Geo.model(h, "Hero-hair", Geo.box(0.03f, 0.008f, 0.0035f), Geo.unlit("#1A1A1A"), Vector3(0f, 0.069f, 0f))
            camGroup[2]?.let { c ->
                Geo.setPos(c, k.sideCam.x.toFloat(), k.sideCam.y.toFloat(), k.sideCam.z.toFloat())
                val m = CamModel(k.sideCam, k.sideLook)
                camCap[2]?.let { cc -> Geo.tf(cc)?.quaternion = Geo.lookQuat(m.f, m.r, m.u) }
            }
        }
        camGroup[2]?.enabled = shot.kiss != null
        camGroup[1]?.enabled = shot.rails.size > 1
        GLog.i("镜头 ${shot.no} 道具已搭好（${shot.surfaces.size} 个表面、${shot.decos.size} 个道具、${shot.rails.size} 条滑轨）")
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        Sfx.releaseEmitters()
        for (i in 0..2) {
            Hub.caps[i] = null
            camGroup[i] = null
            camCap[i] = null
        }
        root = null
        props = null
        man = null
        seam = null
        ghostRoot = null
        ghosts.clear()
        emitter = null
        Game.onSetClosed()
        Hub.ui { Hub.setOpen = false }
        GLog.i("片场 Volume 已关闭")
    }
}
