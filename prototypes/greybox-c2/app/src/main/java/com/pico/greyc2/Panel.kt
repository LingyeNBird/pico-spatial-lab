package com.pico.greyc2

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.delay

/** 控制面板（2D 窗口）：关卡、重置、开关、各岛仰角/时辰、窗口位姿更新统计、帧率、日志。 */
@Composable
fun Panel() {
    val nav = LocalSpatialNavigator.current
    Hub.nav = nav
    LaunchedEffect(Unit) { GLog.i("面板已打开（logcat 标签 ${GLog.TAG}）。先开太阳窗口，再在它两侧开岛…") }
    // window reconciler: sun first (islands are placed relative to it), then 牛郎岛, then 织女岛
    LaunchedEffect(Hub.wantSun, Hub.wantA, Hub.wantB, Hub.sunOpen) {
        if (Hub.wantSun && !Hub.sunOpen) {
            delay(300)
            GLog.i("打开太阳窗口")
            Hub.open(Hub.SUN)
            return@LaunchedEffect
        }
        if (!Hub.wantSun && Hub.sunOpen) Hub.close(Hub.SUN)
        delay(600)
        if (Hub.wantA && !Hub.islOpenA) {
            GLog.i("打开牛郎岛（放在太阳窗口左侧）")
            Hub.open(Hub.ISL[0])
            delay(600)
        }
        if (Hub.wantB && !Hub.islOpenB) {
            GLog.i("打开织女岛（放在太阳窗口右侧）")
            Hub.open(Hub.ISL[1])
        }
    }
    // panel frame rate
    LaunchedEffect(Unit) {
        var n = 0
        var t0 = 0L
        while (true) {
            withFrameNanos { now ->
                if (t0 == 0L) t0 = now
                n++
                if (now - t0 >= 1_000_000_000L) {
                    Hub.panelFps = n * 1e9f / (now - t0)
                    n = 0
                    t0 = now
                }
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xEE16181D), RoundedCornerShape(24.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("方位天时 · 灰盒", color = Color.White, fontSize = 24.sp)
        Readout(Hub.status, if (Hub.won) Color(0xFF8DE59A) else Color(0xFFF1EADB))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in 1..3) {
                val t = Game.title(n)
                Btn(if (Hub.levelNo == n) "【$t】" else t) { goLevel(n) }
            }
            Btn("重置本关") { Game.post { Game.reset() } }
            if (Hub.won && Hub.levelNo < 3) Btn("下一关 →") { goLevel(Hub.levelNo + 1) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!Hub.sunOpen) Btn("打开太阳窗口") { Hub.wantSun = true; Hub.open(Hub.SUN) }
            if (!Hub.islOpenA) Btn("打开牛郎岛") { Hub.wantA = true; Hub.open(Hub.ISL[0]) }
            if (!Hub.islOpenB) Btn("打开织女岛") { Hub.wantB = true; Hub.open(Hub.ISL[1]) }
            if (Hub.islOpenB && Hub.levelNo == 1) Btn("关闭织女岛") { Hub.wantB = false; Hub.close(Hub.ISL[1]) }
        }
        Readout(Hub.islandText)

        Text("实验开关", color = Color(0xFF9FC3FF), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("天穹小日轮", Exp.discs) { Exp.discs = it }
            Toggle("调试数值（会剧透）", Exp.debugNums) { Exp.debugNums = it }
            Btn("天色过渡：" + fadeName(Exp.skyFade)) {
                val opts = listOf(0f, 0.4f, 1.2f)
                Exp.skyFade = opts[(opts.indexOf(Exp.skyFade) + 1).mod(opts.size)]
                GLog.evt("实验开关「天色过渡」→ ${fadeName(Exp.skyFade)}")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("太阳光针", Exp.needles) { Exp.needles = it }
            Toggle("影子", Exp.shadows) { Exp.shadows = it }
            Toggle("太阳可前后拖", Exp.zDrag) { Exp.zDrag = it }
            Btn("拖动增益 ×${Exp.dragGain}") {
                val g = listOf(1f, 1.5f, 2f, 0.5f)
                Exp.dragGain = g[(g.indexOf(Exp.dragGain) + 1).mod(g.size)]
                GLog.evt("实验开关「拖动增益」→ ×${Exp.dragGain}")
            }
            Toggle("光照方向翻转", Exp.flipLight) { Exp.flipLight = it }
        }
        if (Exp.debugNums && Hub.debugText.isNotEmpty()) Readout(Hub.debugText, Color(0xFFFFD27B))
        Readout(Hub.layoutText, Color(0xFFB8D8FF))
        Readout(Hub.poseText, Color(0xFFD8C8FF))
        Readout(Hub.fpsText)
        Text(Hub.selfTest, color = Color(0xFF8DE59A), fontSize = 12.sp)
        if (Exp.debugNums && Hub.selfTestDetail.isNotEmpty()) Text(Hub.selfTestDetail, color = Color(0xFF8DE59A), fontSize = 11.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("清空日志") { GLog.lines.clear() }
            Btn("插入标记") { GLog.evt("—————— 标记 ——————") }
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0E0F12), RoundedCornerShape(12.dp)).padding(8.dp)) {
            items(GLog.lines) { line ->
                Text(
                    line,
                    color =
                        when {
                            "[ERR]" in line -> Color(0xFFFF7B7B)
                            "[WARN]" in line -> Color(0xFFFFD27B)
                            "[OK]" in line -> Color(0xFF8DE59A)
                            "[POSE]" in line -> Color(0xFFC9B8FF)
                            "[EVT]" in line -> Color(0xFFFFFFFF)
                            else -> Color(0xFFB8B8B8)
                        },
                    fontSize = 12.sp,
                )
            }
        }
    }
}

private fun fadeName(f: Float) = if (f <= 0.01f) "瞬间" else "%.1f s".format(f)

private fun goLevel(n: Int) {
    when (n) {
        1 -> {
            Hub.wantSun = true
            Hub.wantA = true
        }
        2 -> {
            Hub.wantSun = true
            Hub.wantA = true
            Hub.wantB = true
        }
        3 -> {
            Hub.wantA = true
            Hub.wantB = true
        }
    }
    Game.post { Game.loadLevel(n) }
}

@Composable
private fun Readout(text: String, color: Color = Color(0xFFF1EADB)) {
    if (text.isEmpty()) return
    Text(text, color = color, fontSize = 14.sp, modifier = Modifier.fillMaxWidth().background(Color(0xFF23262E), RoundedCornerShape(10.dp)).padding(8.dp))
}

@Composable
private fun Btn(label: String, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }) { Text(label, fontSize = 14.sp) }
}

@Composable
private fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) {
    Btn("$label：${if (on) "开" else "关"}") {
        set(!on)
        GLog.evt("实验开关「$label」→ ${if (!on) "开" else "关"}")
    }
}
