package com.pico.spike.splat

import android.os.Debug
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
import com.pico.spatial.ui.platform.containers.closeStage
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun MainPanel() {
    val context = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    var spaceState by remember { mutableStateOf("-") }
    var uiFps by remember { mutableStateOf("-") }
    var mem by remember { mutableStateOf("-") }

    LaunchedEffect(Unit) {
        SpikeLog.i("Main window up. SDK BOM 6.3.4. Logcat tag: ${SpikeLog.TAG}")
        Spike.files = guard("scan") { SplatLoader.scan(context) } ?: emptyList()
        var last = ""
        while (true) {
            val s = guard("getSelfSpaceState") { context.getSelfSpaceState().toString() } ?: "ERR"
            if (s != last) {
                SpikeLog.i("SpaceState → $s")
                last = s
            }
            spaceState = s
            val rt = Runtime.getRuntime()
            mem = "Java %d MB · native %d MB".format(
                (rt.totalMemory() - rt.freeMemory()) / 1048576, Debug.getNativeHeapAllocatedSize() / 1048576
            )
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
                    uiFps = "%.1f fps".format(frames * 1e9 / (now - t0))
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
            modifier = Modifier.width(560.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Title("0. 加载方式 / 显示选项")
            Btn("加载方式：${Spike.method.label}（点击切换）") {
                Spike.method = LoadMethod.entries[(Spike.method.ordinal + 1) % LoadMethod.entries.size]
                SpikeLog.i("load method → ${Spike.method.name}")
            }
            Btn("性能模式 enablePerformanceMode：${if (Spike.perfMode) "ON" else "OFF"}") { Spike.togglePerfMode() }
            Btn("绕 X 轴翻转 180°：${if (Spike.flipX) "ON" else "OFF"}（扫描件上下颠倒时用）") { Spike.toggleFlip() }

            Title("1. 程序生成的 splat（运行时 Kotlin 生成，无第三方资产）")
            Btn("星系 6k · PLY", enabled = !Spike.busy) { Spike.loadGenerated(context, "galaxy", 6000, "ply") }
            Btn("星系 6k · SPZ v2（自写编码器）", enabled = !Spike.busy) { Spike.loadGenerated(context, "galaxy", 6000, "spz") }
            Btn("星系 6k · PLY 含 45 个 f_rest（SH3 兼容性）", enabled = !Spike.busy) {
                Spike.loadGenerated(context, "galaxy", 6000, "ply", sh3 = true)
            }
            Btn("棋盘球 8k · PLY（拼合测试最清楚）", enabled = !Spike.busy) { Spike.loadGenerated(context, "checker", 8000, "ply") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(50_000, 200_000, 500_000).forEach { n ->
                    Button(onClick = { guard("gen") { Spike.loadGenerated(context, "galaxy", n, "ply") } }, enabled = !Spike.busy) {
                        Text("压力 ${n / 1000}k")
                    }
                }
            }

            Title("2. 设备上的文件（Download / 应用目录）")
            Btn("刷新文件列表") { Spike.files = SplatLoader.scan(context) }
            if (Spike.files.isEmpty()) Text("（没找到 .ply/.spz/.spz4/.sog，见 README 的 adb push 步骤）", color = Color(0xFFAAAAAA), fontSize = 14.sp)
            Spike.files.forEach { f ->
                Btn(
                    "${f.file.name} · ${f.file.length() / 1024} KB · ${f.count?.let { "%,d splats".format(it) } ?: "数量未知"} · ${f.file.parentFile?.name}",
                    enabled = !Spike.busy,
                ) { Spike.loadFile(f) }
            }

            Title("3. 容器：Volume / Stage 1:1 / 降临")
            Btn(if (Spike.volumeOpen) "关闭 Volume" else "打开 Volume") {
                if (Spike.volumeOpen) nav.closeWindowContainer(Spike.VOLUME_ID, "main")
                else nav.openWindowContainer(Spike.VOLUME_ID, "main", null)
            }
            Btn("打开 Stage：Mixed（透视）") {
                scope.launch { guard("openStage Mixed") { SpikeLog.i("openStage(Mixed) → ${nav.openStage(Spike.STAGE_ID, StageStyle.Mixed)}") } }
            }
            Btn("打开 Stage：Full（全虚拟）") {
                scope.launch { guard("openStage Full") { SpikeLog.i("openStage(Full) → ${nav.openStage(Spike.STAGE_ID, StageStyle.Full)}") } }
            }
            Btn("关闭 Stage", enabled = Spike.stageOpen) { scope.launch { guard("closeStage") { closeStage() } } }
            Btn("Stage 摆放：${Spike.placement.label}") { Spike.togglePlacement() }
            Btn("Stage 改用独立资源（测跨容器共享）", enabled = Spike.stageOpen && !Spike.busy) { Spike.reloadStageOwn() }
            Btn("降临：微缩 → 1:1（3 秒）", enabled = Spike.stageOpen) { Spike.startDescent() }

            Title("4. 视角拼合（Stage 内）")
            Btn("以当前头部位置为视点 C，切成 4×3 块", enabled = Spike.stageOpen && !Spike.busy) { Spike.buildPuzzleSliced() }
            Btn("以当前头部位置为视点 C，复制 6 份（任意格式）", enabled = Spike.stageOpen) { Spike.buildPuzzleCopies() }
            Btn("拼合 ⇄ 打散（动画）", enabled = Spike.stageOpen) { Spike.toggleAssemble() }
            Btn("自动拼合（误差 < 5 cm）：${if (Spike.autoAssemble) "ON" else "OFF"}") { Spike.autoAssemble = !Spike.autoAssemble }
            Btn("清除拼图") { Spike.clearPuzzle() }

            Title("5. 遮挡 / 透明度")
            Btn("遮挡测试物体：${if (Spike.occluders) "ON" else "OFF"}") { Spike.toggleOccluders() }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1f, 0.5f, 0.2f, 0f).forEach { v ->
                    Button(onClick = { guard("opacity") { Spike.setOpacityAll(v) } }) { Text("α $v") }
                }
            }
            Btn("渐变循环 1→0→1：${if (Spike.fading) "ON" else "OFF"}") { Spike.toggleFade() }
            Btn("Opacity 组件：${Spike.opacityTarget.label}") { Spike.cycleOpacityTarget() }
            Btn("清空日志") { SpikeLog.lines.clear() }
        }

        // ------------------------------------------------ stats + log
        Column(
            modifier =
                Modifier.fillMaxSize()
                    .background(Color(0xE6151515), RoundedCornerShape(20.dp))
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Stat("帧率 Volume", Spike.fpsVolume)
            Stat("帧率 Stage", Spike.fpsStage)
            Stat("帧率 平面UI", uiFps)
            Stat("当前资源", Spike.assetText)
            Stat("加载耗时", Spike.loadText + if (Spike.busy) "（加载中…）" else "")
            Stat("包围盒", Spike.boundsText)
            Stat("Volume splat 数", Spike.countVolume)
            Stat("Stage splat 数", Spike.countStage)
            Stat("Stage 资源", Spike.stageResText)
            Stat("SpaceState", spaceState)
            Stat("HMD", Spike.hmdText)
            Stat("视点误差", Spike.alignText)
            Stat("错位角", Spike.alignAngleText)
            Stat("opacity", "%.2f · %s · 性能模式 %s".format(Spike.opacity, Spike.opacityTarget.name, if (Spike.perfMode) "ON" else "OFF"))
            Stat("内存", mem)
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
    Text(t, color = Color.White, fontSize = 19.sp, modifier = Modifier.padding(top = 8.dp))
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
        Text(k, color = Color(0xFF9FC3FF), fontSize = 15.sp, modifier = Modifier.width(150.dp))
        Text(v, color = Color.White, fontSize = 15.sp)
    }
}
