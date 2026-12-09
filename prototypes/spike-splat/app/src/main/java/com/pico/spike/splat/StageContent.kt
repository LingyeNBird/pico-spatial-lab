package com.pico.spike.splat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

private const val HUD_ID = "splat_hud"

@Composable
fun StageContent() {
    val hmd = remember { HMDTrackingProvider() }
    DisposableEffect(hmd) {
        guard("HMDTrackingProvider.start") {
            val r = hmd.start()
            SpikeLog.i("HMDTrackingProvider.start() = $r, support=${hmd.supportState}, state=${hmd.state}")
        }
        onDispose {
            guard("HMDTrackingProvider.stop") { hmd.stop() }
            Spike.onStageDisposed()
        }
    }
    val gotHmd = remember { AtomicBoolean(false) }
    LaunchedEffect(hmd) {
        hmd.dataFlow.collect { d ->
            if (gotHmd.compareAndSet(false, true)) {
                SpikeLog.ok("first HMD sample: pos=${d.hmdPose.position.fmt()} (Stage space, y = eye height)")
            }
            Spike.onHmd(d.hmdPose.position, d.hmdPose.rotation)
        }
    }
    // Full Space may not be entered yet when the Stage first composes → retry start().
    LaunchedEffect(hmd) {
        repeat(3) { attempt ->
            delay(1500)
            if (gotHmd.get()) return@LaunchedEffect
            guard("HMD retry") {
                SpikeLog.w("No HMD data yet (state=${hmd.state}) → restart #${attempt + 1}")
                hmd.stop()
                SpikeLog.i("HMDTrackingProvider.start() retry = ${hmd.start()}")
            }
        }
        if (!gotHmd.get()) SpikeLog.e("HMD: still no sample after retries; latestData=${guard("latest") { hmd.latestData }}")
    }

    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = {
            AttachmentPanel(HUD_ID) {
                Column(
                    modifier =
                        Modifier.width(640.dp)
                            .background(Color(0xCC1E1E1E), RoundedCornerShape(24.dp))
                            .padding(20.dp)
                ) {
                    Text("Splat Stage HUD（只读）", color = Color.White, fontSize = 22.sp)
                    Text("帧率 Stage: ${Spike.fpsStage}", color = Color.White, fontSize = 16.sp)
                    Text("资源: ${Spike.assetText}", color = Color.White, fontSize = 16.sp)
                    Text("Stage splat 数: ${Spike.countStage}", color = Color.White, fontSize = 16.sp)
                    Text("HMD: ${Spike.hmdText}", color = Color.White, fontSize = 16.sp)
                    Text("视点: ${Spike.alignText}", color = Color(0xFF8DE59A), fontSize = 18.sp)
                    Text(Spike.alignAngleText, color = Color(0xFF8DE59A), fontSize = 16.sp)
                    Text("opacity ${"%.2f".format(Spike.opacity)} (${Spike.opacityTarget.name})", color = Color.White, fontSize = 16.sp)
                }
            }
        },
    ) { content, attachments ->
        Spike.buildStage(content)
        guard("HUD attach") {
            attachments.entity(HUD_ID)?.let { hud ->
                hud.components.get<TransformComponent>()?.apply {
                    position = Vector3(-1.5f, 1.5f, -2.3f)
                    eulerAngles = EulerAngles(0f, 25f, 0f)
                }
                Spike.stageAnchor?.addChild(hud) ?: content.addEntity(hud)
            }
        }
    }
}
