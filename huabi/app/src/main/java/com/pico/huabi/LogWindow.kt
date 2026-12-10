package com.pico.huabi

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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text

/** Second planar window: on-screen debug log (same lines as `adb logcat -s Huabi`). */
@Composable
fun LogWindow() {
    DisposableEffect(Unit) {
        UiFlags.logOpen = true
        HLog.i("调试日志窗口已打开")
        onDispose { UiFlags.logOpen = false }
    }
    Column(
        modifier = Modifier.fillMaxSize().background(Color(0xEE151515), RoundedCornerShape(20.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("画壁捉妖 · 调试日志（最新在上）", color = Color.White, fontSize = 18.sp)
        Text(Game.stats, color = Color(0xFF9FC3FF), fontSize = 14.sp)
        Text("阶段 ${Game.phase} · 得分 ${Game.score} · 魂灯 ${Game.lives} · 画内 ${Game.insideUi} · 卷轴 ${Game.rollUi}", color = Color(0xFF9FC3FF), fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { HLog.lines.clear() }) { Text("清空日志", fontSize = 14.sp) }
            Button(onClick = { HLog.i("—————— 标记 ——————") }) { Text("插入标记", fontSize = 14.sp) }
        }
        LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
            items(HLog.lines) { line ->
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
