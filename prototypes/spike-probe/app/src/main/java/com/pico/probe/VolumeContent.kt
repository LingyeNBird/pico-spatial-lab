package com.pico.probe

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.ui.foundation.content.SpatialView

/** A small Volume with a coloured cube. A samples relative positions; B can show the Stage camera feed. */
@Composable
fun VolumeContent(id: String) {
    val isA = id == Ids.VOL_A
    val subs = remember { ArrayList<Cancellable>() }
    DisposableEffect(id) {
        if (isA) Probe.volAOpen = true else Probe.volBOpen = true
        PLog.i("Volume ${if (isA) "A" else "B"} 已打开")
        onDispose {
            subs.forEach { guard("cancel") { it.cancel() } }
            if (isA) {
                Probe.volA = null
                Probe.volAOpen = false
            } else {
                Probe.volB = null
                Probe.volBOpen = false
            }
            PLog.i("Volume ${if (isA) "A" else "B"} 已关闭")
        }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ ->
        guard("build volume $id") {
            val root = Geo.group(if (isA) "VolA" else "VolB")
            content.addEntity(root)
            val cube = Geo.model(root, "cube", Geo.box(0.16f, 0.16f, 0.16f), Geo.unlit(if (isA) "#C8402A" else "#2A7FC8"), v3(0f, 0f, 0f))
            Geo.model(root, "dot", Geo.sphere(0.03f), Geo.unlit("#FFFFFF"), v3(0f, 0.13f, 0f))
            if (isA) Probe.volA = root else Probe.volB = root
            var angle = 0f
            var monitor: Entity? = null
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        angle = (angle + ev.deltaTime * 30f) % 360f
                        Geo.tf(cube)?.eulerAngles = EulerAngles(0f, angle, 0f)
                        if (isA) Probe.sample(ev.deltaTime)
                        if (!isA && Probe.wantMonitorInB && monitor == null) {
                            val mat = StageScene.captureMaterial
                            if (mat == null) {
                                Probe.wantMonitorInB = false
                                PLog.w("场景相机还没创建（先打开 Stage）")
                            } else {
                                monitor = Geo.model(root, "monitorB", Geo.plane(0.32f, 0.18f), mat, v3(0f, -0.15f, 0.1f))
                                PLog.ok("已在 Volume B 里放了一块屏幕，显示 Stage 里场景相机的画面")
                            }
                        }
                    } catch (t: Throwable) {
                        PLog.e("volume update", t)
                    }
                }
            PLog.ok("Volume ${if (isA) "A" else "B"} 场景就绪")
        }
    }
}
