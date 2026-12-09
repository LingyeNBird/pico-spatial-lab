package com.pico.spike.portal

import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SceneCaptureCameraPoseMode
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureFilterMode
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.RenderTextureDescriptor
import com.pico.spatial.core.ecs.resource.TexturePixelFormat
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.cos
import kotlin.math.sin

/**
 * Item 5: SceneCaptureComponent → RenderTexture → UnlitMaterial base color of a 16:9 "cinema screen".
 * The captured subjects (spinning cube + orbiting spheres) sit to the left; the screen to the right.
 * Every settings change starts a 3 s window after which the average scene fps is logged.
 */
object CaptureScene {
    private var host: Host? = null
    private var camera: Entity? = null
    private var capture: SceneCaptureComponent? = null
    private var screen: Entity? = null
    private var subjects: Entity? = null
    private var texture: TextureResource? = null
    private var material: UnlitMaterial? = null

    private val RES = listOf(512 to 288, 1024 to 576, 2048 to 1152)
    private var resIdx = 1
    private var interval = 0f
    private var mode = SceneCaptureMode.LOOP
    private var pose = SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
    private var filter = SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY

    fun build(inStage: Boolean) {
        val h = (if (inStage) Spike.stage else Spike.volume) ?: return SpikeLog.w("[5] 先打开 ${if (inStage) "Stage" else "Volume"}")
        guard("[5] capture scene") {
            val u = if (inStage) 3.0f else h.unitM
            val c = if (inStage) v3(0f, 1.5f, -3.2f) else Vector3.ZERO
            val s = h.newScene("5 SceneCapture 银幕")
            host = h
            h.onSceneClear { release() }

            // light for the PBR subjects
            s.addChild(Geo.group("CapLight", c, EulerAngles(-45f, 30f, 0f)).apply { components.set(DirectionalLightComponent(Color4(1f, 1f, 1f, 1f), 2500f, false)) })

            // subjects
            val sub = Geo.group("Subjects", c + v3(-0.27f * u, -0.05f * u, -0.15f * u))
            s.addChild(sub)
            subjects = sub
            Geo.model(sub, "stage-floor", Geo.box(0.3f * u, 0.01f * u, 0.25f * u), Geo.pbr(Geo.hex("#777777")), v3(0f, -0.1f * u, 0f))
            val cube = Geo.model(sub, "cube", Geo.box(0.09f * u, 0.09f * u, 0.09f * u), Geo.pbr(Geo.hex("#E53935"), 0.4f, 0.1f), Vector3.ZERO)
            val orbs = listOf("#1E88E5", "#43A047", "#FDD835").mapIndexed { i, col ->
                Geo.model(sub, "orb$i", Geo.sphere(0.025f * u), Geo.pbr(Geo.hex(col), 0.3f), Vector3.ZERO)
            }
            h.addTicker("capSubjects") { _ ->
                Geo.setEuler(cube, EulerAngles(h.time * 25f, h.time * 70f, 10f))
                orbs.forEachIndexed { i, o ->
                    val a = h.time * (1.2f + 0.4f * i) + i * 2.1f
                    Geo.setPos(o, v3(0.11f * u * cos(a), 0.04f * u * sin(a * 2f), 0.11f * u * sin(a)))
                }
            }
            // camera 0.42u in front of the subjects, looking along -Z
            val cam = Geo.group("CaptureCamera", c + v3(-0.27f * u, 0f, 0.27f * u))
            s.addChild(cam)
            Geo.model(cam, "camBody", Geo.box(0.04f * u, 0.03f * u, 0.05f * u), Geo.unlit(Geo.hex("#FFB300")), v3(0f, 0f, 0.04f * u))
            camera = cam

            // screen (16:9) + bezel
            val sp = c + v3(0.2f * u, 0.06f * u, -0.12f * u)
            val sw = 0.48f * u
            val sh = sw * 9f / 16f
            val scr = Geo.model(s, "Screen", Geo.plane(sw, sh), Geo.unlit(Geo.hex("#202020")), sp, EulerAngles(0f, -12f, 0f))
            screen = scr
            Geo.frame(s, "Bezel", sp, sw, sh, 0.012f * u, 0.01f * u, Geo.hex("#111111"), EulerAngles(0f, -12f, 0f))

            createTarget()
            SpikeLog.ok("[5] SceneCapture 银幕已建（${if (inStage) "Stage" else "Volume"}，银幕 %.2f×%.2f m）".format(sw, sh))
            startFpsWindow()
        }
    }

