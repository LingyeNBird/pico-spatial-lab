package com.pico.spike.portal

/**
 * Runtime API presence check per test item (reflection). The same check was done offline with javap
 * on the 6.3.4 AARs; this just puts the verdict into the on-screen log. An item whose API is missing
 * logs "API 不存在" and its buttons skip.
 */
object ApiProbe {
    private const val CORE = "com.pico.spatial.core.ecs."
    private const val HOVER = "com.pico.spatial.ui.foundation.hover."

    private data class Req(val cls: String, val method: String? = null)

    private val items: Map<Int, Pair<String, List<Req>>> =
        linkedMapOf(
            1 to ("Volume 中的 PortalComponent" to listOf(Req(CORE + "PortalComponent"), Req(CORE + "PortalWorldComponent"), Req(CORE + "resource.PortalMaterial"))),
            2 to ("Stage 墙门/地洞 + PortalCrossable" to listOf(Req(CORE + "PortalCrossableComponent"), Req(CORE + "PhysicsVelocityComponent"), Req(CORE + "PortalComponent", "setAllowEntityCrossing"))),
            3 to ("PASSTHROUGH 背景" to listOf(Req(CORE + "portal.PortalBackgroundMode"), Req(CORE + "PortalComponent", "setBackgroundMode"))),
            4 to ("shadowOnly + 聚光灯" to listOf(Req(CORE + "DynamicShadowComponent", "setShadowOnlyEnabled"), Req(CORE + "SpotLightComponent", "setCastsShadowEnabled"))),
            5 to ("SceneCapture → 纹理" to listOf(Req(CORE + "SceneCaptureComponent", "setColorRenderTarget"), Req(CORE + "resource.TextureResource", "createRenderTexture"), Req(CORE + "resource.UnlitMaterial", "setBaseColorTextureParameter"), Req(CORE + "Entity", "captureSceneOnce"))),
            6 to ("spatialHoverEffect / Group" to listOf(Req(HOVER + "SpatialHoverEffectKt", "spatialHoverEffect"), Req(HOVER + "SpatialHoverEffectGroupKt", "spatialHoverEffectGroup"), Req(HOVER + "SpatialHoverEffectGroup"))),
            7 to ("跨容器 + 速度转移" to listOf(Req(CORE + "Entity", "setParent"), Req(CORE + "Entity", "convertPositionTo"), Req(CORE + "PhysicsVelocityComponent", "setLinearVelocity"))),
        )

    private val result = HashMap<Int, Boolean>()

    private fun check(r: Req): String? =
        try {
            val c = Class.forName(r.cls)
            if (r.method != null && c.methods.none { it.name == r.method }) "${r.cls.substringAfterLast('.')}.${r.method}()" else null
        } catch (t: Throwable) {
            r.cls.substringAfterLast('.')
        }

    fun runAll() {
        SpikeLog.i("===== API 存在性（BOM 6.3.4，运行时反射；离线已用 javap 核对）=====")
        for ((id, p) in items) {
            val missing = p.second.mapNotNull { check(it) }
            result[id] = missing.isEmpty()
            if (missing.isEmpty()) SpikeLog.ok("[$id] ${p.first}: API 存在 (${p.second.joinToString { it.cls.substringAfterLast('.') + (it.method?.let { m -> ".$m" } ?: "") }})")
            else SpikeLog.e("[$id] ${p.first}: API 不存在 → ${missing.joinToString()}，该项跳过")
        }
        // known doc/API mismatches in 6.3.4
        val panel = try { Class.forName(CORE + "resource.MeshResource").methods.any { it.name == "createPanel" } } catch (t: Throwable) { false }
        SpikeLog.w("[注] MeshResource.createPanel（门户文档示例用）在 6.3.4 ${if (panel) "存在" else "API 不存在"} → 门用 createPlane")
        HoverScene.logSupport()
    }

    /** Guard for buttons: returns true if the item may run. */
    fun ok(id: Int): Boolean {
        val r = result[id] ?: true
        if (!r) SpikeLog.e("[$id] API 不存在，跳过")
        return r
    }
}
