package com.pico.probe

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.launch

/** Control window: buttons, live readouts, log. A tiny SpatialView gives the panel an entity to measure. */
@Composable
fun ProbePanel() {
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { PLog.i("探针面板已打开（SDK 6.3.4，logcat 标签 ${PLog.TAG}）") }

    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xEE16181D), RoundedCornerShape(24.dp)).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("空间探针", color = Color.White, fontSize = 26.sp)
            // the panel's own entity (a small dot), used to measure where this window is
            SpatialView(modifier = Modifier.size(36.dp)) { content, _ ->
                guard("panel entity") {
                    val e = Geo.model(null, "panelDot", Geo.sphere(0.006f), Geo.unlit("#8DE59A"), v3(0f, 0f, 0f))
                    content.addEntity(e)
                    Probe.panelEntity = e
                    PLog.i("面板实体已创建")
                }
            }
        }
        Text("测试 1：拖动 Volume A / B 和本面板，看下面的相对位置会不会变", color = Color(0xFF9FC3FF), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(if (Probe.volAOpen) "关闭 Volume A（红）" else "打开 Volume A（红）") {
                if (Probe.volAOpen) nav.closeWindowContainer(Ids.VOL_A, "a") else nav.openWindowContainer(Ids.VOL_A, "a", null)
            }
            Btn(if (Probe.volBOpen) "关闭 Volume B（蓝）" else "打开 Volume B（蓝）") {
                if (Probe.volBOpen) nav.closeWindowContainer(Ids.VOL_B, "b") else nav.openWindowContainer(Ids.VOL_B, "b", null)
            }
        }
        Readout(Probe.posText)

        Text("测试 2：头部位置（共享空间里预计拿不到；Stage 里应能拿到）", color = Color(0xFF9FC3FF), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("在共享空间启动头部追踪") { Probe.startHmd("共享空间") }
            Btn(if (Probe.stageOpen) "关闭 Stage" else "打开 Stage（Mixed）") {
                scope.launch { if (Probe.stageOpen) StageScene.close() else StageScene.open(nav) }
            }
        }
        Readout(Probe.hmdText)

        Text("测试 3：Stage 里前方桌上的小景——光从你的位置照过去，影子应随你移动；右侧屏幕是绕桌旋转的实时相机画面", color = Color(0xFF9FC3FF), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("太阳：" + listOf("在眼睛", "在胸口", "自动绕圈")[Probe.sunMode] + "（点击切换）") {
                Probe.sunMode = (Probe.sunMode + 1) % 3
                PLog.i("太阳位置改为 ${listOf("在眼睛", "在胸口（眼下 35 cm）", "自动绕圈")[Probe.sunMode]}")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("把相机画面放进 Volume B") { Probe.wantMonitorInB = true }
            Btn(if (Probe.flipLook) "朝向约定：+Z" else "朝向约定：-Z") {
                Probe.flipLook = !Probe.flipLook
                PLog.i("光/相机朝向约定改为 ${if (Probe.flipLook) "+Z" else "-Z"}")
            }
        }
        Readout(Probe.capText)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("清空日志") { PLog.lines.clear() }
            Btn("插入标记") { PLog.i("—————— 标记 ——————") }
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f).background(Color(0xFF0E0F12), RoundedCornerShape(12.dp)).padding(8.dp)) {
            items(PLog.lines) { line ->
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

@Composable
private fun Readout(text: String) {
    Text(
        text,
        color = Color(0xFFF1EADB),
        fontSize = 15.sp,
        modifier = Modifier.fillMaxWidth().background(Color(0xFF23262E), RoundedCornerShape(10.dp)).padding(10.dp),
    )
}

@Composable
private fun Btn(label: String, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }) { Text(label, fontSize = 15.sp) }
}
