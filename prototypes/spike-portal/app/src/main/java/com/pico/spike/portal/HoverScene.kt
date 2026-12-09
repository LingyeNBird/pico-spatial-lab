package com.pico.spike.portal

import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import kotlin.math.cos
import kotlin.math.sin

/**
 * Item 6: Modifier.spatialHoverEffect { alpha(...) } — the OS (not the app) fades a panel while it is
 * hovered/gazed, revealing what is behind it. The app is NOT told about the hover (privacy), so each
 * paper also has a plain Compose `hoverable` probe that logs whether the app itself sees hover events.
 */
object HoverScene {
    const val PANEL_ID = "hover_paper"

    /** Attachment entity of the Volume (from SpatialView attachments), positioned when scene 6 is shown. */
    var volumePanel: Entity? = null

    fun logSupport() {
        // Kotlin-internal in 6.3.4 → call reflectively (informational only)
        val s = guard("isSupportSpatialHoverEffect (reflection)") {
            Class.forName("com.pico.spatial.ui.foundation.hover.SpatialHoverEffectKt").getMethod("isSupportSpatialHoverEffect").invoke(null)
        }
        SpikeLog.i("[6] isSupportSpatialHoverEffect()（internal，反射）= $s")
    }

    /** "Window paper": opaque until hovered, then the OS animates alpha → [hoverAlpha]. */
    fun Modifier.paperHover(hoverAlpha: Float): Modifier =
        this.spatialHoverEffect { ctx ->
            val active = ctx.isActive
            animation(tween(durationMillis = 350, delayMillis = if (active) 80 else 0)) {
                alpha(if (active) hoverAlpha else 1f)
            }
        }

    @Composable
    fun HoverProbe(label: String, modifier: Modifier = Modifier) {
        val src = remember { MutableInteractionSource() }
        val hovered by src.collectIsHoveredAsState()
        LaunchedEffect(hovered) { if (hovered) SpikeLog.i("[6] App 收到 Compose hover 事件：$label（说明 hover 对应用可见）") }
        Box(modifier.hoverable(src))
    }

    @Composable
    fun Paper(label: String, w: Dp, h: Dp, hoverAlpha: Float, group: Modifier = Modifier, behind: @Composable () -> Unit) {
        Box(modifier = Modifier.size(w, h), contentAlignment = Alignment.Center) {
            // what is "behind the paper" (2D variant)
            behind()
            Box(
                modifier =
                    group
                        .paperHover(hoverAlpha)
                        .size(w, h)
                        .background(Color(0xFFF3E9D2), RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, color = Color(0xFF5A4630), fontSize = 18.sp)
                HoverProbe(label, Modifier.fillMaxSize())
            }
        }
    }

    @Composable
    private fun Secret(text: String, color: Color) {
        Box(Modifier.fillMaxSize().background(color, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Text(text, color = Color.White, fontSize = 22.sp)
        }
    }

    /** 2D variant in the main window: paper over a colored "secret". Also a 2-member hover group. */
    @Composable
    fun MainWindowDemo() {
        val group = remember { SpatialHoverEffectGroup.obtain() }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Paper("单张窗纸 α→0", 150.dp, 90.dp, 0f) { Secret("秘密 A", Color(0xFFB71C1C)) }
            Paper("组成员1 α→0", 150.dp, 90.dp, 0f, Modifier.spatialHoverEffectGroup(group, true)) { Secret("秘密 B1", Color(0xFF1B5E20)) }
            Paper("组成员2 α→0", 150.dp, 90.dp, 0f, Modifier.spatialHoverEffectGroup(group, true)) { Secret("秘密 B2", Color(0xFF0D47A1)) }
        }
    }

    /** Attachment panel content for the Volume: transparent where the paper is gone → 3D content shows. */
    @Composable
    fun VolumePanelContent() {
        val group = remember { SpatialHoverEffectGroup.obtain() }
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Paper("注视/悬停 → 窗纸透明（α→0）", 520.dp, 300.dp, 0f) {}
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Paper("组 1 (α→0.15)", 255.dp, 140.dp, 0.15f, Modifier.spatialHoverEffectGroup(group, true)) {}
                Paper("组 2 (α→0.15)", 255.dp, 140.dp, 0.15f, Modifier.spatialHoverEffectGroup(group, true)) {}
            }
        }
    }

    /** Volume scene 6: colorful 3D "treasure" behind the paper attachment panel. */
    fun buildVolume() {
        val h = Spike.volume ?: return SpikeLog.w("[6] 先打开 Volume")
        val panel = volumePanel ?: return SpikeLog.e("[6] Volume 附件面板实体不存在（attachments.entity 为 null）")
        guard("[6] hover scene") {
            val V = h.unitM
            val s = h.newScene("6 悬停窗纸")
            val treasure = Geo.group("Treasure", v3(0f, 0.05f * V, -0.2f * V))
            s.addChild(treasure)
            val core = Geo.model(treasure, "core", Geo.box(0.16f * V, 0.16f * V, 0.16f * V), Geo.unlit(Geo.hex("#FFC400")), Vector3.ZERO)
            val orbs = listOf("#FF1744", "#00E676", "#2979FF", "#D500F9", "#00E5FF").mapIndexed { i, c ->
                Geo.model(treasure, "orb$i", Geo.sphere(0.04f * V), Geo.unlit(Geo.hex(c)), Vector3.ZERO)
            }
            h.addTicker("treasure") { _ ->
                Geo.setEuler(core, EulerAngles(h.time * 20f, h.time * 50f, 0f))
                orbs.forEachIndexed { i, o ->
                    val a = h.time * 1.3f + i * 1.2566f
                    Geo.setPos(o, v3(0.25f * V * cos(a), 0.12f * V * sin(a * 1.7f), 0.12f * V * sin(a)))
                }
            }
            // attachment panel: in front of the treasure, facing the user
            panel.setParent(s)
            Geo.setPos(panel, v3(0f, 0.02f * V, 0.22f * V))
            panel.enabled = true
            h.beforeSceneClear {
                guard("park hover panel") {
                    if (panel.valid) {
                        panel.setParent(h.root)
                        panel.enabled = false
                    }
                }
            }
            SpikeLog.ok("[6] Volume：3D 彩色宝物在后，窗纸附件面板在前（Volume 前部）。悬停/注视窗纸 → 若 OS 把 alpha 动到 0，应能看到后面的 3D 宝物")
        }
    }
}
