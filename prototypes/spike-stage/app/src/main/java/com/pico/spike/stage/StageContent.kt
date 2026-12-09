package com.pico.spike.stage

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import com.pico.spatial.core.container.SpatialImmersionListener
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.SurroundingsEffect
import com.pico.spatial.ui.platform.containers.closeStage
import kotlinx.coroutines.delay

private const val HUD_ID = "stage_hud"

@Composable
fun StageContent() {
    val hmd = androidx.compose.runtime.remember { HMDTrackingProvider() }
    val immersionListener = androidx.compose.runtime.remember {
        object : SpatialImmersionListener {
            override fun onStageImmersionChanged(a: Int, b: Int) {
                Spike.immersionText = "onStageImmersionChanged($a, $b)"
                SpikeLog.i("Stage immersion changed: ($a, $b)")
            }
        }
    }

    DisposableEffect(hmd) {
        guard("HMDTrackingProvider.start") {
            val r = hmd.start()
            SpikeLog.i("HMDTrackingProvider.start() = $r, supportState=${hmd.supportState}, state=${hmd.state}")
        }
        guard("registerStageImmersionListener (reflection)") {
            HiddenApi.immersionListener(immersionListener, register = true)
        }
        onDispose {
            guard("unregisterStageImmersionListener (reflection)") {
                HiddenApi.immersionListener(immersionListener, register = false)
            }
            guard("HMDTrackingProvider.stop") { hmd.stop() }
            Spike.onStageDisposed()
        }
    }
    val gotHmd = androidx.compose.runtime.remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    LaunchedEffect(hmd) {
        hmd.dataFlow.collect { d ->
            if (gotHmd.compareAndSet(false, true)) {
                SpikeLog.ok("first HMD sample: pos=${d.hmdPose.position.fmt()} (Stage space, y = eye height)")
            }
            Spike.onHmd(d.hmdPose.position, d.hmdPose.rotation)
        }
    }
    // Retry start() a few times: Full Space may not be fully entered when the Stage first composes.
    LaunchedEffect(hmd) {
        repeat(3) { attempt ->
            delay(1500)
            if (gotHmd.get()) return@LaunchedEffect
            guard("HMD retry") {
                SpikeLog.w("No HMD data yet (state=${hmd.state}, support=${hmd.supportState}) → restart #${attempt + 1}")
                hmd.stop()
                SpikeLog.i("HMDTrackingProvider.start() retry = ${hmd.start()}")
            }
        }
        if (!gotHmd.get()) {
            val latest = guard("latestData") { hmd.latestData }
            SpikeLog.e("HMD: still no dataFlow sample after retries; latestData=$latest")
        }
    }

    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = {
            AttachmentPanel(HUD_ID) {
                Column(
                    modifier =
                        Modifier.width(560.dp)
                            .background(Color(0xCC1E1E1E), RoundedCornerShape(24.dp))
                            .padding(20.dp)
                ) {
                    Text("Stage HUD (只读)", color = Color.White, fontSize = 22.sp)
                    Text("HMD: ${Spike.hmdText}", color = Color.White, fontSize = 16.sp)
                    Text("Stage 场景帧率: ${Spike.fpsStage}", color = Color.White, fontSize = 16.sp)
                    Text("模式: ${Spike.stageModeLabel}  ${Spike.immersionText}", color = Color.White, fontSize = 16.sp)
                    Text("小屋: ${Spike.where}  慢动作: ${if (Spike.slowMo) "ON" else "OFF"}", color = Color.White, fontSize = 16.sp)
                    Text("实体数: ${Spike.entityCount}", color = Color.White, fontSize = 16.sp)
                }
            }
        },
    ) { content, attachments ->
        Spike.buildStage(content)
        guard("HUD attach") {
            attachments.entity(HUD_ID)?.let { hud ->
                hud.components.get<TransformComponent>()?.apply {
                    position = Vector3(-1.3f, 1.45f, -2.4f)
                    eulerAngles = EulerAngles(0f, 25f, 0f)
                }
                Spike.stageAnchor?.addChild(hud) ?: content.addEntity(hud)
            }
        }
    }
}

/** Opening the Stage with optional SurroundingsEffect. */
object StageLauncher {
    suspend fun open(context: Context, nav: SpatialNavigator, style: StageStyle, effect: SurroundingsEffect?) {
        if (Spike.stageOpen) {
            SpikeLog.i("Stage already open → closing first to apply new style/effect")
            close()
            delay(800)
        }
        val label = "${style.name}" + (effect?.let { " + ${describe(it)}" } ?: "")
        guard("openStage($label)") {
            if (effect == null) {
                // Official public API (6.3.4): no surroundingsEffect parameter.
                val r = nav.openStage(Spike.STAGE_ID, style)
                SpikeLog.i("SpatialNavigator.openStage($label) → $r")
            } else {
                // 6.3.4: public SpatialNavigator.openStage has NO surroundingsEffect parameter, and
                // every bridge (SUISpatialContainerManager, toStageProperties, core
                // SpatialContainerManager) is Kotlin-internal. Degraded path: reflectively call
                // core SpatialContainerManager.openStageForResult(..., dimming, colorMultiply, cb),
                // exactly what the internal SUI layer does.
                HiddenApi.openStageWithSurroundings(context, Spike.STAGE_ID, style, effect)
            }
            Spike.stageModeLabel = label
        }
    }

    suspend fun close() {
        Spike.rescueCottage()
        guard("closeStage") { closeStage() }
        SpikeLog.i("closeStage() called")
    }

    fun describe(e: SurroundingsEffect) =
        when (e) {
            is SurroundingsEffect.Dimming -> "Dimming(${e.dimming})"
            is SurroundingsEffect.ColorMultiply -> "ColorMultiply(${e.color.r},${e.color.g},${e.color.b})"
            else -> e.toString()
        }
}