    /** (Re)create texture + material + capture component with current settings. */
    private fun createTarget() {
        val cam = camera ?: return
        val scr = screen ?: return
        val (w, hgt) = RES[resIdx]
        val fmt = TexturePixelFormat.RGBA8_UNORM
        val supported = TextureResource.isRenderTexturePixelFormatSupported(fmt)
        SpikeLog.i("[5] isRenderTexturePixelFormatSupported(RGBA8_UNORM) = $supported")
        if (!supported) return SpikeLog.e("[5] RGBA8_UNORM 不支持，停止")
        val t0 = System.nanoTime()
        val tex = TextureResource.createRenderTexture(RenderTextureDescriptor(w, hgt, fmt), "spike screen $w x $hgt")
        tex.toGlobal()
        val mat = UnlitMaterial.create(BlendingMode.OPAQUE)
        mat.toGlobal()
        mat.setBaseColor(Color4(1f, 1f, 1f, 1f))
        mat.setBaseColorTextureParameter(MaterialTextureParameter(tex))

        cam.components.remove(SceneCaptureComponent::class.java)
        val cc = SceneCaptureComponent()
        cc.captureMode = SceneCaptureMode.MANUAL
        cam.components.set(cc)
        val live = cam.components.get<SceneCaptureComponent>() ?: cc
        configure(live, w, hgt)
        val bound = live.setColorRenderTarget(tex)
        SpikeLog.i("[5] setColorRenderTarget($w×$hgt) = $bound")
        guard("captureSceneOnce") { cam.captureSceneOnce() }
        live.captureIntervalSeconds = interval
        live.captureMode = mode
        val mesh = scr.components.get<ModelComponent>()?.mesh
        if (mesh != null) scr.components.set(ModelComponent(mesh, mat)) else SpikeLog.e("[5] screen has no ModelComponent")

        // release old
        material?.let { old -> guard("close old material") { old.close() } }
        texture?.let { old -> guard("close old texture") { old.close() } }
        material = mat
        texture = tex
        capture = live
        SpikeLog.ok("[5] RenderTexture %d×%d 已绑定 (%.1f ms)；mode=$mode interval=$interval pose=$pose filter=$filter".format(w, hgt, (System.nanoTime() - t0) / 1e6))
    }

    private fun configure(cc: SceneCaptureComponent, w: Int, h: Int) {
        cc.filterMode = filter
        cc.cameraPoseMode = pose
        cc.backgroundColor = Color4(0.05f, 0.07f, 0.12f, 1f)
        cc.useGlobalIBL = true
        cc.shadowingEnabled = false
        val u = host?.unitM?.takeIf { host === Spike.volume } ?: 3f
        cc.setPerspectiveCameraParameters(50f, w.toFloat() / h, 0.01f, 20f * u)
        cc.clearRenderList()
        subjects?.let { cc.addEntityToRenderList(it, true) }
    }

    private fun reapply(what: String) {
        val cam = camera ?: return SpikeLog.w("[5] 先打开 SceneCapture 场景")
        val cc = capture ?: return
        guard("[5] $what") {
            val (w, h) = RES[resIdx]
            configure(cc, w, h)
            cc.captureMode = mode
            if (mode == SceneCaptureMode.LOOP) cc.captureIntervalSeconds = interval
            val rb = cam.components.get<SceneCaptureComponent>()
            SpikeLog.i("[5] $what → 读回 mode=${rb?.captureMode} interval=${rb?.captureIntervalSeconds} pose=${rb?.cameraPoseMode} filter=${rb?.filterMode}")
            startFpsWindow()
        }
    }

    fun setInterval(sec: Float) {
        mode = SceneCaptureMode.LOOP
        interval = sec
        reapply("LOOP interval=${if (sec <= 0f) "0（每帧）" else "$sec s"}")
    }

    fun pause() {
        mode = SceneCaptureMode.MANUAL
        reapply("MANUAL（暂停捕获，作为帧率对照）")
    }

    fun captureOnce() {
        val cam = camera ?: return SpikeLog.w("[5] 先打开 SceneCapture 场景")
        if (mode != SceneCaptureMode.MANUAL) return SpikeLog.w("[5] captureSceneOnce 只在 MANUAL 下有效，先点「暂停」")
        guard("[5] captureSceneOnce") { cam.captureSceneOnce(); SpikeLog.i("[5] captureSceneOnce() 已提交（无完成回调）") }
    }

    fun cycleResolution() {
        if (camera == null) return SpikeLog.w("[5] 先打开 SceneCapture 场景")
        resIdx = (resIdx + 1) % RES.size
        guard("[5] resolution") { createTarget() }
        startFpsWindow()
    }

    fun togglePose() {
        pose = if (pose == SceneCaptureCameraPoseMode.ENTITY_TRANSFORM) SceneCaptureCameraPoseMode.EYE_CENTER else SceneCaptureCameraPoseMode.ENTITY_TRANSFORM
        reapply("cameraPoseMode=$pose")
    }

    fun toggleFilter() {
        filter = if (filter == SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY) SceneCaptureFilterMode.INCLUDE_ALL_IN_CONTAINER else SceneCaptureFilterMode.INCLUDE_RENDER_LIST_ONLY
        reapply("filterMode=$filter（ALL_IN_CONTAINER 会把银幕自己也拍进去 → 画中画递归）")
    }

    private fun startFpsWindow() {
        val h = host ?: return
        val label = "res=${RES[resIdx].first}×${RES[resIdx].second} mode=$mode interval=$interval pose=$pose"
        var t = 0f
        var n = 0
        h.removeTicker("capFps")
        h.addTicker("capFps") { dt ->
            if (t < 1f) { t += dt; return@addTicker } // 1 s warm-up
            t += dt
            n++
            if (t >= 4f) {
                SpikeLog.ok("[5] ${h.name} 场景帧率（3 s 平均，SceneEvents.Update）= %.1f fps  @ $label".format(n / (t - 1f)))
                h.removeTicker("capFps")
            }
        }
    }

    private fun release() {
        guard("[5] release") {
            camera?.takeIf { it.valid }?.components?.remove(SceneCaptureComponent::class.java)
            material?.close()
            texture?.close()
        }
        material = null
        texture = null
        capture = null
        camera = null
        screen = null
        subjects = null
        host = null
    }
}
