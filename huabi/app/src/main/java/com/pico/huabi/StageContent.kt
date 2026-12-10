package com.pico.huabi

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage

private const val BANNER_ID = "banner"

/** The Mixed Stage: the painting on the wall + the room. Input = system tap / pinch-drag only. */
@Composable
fun StageContent() {
    val context = LocalContext.current
    val density = LocalDensity.current
    val converter = LocalPhysicalLengthConverter.current
    // metres per view pixel (dragAmount is in px)
    val mPerPx = with(density) { converter.dpToLength(1000f.toDp(), LengthUnit.Meters) } / 1000f

    DisposableEffect(Unit) {
        HLog.i("Stage composed（mPerPx=%.5f）".format(mPerPx))
        StageHost.stageOpen = true
        onDispose { StageHost.dispose() }
    }

    fun isGrab(e: Entity): Boolean {
        val n = guard("name") { e.getName() } ?: return false
        return n.startsWith("YaoHit") || n == "Roller"
    }

    SpatialView(
        modifier =
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectSpatialTapGesture(context, TargetEntity.any { e -> (guard("name") { e.getName() } ?: "") == "Roller" }) { v ->
                        HLog.i("点按：${guard("n") { v.targetEntity?.getName() }}（${v.interactionKind}）")
                        Game.onTap(v.targetEntity)
                    }
                }
                .pointerInput(Unit) {
                    detectSpatialDragGesture(
                        context,
                        TargetEntity.any { e -> isGrab(e) },
                        onDragStart = { _, v ->
                            HLog.i("拖拽开始：${guard("n") { v.targetEntity?.getName() }}（${v.interactionKind}）")
                            Game.onDragStart(v.targetEntity)
                        },
                        onDragEnd = { Game.onDragEnd(false) },
                        onDragCancel = { Game.onDragEnd(true) },
                    ) { v ->
                        val d = v.dragAmount
                        // official HomeStage sample: x as is, y flipped, z as is (px → m)
                        Game.onDragDelta(d.x * mPerPx * StageHost.dragGain, -d.y * mPerPx * StageHost.dragGain, d.z * mPerPx * StageHost.dragGain, System.nanoTime())
                    }
                },
        attachments = { AttachmentPanel(BANNER_ID) { Banner3D() } },
    ) { content, attachments ->
        StageHost.build(content)
        guard("banner attachment") {
            val panel = attachments.entity(BANNER_ID)
            if (panel == null) HLog.w("3D 横幅附件不可用（attachments.entity=null）")
            else Game.post { StageHost.parkBanner(panel) }
        }
    }
}

/** Big calligraphic banner floating above the painting (Compose attachment). */
@Composable
private fun Banner3D() {
    val b = Game.banner
    Box(modifier = Modifier.width(900.dp), contentAlignment = Alignment.Center) {
        if (b.isNotEmpty()) {
            Text(
                b,
                color = Color(0xFFB8301C),
                fontSize = 64.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.background(Color(0xCCF1EADB), RoundedCornerShape(18.dp)).padding(horizontal = 28.dp, vertical = 10.dp),
            )
        }
    }
}

object StageHost {
    @Volatile var stageOpen = false

    /** Extra multiplier on drag movement (debug). */
    @Volatile var dragGain = 1f
    private val subs = ArrayList<Cancellable>()
    private var root: Entity? = null

    fun build(content: SpatialViewContent) {
        guard("build Stage") {
            val r = Geo.group("StageRoot")
            content.addEntity(r)
            root = r
            // anchor aligned with the Stage container frame (floor origin, -Z forward), as in spike-portal
            val p = r.convertPositionFrom(Vector3.ZERO, null)
            val q = r.convertRotationFrom(Quat.identity(), null)
            val s = r.convertScaleFrom(Vector3.ONE, null)
            val anchor =
                Entity().apply {
                    setName("StageAnchor")
                    components.set(
                        TransformComponent().apply {
                            position = p
                            quaternion = q
                            scaleVector = s
                        }
                    )
                }
            r.addChild(anchor)
            subs += content.subscribe(SceneEvents.Update::class.java) { ev ->
                try {
                    Game.tick(ev.deltaTime)
                } catch (t: Throwable) {
                    HLog.e("tick", t)
                }
            }
            Game.onStageReady(r, anchor)
            HLog.ok("Stage 就绪：anchor=${p.fmt()} scale=${s.fmt()}")
        }
    }

    fun parkBanner(panel: Entity) {
        val paper = Painting.paper ?: return
        guard("park banner") {
            paper.addChild(panel)
            val tf = Geo.tf(panel) ?: TransformComponent().also { panel.components.set(it) }
            tf.position = v3(0f, Painting.TOP + 0.6f, 0.05f)
            Painting.banner = panel
            HLog.i("3D 横幅已挂在画上方")
        }
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        root = null
        stageOpen = false
        Game.onStageDisposed()
    }

    suspend fun open(nav: SpatialNavigator) {
        guard("openStage(Mixed)") {
            val r = nav.openStage(Ids.STAGE, StageStyle.Mixed)
            HLog.i("openStage(Mixed) → $r")
        }
    }

    suspend fun close() {
        guard("closeStage") { closeStage() }
    }
}
