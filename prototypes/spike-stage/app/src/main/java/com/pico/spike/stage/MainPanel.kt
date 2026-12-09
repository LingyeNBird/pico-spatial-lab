package com.pico.spike.stage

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
import com.pico.spatial.ui.platform.containers.ColorScale
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.SurroundingsEffect
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MainPanel() {
    val context = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var spaceState by remember { mutableStateOf("-") }
    var uiFps by remember { mutableStateOf("-") }

    // read-only polling: space state + entity count (1 Hz-ish)
    LaunchedEffect(Unit) {
        SpikeLog.i("Main window up. SDK BOM 6.3.4. Logcat tag: ${SpikeLog.TAG}")
        var last = ""
        while (true) {
            val s = guard("getSelfSpaceState") { context.getSelfSpaceState().toString() } ?: "ERR"
            if (s != last) {
                SpikeLog.i("SpaceState → $s")
                last = s
            }
            spaceState = s
            Spike.entityCount = Spike.countEntities()
            delay(700)
        }
    }
    // planar-window UI frame rate (Choreographer via withFrameNanos)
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

    Row(
        modifier = Modifier.fillMaxSize().padding(20.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // ------------------------------------------------ controls
        Column(
            modifier = Modifier.width(520.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Title("1. 平面窗口 → Volume")
            Btn(if (Spike.volumeOpen) "关闭 Volume" else "打开 Volume（微缩小岛）") {
                if (Spike.volumeOpen) {
                    nav.closeWindowContainer(Spike.VOLUME_ID, "main")
                    SpikeLog.i("closeWindowContainer(${Spike.VOLUME_ID})")
                } else {
                    nav.openWindowContainer(Spike.VOLUME_ID, "main", null)
                    SpikeLog.i("openWindowContainer(${Spike.VOLUME_ID})")
                }
            }

            Title("2/3. Stage（Full Space）+ 环境效果")
            Btn("打开 Stage：Mixed（透视，无效果）") {
                scope.launch { StageLauncher.open(context, nav, StageStyle.Mixed, null) }
            }
            Btn("打开 Stage：Mixed + Dimming 0.7（调暗）") {
                scope.launch { StageLauncher.open(context, nav, StageStyle.Mixed, SurroundingsEffect.Dimming(0.7f)) }
            }
            Btn("打开 Stage：Mixed + ColorMultiply 暖橙") {
                scope.launch {
                    StageLauncher.open(context, nav, StageStyle.Mixed, SurroundingsEffect.ColorMultiply(ColorScale(1.0f, 0.62f, 0.35f)))
                }
            }
            Btn("打开 Stage：Full（全虚拟）") {
                scope.launch { StageLauncher.open(context, nav, StageStyle.Full, null) }
            }
            Btn("关闭 Stage", enabled = Spike.stageOpen) { scope.launch { StageLauncher.close() } }

            Title("2. 跨容器飞行（moveAcrossContainersTo）")
            Btn("小屋 飞到 Stage 并放大到 1:1", enabled = Spike.where == Spike.Where.VOLUME && Spike.stageOpen) {
                Spike.flyToStage()
            }
            Btn("小屋 飞回 Volume", enabled = Spike.where == Spike.Where.STAGE && Spike.volumeOpen) {
                Spike.flyBack()
            }

            Title("4/5. 粒子 / 慢动作")
            Btn("掉落 6 个箱子（物理着陆 → 粒子）") { Spike.dropCrates() }
            Btn(if (Spike.slowMo) "慢动作：ON（×${Spike.SLOWMO_SPEED}）→ 关闭" else "慢动作：OFF → 开启 ×${Spike.SLOWMO_SPEED}") {
                Spike.toggleSlowMo()
            }
            Btn("手动触发一次粒子") { Spike.testParticles() }

            Title("6. 压力测试")
            Btn("实体数量 ×2（复制小岛道具）") { Spike.doubleEntities() }
            Btn("清空日志") { SpikeLog.lines.clear() }
        }

        // ------------------------------------------------ stats + log
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .background(Color(0xE6151515), RoundedCornerShape(20.dp))
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Stat("帧率 Volume 场景", Spike.fpsVolume)
            Stat("帧率 Stage 场景", Spike.fpsStage)
            Stat("帧率 平面窗口UI", "$uiFps fps")
            Stat("实体数量", "${Spike.entityCount}（道具组 ${Spike.propCount}）")
            Stat("SpaceState（只读）", spaceState)
            Stat("Stage", if (Spike.stageOpen) "已打开：${Spike.stageModeLabel}" else "未打开")
            Stat("Immersion", Spike.immersionText)
            Stat("Volume", if (Spike.volumeOpen) "已打开 ≈%.3f m 立方".format(Spike.volumeSizeM) else "未打开")
            Stat("小屋位置", Spike.where.name)
            Stat("比例", Spike.scaleText)
            Stat("慢动作", if (Spike.slowMo) "ON ×${Spike.SLOWMO_SPEED}" else "OFF")
            Stat("HMD", Spike.hmdText)
            Text("— 日志（最新在上）—", color = Color(0xFFAAAAAA), fontSize = 15.sp)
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
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun Title(t: String) {
    Text(t, color = Color.White, fontSize = 20.sp, modifier = Modifier.padding(top = 8.dp))
}

@Composable
private fun Btn(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(label)
    }
}

@Composable
private fun ColumnScope.Stat(k: String, v: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(k, color = Color(0xFF9FC3FF), fontSize = 16.sp, modifier = Modifier.width(190.dp))
        Text(v, color = Color.White, fontSize = 16.sp)
    }
}
