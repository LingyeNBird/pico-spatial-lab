package com.pico.spike.windows

import android.content.ClipData
import android.content.ClipDescription
import android.view.View
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.layout.requiredDepth
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils

private const val CUBE_CLIP_PREFIX = "spike-cube:"

/** Preset sizes (dp) used by the "programmatic resize" buttons. */
val RESIZE_PRESETS: List<Pair<Int, Int>> = listOf(1100 to 760, 620 to 480, 820 to 640)

@Composable
fun ProgrammaticResizeButton(label: String) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var idx by remember { mutableIntStateOf(0) }
    Button(
        onClick = {
            val (wDp, hDp) = RESIZE_PRESETS[idx % RESIZE_PRESETS.size]
            idx++
            val wPx = with(density) { wDp.dp.roundToPx() }
            val hPx = with(density) { hDp.dp.roundToPx() }
            val ok =
                try {
                    SpatialContainerUtils.resizeCurrentWindowContainer(context, wPx, hPx)
                } catch (t: Throwable) {
                    Hub.log(label, "resizeCurrentWindowContainer threw $t")
                    false
                }
            Hub.log(label, "PROGRAMMATIC resizeCurrentWindowContainer(${wPx}x${hPx}px = ${wDp}x${hDp}dp) -> $ok")
        }
    ) {
        Text("Resize me (preset ${idx % RESIZE_PRESETS.size + 1})", fontSize = 18.sp)
    }
}

@Composable
fun PaneWindow(label: String, isVolume: Boolean) {
    val nav = LocalSpatialNavigator.current
    ProbedWindow(label) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                "Window $label  (${idOf(label)}${if (isVolume) ", Volume" else ", Planar"})",
                fontSize = 26.sp,
                color = Color.White,
            )
            StatusLine(label)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ProgrammaticResizeButton(label)
                Button(
                    onClick = {
                        Hub.log(label, "closeWindowContainer() on self (button)")
                        nav.closeWindowContainer()
                    }
                ) {
                    Text("Close self", fontSize = 18.sp)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WindowScene(label, isVolume, if (isVolume) 300.dp else 240.dp)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    CubeDragSource(label)
                    CubeDropZone(label)
                }
            }
        }
    }
}

/** SpatialView with a root entity + a fixed coloured marker sphere for this window. */
@Composable
fun WindowScene(label: String, isVolume: Boolean, side: Dp) {
    DisposableEffect(Unit) { onDispose { Hub.onWindowSceneGone(label) } }
    SpatialView(
        modifier =
            Modifier.size(side, side)
                .requiredDepth(if (isVolume) 300.dp else 120.dp)
                .border(1.dp, Color(0x55FFFFFF)),
        initial = { content, _ ->
            val root = Entity().apply { setName("root-$label") }
            val marker = Hub.makeSphere(0.025f, Hub.markerColor(label), "marker-$label")
            root.addChild(marker)
            content.addEntity(root)
            Hub.onWindowSceneReady(label, root, marker)
        },
    )
}

@Composable
fun StatusLine(label: String) {
    val s = Hub.statuses[label]
    val text =
        if (s == null) "(no status yet)"
        else
            "focused=${s.focused} onstage=${s.onstage} sighted=${s.sighted} | " +
                "lc=${s.lifecycle} | evt=${s.lastStateEvent} | ${s.sizeDp} | vp=${s.viewpoint}"
    Text(text, fontSize = 15.sp, color = Color(0xFFDDDDDD))
}

/** Drag token: only shown in the window that currently owns the cube. Uses DRAG_FLAG_GLOBAL. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CubeDragSource(label: String) {
    val home = Hub.cubeHome
    val here = home == label
    Box(
        modifier =
            Modifier.size(220.dp, 90.dp)
                .background(
                    if (here) Color(0xFFE5532A) else Color(0xFF555555),
                    RoundedCornerShape(12.dp),
                )
                .then(
                    if (here)
                        Modifier.dragAndDropSource { _ ->
                            Hub.log(label, "DnD source: drag started (cube token)")
                            DragAndDropTransferData(
                                clipData = ClipData.newPlainText("spike-cube", CUBE_CLIP_PREFIX + label),
                                flags = View.DRAG_FLAG_GLOBAL,
                            )
                        }
                    else Modifier
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (here) "Long-press & drag\ncube token" else "cube is in $home",
            fontSize = 16.sp,
            color = Color.White,
        )
    }
}

/** Drop zone: logs all DnD callbacks; on drop reparents the cube into this window. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CubeDropZone(label: String) {
    var hover by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(false) }
    val target = remember {
        object : DragAndDropTarget {
            override fun onStarted(event: DragAndDropEvent) {
                active = true
                Hub.log(label, "DnD target onStarted")
            }

            override fun onEntered(event: DragAndDropEvent) {
                hover = true
                Hub.log(label, "DnD target onEntered")
            }

            override fun onExited(event: DragAndDropEvent) {
                hover = false
                Hub.log(label, "DnD target onExited")
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                hover = false
                val clip = event.toAndroidDragEvent().clipData
                val txt = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).text?.toString() else null
                Hub.log(label, "DnD target onDrop clip=$txt")
                if (txt != null && txt.startsWith(CUBE_CLIP_PREFIX)) {
                    val from = txt.removePrefix(CUBE_CLIP_PREFIX)
                    if (from == label) Hub.log(label, "dropped onto same window, ignored")
                    else Hub.moveCubeTo(label, "drag&drop from $from")
                    return true
                }
                return false
            }

            override fun onEnded(event: DragAndDropEvent) {
                hover = false
                active = false
                Hub.log(label, "DnD target onEnded")
            }
        }
    }
    Box(
        modifier =
            Modifier.size(220.dp, 90.dp)
                .background(
                    when {
                        hover -> Color(0xFF2E7D32)
                        active -> Color(0xFF6D6A1E)
                        else -> Color(0xFF333333)
                    },
                    RoundedCornerShape(12.dp),
                )
                .dragAndDropTarget(
                    shouldStartDragAndDrop = { ev ->
                        val ok =
                            ev.toAndroidDragEvent()
                                .clipDescription
                                ?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) ?: false
                        Hub.log(label, "DnD shouldStart? $ok")
                        ok
                    },
                    target = target,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Text(if (hover) "Release to drop" else "Drop cube here", fontSize = 16.sp, color = Color.White)
    }
}

@Composable
fun SmallText(t: String, color: Color = Color(0xFFEEEEEE), size: Int = 14) {
    Text(t, fontSize = size.sp, color = color, modifier = Modifier.fillMaxWidth())
}
