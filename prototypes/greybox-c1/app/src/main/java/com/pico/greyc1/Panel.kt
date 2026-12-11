package com.pico.greyc1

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.delay

/** 控制面板（2D 窗口）：场记板、镜头选择、重置、实验开关、帧率、日志。 */
@Composable
fun Panel() {
    val nav = LocalSpatialNavigator.current
    LaunchedEffect(Unit) {
        GLog.i("面板已打开（logcat 标签 ${GLog.TAG}）。自动打开片场和监视器…")
        guard("open set") { nav.openWindowContainer(Hub.SET, "set") }
    }
    // the monitor is opened right after the set exists, so it can be placed above it
    LaunchedEffect(Hub.setOpen) {
        if (Hub.setOpen && !Hub.monOpen) {
            delay(600)
            guard("open monitor") { nav.openWindowContainer(Hub.MONITOR, "monitor") }
        }
    }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xEE16181D), RoundedCornerShape(24.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("借位片场 · 灰盒", color = Color.White, fontSize = 26.sp)
        Readout(Hub.status)
        if (Hub.shotBrief.isNotEmpty()) Text(Hub.shotBrief, color = Color(0xFF9FC3FF), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (n in 1..4) Btn(if (Hub.shotNo == n) "【镜头 $n】" else "镜头 $n") { Game.post { Game.loadShot(n) } }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("场记板 · 开拍") { Game.post { Game.slate() } }
            Btn("重置（回到开拍前）") { Game.post { Game.reset() } }
            if (!Hub.setOpen) Btn("打开片场") { nav.openWindowContainer(Hub.SET, "set") }
            if (!Hub.monOpen) Btn("打开监视器") { nav.openWindowContainer(Hub.MONITOR, "monitor") }
        }
        Readout(Hub.camInfo)

        Text("实验开关", color = Color(0xFF9FC3FF), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("吸附", Exp.snap) { Exp.snap = it }
            Toggle("黄线", Exp.seamLine) { Exp.seamLine = it }
            Toggle("第一次借位慢动作", Exp.slowmo) { Exp.slowmo = it }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Toggle("开拍后可拖在播机位", Exp.dragOnAir) { Exp.dragOnAir = it }
            Toggle("PVW 降到 10 fps", Exp.pvwLowFps) { v ->
                Exp.pvwLowFps = v
                Game.post { Game.reapplyRates() }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("拖动增益 ×${Exp.dragGain}") {
                val g = listOf(0.5f, 1f, 1.5f, 3f, 6f)
                Exp.dragGain = g[(g.indexOf(Exp.dragGain) + 1) % g.size]
                GLog.i("拖动增益改为 ×${Exp.dragGain}")
            }
            Btn("容差 ${Cfg.tolPx.toInt()} px") {
                val t = listOf(8.0, 12.0, 4.0)
                Cfg.tolPx = t[(t.indexOf(Cfg.tolPx) + 1).mod(t.size)]
                GLog.evt("R2 容差改为 ${Cfg.tolPx.toInt()} px")
                Game.post { Game.recomputeSnaps() }
            }
            Toggle("调试数值（会剧透）", Exp.debugNums) { Exp.debugNums = it }
            Btn("画面方向：" + listOf("正常", "上下翻转", "左右翻转")[Exp.flipMode]) {
                Exp.flipMode = (Exp.flipMode + 1) % 3
                GLog.i("监视器画面方向：${listOf("正常", "上下翻转", "左右翻转")[Exp.flipMode]}")
            }
        }
        Readout(Hub.fpsText)
        Text(Hub.selfTest, color = Color(0xFF8DE59A), fontSize = 13.sp)
        if (Exp.debugNums && Hub.selfTestDetail.isNotEmpty()) Text(Hub.selfTestDetail, color = Color(0xFF8DE59A), fontSize = 12.sp)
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
                            "[EVT]" in line -> Color(0xFFFFFFFF)
                            else -> Color(0xFFB8B8B8)
                        },
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun Readout(text: String) {
    if (text.isEmpty()) return
    Text(text, color = Color(0xFFF1EADB), fontSize = 15.sp, modifier = Modifier.fillMaxWidth().background(Color(0xFF23262E), RoundedCornerShape(10.dp)).padding(10.dp))
}

@Composable
private fun Btn(label: String, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }) { Text(label, fontSize = 15.sp) }
}

@Composable
private fun Toggle(label: String, on: Boolean, set: (Boolean) -> Unit) {
    Btn("$label：${if (on) "开" else "关"}") {
        set(!on)
        GLog.evt("实验开关「$label」→ ${if (!on) "开" else "关"}")
    }
}
