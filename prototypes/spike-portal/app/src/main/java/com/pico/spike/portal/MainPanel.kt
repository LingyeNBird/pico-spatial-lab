package com.pico.spike.portal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MainPanel() {
    val context = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var spaceState by remember { mutableStateOf("-") }
    var uiFps by remember { mutableStateOf("-") }

    LaunchedEffect(Unit) {
        SpikeLog.i("Main window up. SDK BOM 6.3.4. Logcat tag: ${SpikeLog.TAG}")
        ApiProbe.runAll()
        var last = ""
        while (true) {
            val s = guard("getSelfSpaceState") { context.getSelfSpaceState().toString() } ?: "ERR"
            if (s != last) {
                SpikeLog.i("SpaceState → $s")
                last = s
            }
            spaceState = s
            delay(700)
        }
    }
    LaunchedEffect(Unit) {
        var frames = 0
        var t0 = 0L
        while (true) {
            withFrameNanos { now ->
                if (t0 == 0L) t0 = now
                frames++
                if (now - t0 >= 1_000_000_000L) {
                    uiFps = "%.1f".format(frames * 1e9 / (now - t0))
                    frames = 0
                    t0 = now
                }
            }
        }
    }

    fun openStage(style: StageStyle) = scope.launch { StageLauncher.open(nav, style) }

    Row(modifier = Modifier.fillMaxSize().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        // ------------------------------------------------ controls
        Column(
            modifier = Modifier.width(600.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Title("容器")
            BtnRow {
                Btn(if (Spike.volumeOpen) "关闭 Volume" else "打开 Volume") {
                    if (Spike.volumeOpen) nav.closeWindowContainer(Spike.VOLUME_ID, "main") else nav.openWindowContainer(Spike.VOLUME_ID, "main", null)
                }
                Btn("清空 Volume 场景", Spike.volumeOpen) { Spike.volume?.clearScene() }
            }
            BtnRow {
                Btn("打开 Stage：Mixed") { openStage(StageStyle.Mixed) }
                Btn("打开 Stage：Full") { openStage(StageStyle.Full) }
                Btn("关闭 Stage", Spike.stageOpen) { scope.launch { StageLauncher.close() } }
            }

            Title("1. Volume 深门（是否被容器边界裁剪）")
            BtnRow {
                Btn("深 20 m", Spike.volumeOpen) { if (ApiProbe.ok(1)) PortalScenes.volumeDeep(20f) }
                Btn("深 3 m", Spike.volumeOpen) { if (ApiProbe.ok(1)) PortalScenes.volumeDeep(3f) }
                Btn("深 0.3 m（不越界）", Spike.volumeOpen) { if (ApiProbe.ok(1)) PortalScenes.volumeDeep(maxOf(0.3f, Spike.volumeSizeM * 0.3f)) }
            }

            Title("2. Stage 墙门 + 地洞（PortalCrossable）")
            BtnRow {
                Btn("建墙门+地洞", Spike.stageOpen) { if (ApiProbe.ok(2)) PortalScenes.stageDoors() }
                Btn("墙门发射物理球", Spike.stageOpen) { if (ApiProbe.ok(2)) PortalScenes.launchWallBall() }
                Btn("地洞发射物理球", Spike.stageOpen) { if (ApiProbe.ok(2)) PortalScenes.launchFloorBall() }
            }

            Title("3. PASSTHROUGH 门背景")
            BtnRow {
                Btn("Volume（Shared）", Spike.volumeOpen) { if (ApiProbe.ok(3)) PortalScenes.passthrough(false) }
                Btn("Stage（当前模式）", Spike.stageOpen) { if (ApiProbe.ok(3)) PortalScenes.passthrough(true) }
            }
            Text("所有活动门（门数 ${Spike.portalCount}）：", color = Color(0xFFAAAAAA), fontSize = 14.sp)
            BtnRow {
                Btn("背景 SOLID↔PASSTHROUGH") { if (ApiProbe.ok(3)) PortalScenes.toggleBackground() }
                Btn("panelColor 循环") { PortalScenes.cyclePanelColor() }
            }
            BtnRow {
                Btn("doubleSide 切换") { PortalScenes.toggleDoubleSide() }
                Btn("allowClipping 切换") { PortalScenes.toggleClipping() }
                Btn("allowEntityCrossing 切换") { PortalScenes.toggleCrossing() }
            }

            Title("4. shadowOnly + 聚光灯")
            BtnRow {
                Btn("Volume", Spike.volumeOpen) { if (ApiProbe.ok(4)) ShadowScene.build(false) }
                Btn("Stage", Spike.stageOpen) { if (ApiProbe.ok(4)) ShadowScene.build(true) }
                Btn("shadowOnly 开/关") { ShadowScene.toggleShadowOnly() }
                Btn("灯强度循环") { ShadowScene.cycleIntensity() }
            }

            Title("5. SceneCapture 银幕（渲染到纹理）")
            BtnRow {
                Btn("Volume", Spike.volumeOpen) { if (ApiProbe.ok(5)) CaptureScene.build(false) }
                Btn("Stage", Spike.stageOpen) { if (ApiProbe.ok(5)) CaptureScene.build(true) }
                Btn("分辨率循环") { CaptureScene.cycleResolution() }
            }
            BtnRow {
                Btn("每帧") { CaptureScene.setInterval(0f) }
                Btn("0.1 s") { CaptureScene.setInterval(0.1f) }
                Btn("0.33 s") { CaptureScene.setInterval(0.33f) }
                Btn("暂停") { CaptureScene.pause() }
                Btn("拍一次") { CaptureScene.captureOnce() }
            }
            BtnRow {
                Btn("相机 ENTITY↔EYE_CENTER") { CaptureScene.togglePose() }
                Btn("过滤 列表↔全容器") { CaptureScene.toggleFilter() }
            }

            Title("6. spatialHoverEffect 窗纸")
            BtnRow { Btn("Volume：窗纸挡 3D 宝物", Spike.volumeOpen) { if (ApiProbe.ok(6)) HoverScene.buildVolume() } }
            Text("主窗口 2D 对照（悬停下面的米色块）：", color = Color(0xFFAAAAAA), fontSize = 14.sp)
            if (ApiProbe.ok(6)) HoverScene.MainWindowDemo()

            Title("7. Volume → Stage 带速度破窗")
            BtnRow {
                Btn("建破窗场景", Spike.volumeOpen) { if (ApiProbe.ok(7)) BreakOut.buildVolume() }
                Btn("发射", Spike.volumeOpen) { if (ApiProbe.ok(7)) BreakOut.launch() }
            }
            BtnRow {
                Btn("开 Stage(Mixed) 同时发射", Spike.volumeOpen) {
                    if (ApiProbe.ok(7)) {
                        openStage(StageStyle.Mixed)
                        BreakOut.launch(alsoOpenStage = true)
                    }
                }
                Btn("转移策略：${if (BreakOut.resetRigidBody) "重设 RigidBody" else "只设速度"}") {
                    BreakOut.resetRigidBody = !BreakOut.resetRigidBody
                    SpikeLog.i("[7] 转移策略 → ${if (BreakOut.resetRigidBody) "重设 RigidBody+Collision 再设速度" else "只设 PhysicsVelocityComponent"}")
                }
            }
            Btn("清空日志") { SpikeLog.lines.clear() }
        }

        // ------------------------------------------------ stats + log
        Column(
            modifier = Modifier.fillMaxSize().background(Color(0xE6151515), RoundedCornerShape(20.dp)).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Stat("帧率 Volume 场景", Spike.fpsVolume)
            Stat("帧率 Stage 场景", Spike.fpsStage)
            Stat("帧率 平面窗口UI", "$uiFps fps")
            Stat("SpaceState", spaceState)
            Stat("Volume", if (Spike.volumeOpen) "已打开 ≈%.3f m；场景：%s".format(Spike.volumeSizeM, Spike.volumeScene) else "未打开")
            Stat("Stage", if (Spike.stageOpen) "已打开 ${Spike.stageMode}；场景：${Spike.stageSceneName}" else "未打开")
            Stat("活动门数", "${Spike.portalCount}（上限 8 对）")
            Text("— 日志（最新在上）—", color = Color(0xFFAAAAAA), fontSize = 14.sp)
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(SpikeLog.lines) { line ->
                    Text(
                        line,
                        color =
                            when {
                                "[ERR]" in line -> Color(0xFFFF7B7B)
                                "[WARN]" in line -> Color(0xFFFFD27B)
                                "[OK]" in line -> Color(0xFF8DE59A)
                                else -> Color(0xFFE6E6E6)
                            },
                        fontSize = 13.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Title(t: String) {
    Text(t, color = Color.White, fontSize = 19.sp, modifier = Modifier.padding(top = 6.dp))
}

@Composable
private fun BtnRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun Btn(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }, enabled = enabled) { Text(label, fontSize = 14.sp) }
}

@Composable
private fun ColumnScope.Stat(k: String, v: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(k, color = Color(0xFF9FC3FF), fontSize = 15.sp, modifier = Modifier.width(160.dp))
        Text(v, color = Color.White, fontSize = 15.sp)
    }
}
