package com.pico.probe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.DynamicShadowComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.SceneCaptureComponent
import com.pico.spatial.core.ecs.SceneCaptureFilterMode
import com.pico.spatial.core.ecs.SceneCaptureMode
import com.pico.spatial.core.ecs.TransformComponent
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
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import kotlin.math.cos
import kotlin.math.sin

/** Mixed Stage: a lit table-top diorama, a sun that follows your head, and a live camera monitor. */
@Composable
fun StageContent() {
    DisposableEffect(Unit) {
        Probe.stageOpen = true
        PLog.i("Stage 已打开")
        Probe.startHmd("Stage")
        onDispose { StageScene.dispose() }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ -> StageScene.build(content) }
}

object StageScene {
    /** Global material showing the capture camera's render target (also used by Volume B). */
    @Volatile var captureMaterial: UnlitMaterial? = null
    private var captureTex: TextureResource? = null
    private val subs = ArrayList<Cancellable>()

    private var anchor: Entity? = null
    private var light: Entity? = null
    private var sun: Entity? = null
    private var cam: Entity? = null
    private var time = 0f
    private var logT = 0f
    private var gotHead = false

    /** Diorama centre in anchor (Stage floor) space: on a "table" 1.3 m ahead. */
    private val C = Vector3(0f, 0.8f, -1.3f)

