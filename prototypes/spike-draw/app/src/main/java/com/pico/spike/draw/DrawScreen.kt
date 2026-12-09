package com.pico.spike.draw

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.foundation.gesture.detectSpatialDragGesture
import com.pico.spatial.ui.foundation.layout.requiredDepth
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import kotlinx.coroutines.delay

private val DRAW_DEPTH = 400.dp

@Composable
fun DrawScreen() {
    val scope = rememberCoroutineScope()
    val controller = remember { DrawController(scope) }
    val context = LocalContext.current
    val density = LocalDensity.current
    controller.density = density
    controller.converter = LocalPhysicalLengthConverter.current
    controller.viewDepthPx = with(density) { DRAW_DEPTH.toPx() }

    DisposableEffect(Unit) {
        registerSystem<FrameStats.CounterSystem>()
        FrameStats.startUi()
        controller.log("App 启动. 在左侧区域捏合(或手柄扳机)拖拽书写, 松手结束一笔")
        onDispose {
            FrameStats.stopUi()
            unregisterSystem<FrameStats.CounterSystem>()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            controller.tickSecond()
        }
    }

    Row(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        // ---------------------------------------------------------------- drawing area
        Box(
            modifier =
                Modifier.weight(1f)
                    .fillMaxHeight()
                    .background(Color(0x33FFFFFF), RoundedCornerShape(24.dp))
        ) {
            SpatialView(
                modifier =
                    Modifier.fillMaxSize()
                        .requiredDepth(DRAW_DEPTH)
                        .onSizeChanged { controller.viewSize = it }
                        .pointerInput(Unit) {
                            detectSpatialDragGesture(
                                context = context,
                                onDragStart = { location, value -> controller.onDragStart(location, value) },
                                onDragEnd = { value -> controller.onDragEnd(value) },
                                onDragCancel = { value -> controller.onDragCancel(value) },
                                onDrag = { value -> controller.onDrag(value) },
                            )
                        },
                initial = { content, _ -> controller.attach(content) },
            )
            Text(
                text = "书写区域: 捏合/扳机按住拖动 = 一笔, 松开 = 结束",
                modifier = Modifier.align(Alignment.TopCenter).padding(12.dp),
                fontSize = 18.sp,
                color = Color.White,
            )
        }

        Spacer(Modifier.width(16.dp))

        // ---------------------------------------------------------------- log panel
        Column(
            modifier =
                Modifier.width(620.dp)
                    .fillMaxHeight()
                    .background(Color(0xE0101418), RoundedCornerShape(24.dp))
                    .padding(16.dp)
        ) {
            Text(controller.statusLine, fontSize = 15.sp, color = Color(0xFF7CFC9A), fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Text(
                "渲染=${controller.mode.label} | 轨迹源=${controller.source.label}",
                fontSize = 15.sp,
                color = Color(0xFFB0C4DE),
            )
            Spacer(Modifier.height(6.dp))
            Text(controller.currentLine, fontSize = 15.sp, color = Color.White, fontFamily = FontFamily.Monospace)
            Spacer(Modifier.height(6.dp))
            Text(controller.resultLine, fontSize = 22.sp, color = Color(0xFFFFD54F), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { controller.clear() }) { Text("清空") }
                Button(onClick = { controller.undo() }) { Text("撤销") }
                Button(onClick = { controller.toggleMode() }) { Text("切换渲染") }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { controller.toggleSource() }) { Text("切换轨迹源") }
                Button(onClick = { controller.stress(10) }) { Text("压测 +10笔") }
            }
            Spacer(Modifier.height(10.dp))
            LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                items(controller.logs) { line ->
                    Text(
                        line,
                        fontSize = 13.sp,
                        color = Color(0xFFE0E0E0),
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
            }
        }
    }
}
