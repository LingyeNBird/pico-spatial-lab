package com.pico.spike.windows

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import java.util.Locale
import kotlinx.coroutines.delay

private val ALL_PANES = listOf(L_A, L_B, L_C)

@Composable
fun ConsoleWindow() {
    ProbedWindow(L_CONSOLE) {
        Row(modifier = Modifier.fillMaxSize().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(
                modifier = Modifier.fillMaxHeight().weight(0.56f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Spike: windows-as-signals + mic", fontSize = 26.sp, color = Color.White)
                WindowControls()
                StatusTable()
                CoordinatePanel()
                CubeControls()
                MicPanel()
            }
            LogPanel(Modifier.fillMaxHeight().weight(0.44f))
        }
    }
}

@Composable
private fun Section(title: String) {
    Text(title, fontSize = 20.sp, color = Color(0xFFFFC94D))
}

@Composable
private fun BtnRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun SBtn(text: String, onClick: () -> Unit) {
    Button(onClick = onClick) { Text(text, fontSize = 16.sp) }
}

// ------------------------------------------------------------------ 1. window open / close

@Composable
private fun WindowControls() {
    val nav = LocalSpatialNavigator.current
    Section("1. Open / close child windows (SpatialNavigator)")
    fun open(label: String) {
        val id = idOf(label)
        try {
            nav.openWindowContainer(id, label)
            Hub.log(L_CONSOLE, "openWindowContainer(\"$id\", tag=\"$label\") called")
        } catch (t: Throwable) {
            Hub.log(L_CONSOLE, "openWindowContainer($id) threw $t")
        }
    }
    fun close(label: String) {
        val id = idOf(label)
        try {
            nav.closeWindowContainer(id, label)
            Hub.log(L_CONSOLE, "closeWindowContainer(\"$id\", tag=\"$label\") called")
        } catch (t: Throwable) {
            Hub.log(L_CONSOLE, "closeWindowContainer($id) threw $t")
        }
    }
    BtnRow {
        SBtn("Open A") { open(L_A) }
        SBtn("Open B") { open(L_B) }
        SBtn("Open Volume C") { open(L_C) }
        SBtn("Open all") { ALL_PANES.forEach { open(it) } }
    }
    BtnRow {
        SBtn("Close A") { close(L_A) }
        SBtn("Close B") { close(L_B) }
        SBtn("Close C") { close(L_C) }
        SBtn("Close all") { ALL_PANES.forEach { close(it) } }
    }
    BtnRow {
        ProgrammaticResizeButton(L_CONSOLE)
        SBtn("Mark log ----") { Hub.log("USER", "------------ MARK ------------") }
    }
}

// ------------------------------------------------------------------ 2. status table

@Composable
private fun StatusTable() {
    Section("2. Window states (live)")
    val mono = FontFamily.Monospace
    Text(
        "win alive form   lifecycle  focus onstg sight  lastEvent     size(dp)      config      viewpoint",
        fontSize = 13.sp,
        fontFamily = mono,
        color = Color(0xFFAAAAAA),
    )
    listOf(L_CONSOLE, L_A, L_B, L_C).forEach { l ->
        val s = Hub.statuses[l]
        val line =
            if (s == null) "%-3s (never opened)".format(l)
            else
                String.format(
                    Locale.US,
                    "%-3s %-5s %-6s %-10s %-5s %-5s %-5s  %-13s %-13s %-11s %s",
                    l,
                    if (s.alive) "yes" else "no",
                    s.form,
                    s.lifecycle,
                    b(s.focused),
                    b(s.onstage),
                    b(s.sighted),
                    s.lastStateEvent,
                    s.sizeDp,
                    s.configDp,
                    s.viewpoint,
                )
        val color =
            when {
                s == null || !s.alive -> Color(0xFF888888)
                s.onstage == true -> Color(0xFF8CFF8C)
                s.sighted == true -> Color(0xFFFFE08C)
                else -> Color(0xFFFF8C8C)
            }
        Text(line, fontSize = 13.sp, fontFamily = mono, color = color)
    }
    Text(
        "green = onstage (fully visible & unoccluded), yellow = sighted only, red = not sighted",
        fontSize = 12.sp,
        color = Color(0xFFAAAAAA),
    )
}

private fun b(v: Boolean?) = when (v) { true -> "T"; false -> "f"; null -> "?" }

// ------------------------------------------------------------------ 3. cross-window coordinates

private data class Rel(val pos: Vector3, val dist: Float, val yaw: Float, val scale: Float)

private fun rel(a: Entity, b: Entity): Rel {
    val p = a.convertPositionTo(Vector3.ZERO, b)
    val t = a.convertTransformTo(Transform(), b)
    return Rel(p, p.length(), t.rotation.yaw, t.scale.x)
}

@Composable
private fun CoordinatePanel() {
    Section("3. Cross-window relative positions (every 500 ms, Entity.convertPositionTo / convertTransformTo)")
    val lines = remember { mutableStateListOf<String>() }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        val last = HashMap<String, Vector3>()
        val errLogged = HashSet<String>()
        while (true) {
            delay(500)
            tick++
            val out = ArrayList<String>()
            val labels = listOf(L_CONSOLE, L_A, L_B, L_C).filter { Hub.markers.containsKey(it) }
            val pairs = ArrayList<Pair<String, String>>()
            for (i in labels.indices) for (j in i + 1 until labels.size) pairs.add(labels[i] to labels[j])
            for ((a, bb) in pairs) {
                val ea = Hub.markers[a] ?: continue
                val eb = Hub.markers[bb] ?: continue
                val key = "$a->$bb"
                try {
                    val r = rel(ea, eb)
                    out.add(
                        String.format(
                            Locale.US,
                            "%-5s pos=%s |d|=%.3fm yaw=%.1f° s=%.2f",
                            key,
                            r.pos.fmt(),
                            r.dist,
                            r.yaw,
                            r.scale,
                        )
                    )
                    val prev = last[key]
                    if (prev != null && Vector3.distance(prev, r.pos) > 0.02f) {
                        Hub.log("COORD", "$key changed ${prev.fmt()} -> ${r.pos.fmt()}")
                    }
                    last[key] = r.pos
                } catch (t: Throwable) {
                    out.add("$key ERROR $t")
                    if (errLogged.add(key)) Hub.log("COORD", "$key convert failed: $t")
                }
            }
            // cube relative to every marker
            for (l in labels) {
                val m = Hub.markers[l] ?: continue
                try {
                    val r = rel(Hub.cube, m)
                    out.add(String.format(Locale.US, "cube->%-2s pos=%s |d|=%.3fm", l, r.pos.fmt(), r.dist))
                } catch (t: Throwable) {
                    out.add("cube->$l ERROR $t")
                }
            }
            if (out.isEmpty()) out.add("(no live SpatialView yet)")
            lines.clear()
            lines.addAll(out)
        }
    }
    Text(
        "markers: M=console(yellow) A(pink) B(blue) C(green). pos = position of 1st marker in 2nd marker's local space (m). tick=$tick",
        fontSize = 12.sp,
        color = Color(0xFFAAAAAA),
    )
    lines.forEach { Text(it, fontSize = 13.sp, fontFamily = FontFamily.Monospace, color = Color(0xFFCCE6FF)) }
    Box(Modifier.height(1.dp))
    // console also owns a scene so relative-to-console values exist even with one pane open
    WindowScene(L_CONSOLE, isVolume = false, side = 140.dp)
}