    fun build(content: SpatialViewContent) {
        guard("build Stage") {
            val root = Geo.group("StageRoot")
            content.addEntity(root)
            // anchor aligned with the Stage container frame (floor origin, -Z forward), as in huabi
            val a =
                Entity().apply {
                    setName("StageAnchor")
                    components.set(
                        TransformComponent().apply {
                            position = root.convertPositionFrom(Vector3.ZERO, null)
                            quaternion = root.convertRotationFrom(Quat.identity(), null)
                            scaleVector = root.convertScaleFrom(Vector3.ONE, null)
                        }
                    )
                }
            root.addChild(a)
            anchor = a
            Probe.stageAnchor = a
            buildDiorama(a)
            buildLight(a)
            guard("scene capture") { buildCapture(a) }
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        tick(ev.deltaTime)
                    } catch (t: Throwable) {
                        PLog.e("stage tick", t)
                    }
                }
            PLog.ok("Stage 场景就绪（桌面小景在前方 1.3 m、高 0.8 m）")
        }
    }

    private fun caster(e: Entity) = e.components.set(DynamicShadowComponent(true, false, false))

    private fun buildDiorama(a: Entity) {
        val table = Geo.model(a, "table", Geo.box(0.9f, 0.04f, 0.9f), Geo.pbr("#E9E4D8"), Vector3(C.x, C.y - 0.02f, C.z))
        table.components.set(DynamicShadowComponent(false, true, false))
        val ink = Geo.pbr("#3A3F4A", 0.6f)
        val red = Geo.pbr("#B8402A", 0.6f)
        // three pillars, an arch (two posts + lintel), a ball: shapes whose shadows read clearly
        for ((i, x) in floatArrayOf(-0.28f, -0.18f, -0.08f).withIndex()) {
            caster(Geo.model(a, "pillar$i", Geo.box(0.04f, 0.12f + 0.06f * i, 0.04f), ink, Vector3(C.x + x, C.y + 0.06f + 0.03f * i, C.z + 0.2f)))
        }
        caster(Geo.model(a, "postL", Geo.box(0.03f, 0.18f, 0.03f), red, Vector3(C.x + 0.12f, C.y + 0.09f, C.z - 0.1f)))
        caster(Geo.model(a, "postR", Geo.box(0.03f, 0.18f, 0.03f), red, Vector3(C.x + 0.28f, C.y + 0.09f, C.z - 0.1f)))
        caster(Geo.model(a, "lintel", Geo.box(0.22f, 0.03f, 0.04f), red, Vector3(C.x + 0.2f, C.y + 0.195f, C.z - 0.1f)))
        caster(Geo.model(a, "ball", Geo.sphere(0.05f), Geo.pbr("#D9A441", 0.4f), Vector3(C.x - 0.15f, C.y + 0.05f, C.z - 0.2f)))
        // a little figure to give scale
        caster(Geo.model(a, "figure", Geo.capsule(0.08f, 0.015f), ink, Vector3(C.x + 0.05f, C.y + 0.04f, C.z + 0.05f)))
    }

    private fun buildLight(a: Entity) {
        val l = Geo.group("sunLight")
        l.components.set(DirectionalLightComponent(Color4.WHITE, 2000f, true))
        a.addChild(l)
        light = l
        // a small glowing marker on the line between you and the table, showing where "the sun" is
        sun = Geo.model(a, "sunMarker", Geo.sphere(0.025f), Geo.unlit("#FFD34D"), C)
    }

    private fun buildCapture(a: Entity) {
        val fmt =
            listOf(TexturePixelFormat.RGBA8_SRGB, TexturePixelFormat.RGBA8_UNORM).firstOrNull { TextureResource.isRenderTexturePixelFormatSupported(it) }
        if (fmt == null) {
            PLog.w("没有可用的 RenderTexture 格式")
            Probe.ui { Probe.capText = "场景相机：没有可用的 RenderTexture 格式" }
            return
        }
        val tex = TextureResource.createRenderTexture(RenderTextureDescriptor(640, 360, fmt), "probe capture")
        tex.toGlobal()
        captureTex = tex
        val mat = UnlitMaterial.create(BlendingMode.OPAQUE)
        mat.toGlobal()
        mat.setBaseColor(Color4.WHITE)
        mat.setBaseColorTextureParameter(MaterialTextureParameter(tex))
        captureMaterial = mat
        // monitor to the right of the table, facing you
        val monitor = Geo.model(a, "monitor", Geo.plane(0.64f, 0.36f), mat, Vector3(0.85f, 1.35f, -1.3f), EulerAngles(0f, -25f, 0f))
        Geo.model(a, "monitorFrame", Geo.box(0.68f, 0.40f, 0.01f), Geo.unlit("#202020"), Vector3(0.85f, 1.35f, -1.31f), EulerAngles(0f, -25f, 0f))

        val c = Geo.group("captureCam")
        a.addChild(c)
        val cap = SceneCaptureComponent()
        cap.captureMode = SceneCaptureMode.MANUAL
        c.components.set(cap)
        cap.setPerspectiveCameraParameters(45f, 640f / 360f, 0.02f, 20f)
        cap.backgroundColor = Color4(0.08f, 0.10f, 0.16f, 1f)
        cap.shadowingEnabled = true // off by default: the feed had no shadows
        cap.filterMode = SceneCaptureFilterMode.EXCLUDE_RENDER_LIST
        cap.addEntityToRenderList(monitor, true)
        val ok = cap.setColorRenderTarget(tex)
        c.captureSceneOnce()
        cap.captureMode = SceneCaptureMode.LOOP
        cam = c
        // camera body so you can see where it is
        Geo.model(c, "camBody", Geo.box(0.06f, 0.04f, 0.08f), Geo.unlit("#111111"), Vector3.ZERO)
        PLog.i("场景相机：格式 $fmt，setColorRenderTarget=$ok")
        Probe.ui { Probe.capText = "场景相机：已创建（$fmt，绑定=${ok}）。右侧屏幕应显示绕桌旋转的实时画面" }
    }

    private fun tick(dt: Float) {
        time += dt
        Probe.sample(dt)
        val a = anchor ?: return

        // ---- sun = your head (fallback: orbit) ----
        val hg = Probe.headGlobal()
        val head = if (hg != null) guard("head→anchor") { a.convertPositionFrom(hg, null) } else null
        if (head != null && !gotHead) {
            gotHead = true
            PLog.ok("收到头部位置：${head.fmt()}（Stage 坐标）")
        }
        val mode = Probe.sunMode
        val orbit = Vector3(C.x + 1.2f * cos(time * 0.4f), C.y + 0.9f, C.z + 1.2f * sin(time * 0.4f))
        val from =
            when {
                head == null || mode == 2 -> orbit
                mode == 1 -> Vector3(head.x, head.y - 0.35f, head.z)
                else -> head
            }
        val dir = Probe.sub(C, from) // light travels from you toward the table
        light?.let { Geo.tf(it)?.quaternion = Probe.lookRot(dir) }
        sun?.let {
            val l = Probe.len(dir).coerceAtLeast(0.01f)
            Geo.tf(it)?.position = Vector3(C.x - dir.x / l * 0.45f, C.y - dir.y / l * 0.45f, C.z - dir.z / l * 0.45f)
        }

        // ---- capture camera orbits the table ----
        cam?.let {
            val ang = time * 0.35f
            val p = Vector3(C.x + 0.75f * sin(ang), C.y + 0.35f, C.z + 0.75f * cos(ang))
            Geo.tf(it)?.position = p
            Geo.tf(it)?.quaternion = Probe.lookRot(Probe.sub(C, p))
        }

        logT -= dt
        if (logT <= 0f) {
            logT = 1f
            val h = Probe.hmd
            val txt =
                if (head != null) "头部（Stage 坐标）：${head.fmt()}  → 太阳：${listOf("在眼睛", "在胸口（眼下 35 cm）", "自动绕圈")[Probe.sunMode]}"
                else "头部：没有数据（state=${guard("s") { h?.state }} support=${guard("s") { h?.supportState }}）→ 太阳自动绕圈"
            Probe.ui { Probe.hmdText = txt }
        }
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        Probe.stopHmd()
        Probe.stageAnchor = null
        anchor = null
        light = null
        sun = null
        cam = null
        gotHead = false
        // the material may still be shown in Volume B; keep the global texture/material alive for the session
        Probe.ui {
            Probe.stageOpen = false
            Probe.capText = "场景相机：Stage 已关闭"
            Probe.hmdText = "头部追踪：已停止"
        }
        PLog.i("Stage 已关闭")
    }

    suspend fun open(nav: SpatialNavigator) {
        guard("openStage(Mixed)") { PLog.i("openStage(Mixed) → ${nav.openStage(Ids.STAGE, StageStyle.Mixed)}") }
    }

    suspend fun close() {
        guard("closeStage") { closeStage() }
    }

    @Suppress("unused")
    private fun model(e: Entity) = e.components.get<ModelComponent>()
}