// ------------------------------------------------------------------ 4. cube transfer

@Composable
private fun CubeControls() {
    Section("4. Cross-window cube (drag token in panes, or programmatic reparent)")
    Text("cube home = ${Hub.cubeHome}", fontSize = 15.sp, color = Color.White)
    BtnRow {
        SBtn("Cube -> A") { Hub.moveCubeTo(L_A, "button") }
        SBtn("Cube -> B") { Hub.moveCubeTo(L_B, "button") }
        SBtn("Cube -> C") { Hub.moveCubeTo(L_C, "button") }
        SBtn("Cube -> M") { Hub.moveCubeTo(L_CONSOLE, "button") }
        SBtn("Reset cube") { Hub.resetCube() }
    }
    BtnRow {
        CubeDragSource(L_CONSOLE)
        CubeDropZone(L_CONSOLE)
    }
}

// ------------------------------------------------------------------ 5. microphone

@Composable
private fun MicPanel() {
    val context = LocalContext.current
    Section("5. Microphone (AudioRecord) level + clap counter")
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            Hub.log("MIC", "RECORD_AUDIO permission result granted=$granted")
            if (granted) Mic.start(context)
        }
    BtnRow {
        SBtn(if (Mic.running) "Stop mic" else "Start mic") {
            if (Mic.running) Mic.stop()
            else if (Mic.hasPermission(context)) Mic.start(context)
            else {
                Hub.log("MIC", "requesting RECORD_AUDIO")
                try {
                    launcher.launch(Manifest.permission.RECORD_AUDIO)
                } catch (t: Throwable) {
                    Hub.log("MIC", "permission launcher threw $t")
                }
            }
        }
        SBtn("Reset counters") { Mic.resetCounters() }
    }
    // level bar
    Box(
        Modifier.fillMaxWidth().height(28.dp).background(Color(0xFF222222), RoundedCornerShape(6.dp))
    ) {
        Box(
            Modifier.fillMaxWidth(Mic.level01.coerceIn(0.001f, 1f))
                .height(28.dp)
                .background(
                    when {
                        Mic.level01 > 0.8f -> Color(0xFFFF5252)
                        Mic.level01 > 0.5f -> Color(0xFFFFC107)
                        else -> Color(0xFF4CAF50)
                    },
                    RoundedCornerShape(6.dp),
                )
        )
        Box(
            Modifier.fillMaxWidth(Mic.peak01.coerceIn(0.001f, 1f)).height(28.dp)
        ) {
            Box(Modifier.width(3.dp).fillMaxHeight().background(Color.White).align(androidx.compose.ui.Alignment.CenterEnd))
        }
    }
    Text(
        String.format(
            Locale.US,
            "running=%s  level=%.1f dBFS  noise=%.1f  thr=%.1f  frames/s=%d  clientSilenced=%s",
            Mic.running,
            Mic.levelDb,
            Mic.noiseDb,
            Mic.thresholdDb,
            Mic.fps,
            Mic.silenced,
        ),
        fontSize = 14.sp,
        color = Color.White,
    )
    Text(
        String.format(Locale.US, "CLAPS = %d   (last peak %.1f dBFS)   sustained(not counted) = %d", Mic.claps, Mic.lastClapDb, Mic.sustained),
        fontSize = 22.sp,
        color = Color(0xFF8CFF8C),
    )
    Text("permission=${Mic.hasPermission(context)}  ${Mic.info}", fontSize = 12.sp, color = Color(0xFFAAAAAA))
}

// ------------------------------------------------------------------ log

@Composable
private fun LogPanel(modifier: Modifier) {
    Column(modifier = modifier.background(Color(0xCC000000), RoundedCornerShape(10.dp)).padding(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Event log (newest on top, ${Hub.log.size})", fontSize = 18.sp, color = Color.White)
            SBtn("Clear") { Hub.log.clear() }
        }
        val items = Hub.log.asReversed().toList()
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            items(items) { line ->
                val c =
                    when {
                        "STATE_EVENT" in line -> Color(0xFF8CFFFF)
                        "LIFECYCLE" in line -> Color(0xFFFFD08C)
                        "VIEWPOINT" in line -> Color(0xFFD08CFF)
                        "SIZE" in line || "CONFIG" in line || "resize" in line -> Color(0xFF8CFF8C)
                        "DnD" in line || "CUBE" in line -> Color(0xFFFF9C8C)
                        "MIC" in line -> Color(0xFFFFFF8C)
                        else -> Color(0xFFDDDDDD)
                    }
                Text(line, fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = c)
            }
        }
    }
}
