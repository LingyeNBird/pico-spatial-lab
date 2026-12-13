package com.pico.probecap

import android.app.Application
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 录屏探针：用 Android MediaProjection 录屏，看录下来的画面里有没有真实房间（透视），还是只有虚拟内容。
 *  - 面板：按钮 + 日志
 *  - 体积窗：几个彩色方块（共享空间里的 3D 内容）
 *  - Mixed Stage（可选）：身边一圈彩色方块（全空间里的 3D 内容）
 * logcat TAG = ProbeCap
 */
class ProbeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

class LaunchActivity : SpatialLaunchActivity()

const val TAG = "ProbeCap"
const val PANEL = "ProbePanel"
const val VOLUME = "ProbeVolume"
const val STAGE = "ProbeStage"

inline fun <T> guard(what: String, f: () -> T): T? =
    try {
        f()
    } catch (t: Throwable) {
        Probe.log("$what 出错：$t")
        null
    }

/** Shared state between panel, activity and service. */
object Probe {
    private val lines = ArrayList<String>()
    private val frameList = ArrayList<Pair<String, String>>()
    var panelText by mutableStateOf("")
        private set
    var stageOpen by mutableStateOf(false)
    @Volatile var resultActivity: CaptureActivity? = null
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun log(s: String) {
        Log.i(TAG, s)
        synchronized(lines) {
            lines.add("${fmt.format(Date())}  $s")
            while (lines.size > 60) lines.removeAt(0)
        }
        refresh()
    }

    fun addFrame(path: String, desc: String) {
        synchronized(frameList) { frameList.add(path to desc) }
        refresh()
    }

    fun frames(): List<Pair<String, String>> = synchronized(frameList) { frameList.toList() }

    fun logText(): String = synchronized(lines) { lines.joinToString("\n") }

    private fun refresh() {
        val t = logText()
        android.os.Handler(android.os.Looper.getMainLooper()).post { panelText = t }
    }

    fun showResults(ctx: Context) {
        val a = resultActivity
        if (a != null) {
            a.render()
            return
        }
        guard("打开结果窗口") {
            ctx.startActivity(Intent(ctx, CaptureActivity::class.java).putExtra(CaptureActivity.MODE, "show").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun requestCapture(ctx: Context, label: String) {
        guard("打开授权窗口") {
            ctx.startActivity(
                Intent(ctx, CaptureActivity::class.java)
                    .putExtra(CaptureActivity.MODE, "request")
                    .putExtra(CaptureService.EXTRA_LABEL, label)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer { PicoTheme { Panel() } }

        WindowContainer(
            id = VOLUME,
            defaultSize = WindowContainerSize(0.4f, 0.4f, 0.4f, LengthUnit.Meters),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
            placement = { containers.firstOrNull { it.id == PANEL }?.let { Placement.right(it) } ?: Placement.none() },
        ) {
            PicoTheme { VolumeContent() }
        }

        Stage(id = STAGE, immersion = Immersion(default = 100, min = 0, max = 100)) { PicoTheme { StageContent() } }
    }

@Composable
private fun Panel() {
    val ctx = LocalContext.current
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()
    Column(modifier = Modifier.fillMaxSize().padding(20.dp).verticalScroll(rememberScrollState())) {
        Text("录屏探针：录下来的是只有虚拟内容，还是带真实房间？", fontSize = 18.sp)
        Text("步骤：① 共享空间截一次 → ② 打开 Mixed Stage → ③ 再截一次。每次会弹系统授权框，点同意；之后 1.5 / 4 / 7 秒各截一帧（这段时间请看着彩色方块），8 秒后结果显示在那个 2D 窗口里。", fontSize = 13.sp)
        Button(onClick = { Probe.requestCapture(ctx, "shared") }) { Text("① 截图：共享空间（面板 + 彩色方块体积窗）", fontSize = 14.sp) }
        Button(onClick = {
            scope.launch {
                if (Probe.stageOpen) guard("closeStage") { closeStage() }
                else guard("openStage(Mixed)") { Probe.log("openStage(Mixed) → ${nav.openStage(STAGE, StageStyle.Mixed)}") }
            }
        }) { Text(if (Probe.stageOpen) "关闭 Mixed Stage" else "② 打开 Mixed Stage（身边一圈彩色方块）", fontSize = 14.sp) }
        Button(onClick = { Probe.requestCapture(ctx, if (Probe.stageOpen) "stage" else "shared2") }) {
            Text("③ 截图：" + if (Probe.stageOpen) "Stage 打开时" else "（Stage 未打开）再截一次", fontSize = 14.sp)
        }
        Button(onClick = { Probe.showResults(ctx) }) { Text("查看已截的图", fontSize = 14.sp) }
        Text("文件保存在 /sdcard/Android/data/com.pico.probecap/files/cap/", fontSize = 12.sp)
        Text(Probe.panelText.ifEmpty { "（日志）" }, fontSize = 12.sp)
    }
}

private fun unlit(r: Float, g: Float, b: Float) = UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(Color4(r, g, b, 1f)) }

private fun cube(name: String, size: Float, pos: Vector3, r: Float, g: Float, b: Float): Entity =
    Entity().apply {
        setName(name)
        components.set(TransformComponent().apply { position = pos })
        components.set(ModelComponent(MeshResource.createBox(Vector3(size, size, size), 0f), unlit(r, g, b)))
    }

private val colors = listOf(
    Triple(0.95f, 0.25f, 0.2f), Triple(0.2f, 0.75f, 0.3f), Triple(0.2f, 0.45f, 0.95f),
    Triple(0.98f, 0.8f, 0.15f), Triple(0.8f, 0.3f, 0.9f), Triple(0.1f, 0.85f, 0.85f),
)

@Composable
private fun VolumeContent() {
    var sub: Cancellable? = null
    DisposableEffect(Unit) { onDispose { guard("unsub") { sub?.cancel() } } }
    SpatialView(modifier = Modifier.fillMaxSize()) { content: SpatialViewContent, _ ->
        guard("体积窗内容") {
            val spin = Entity().apply { setName("spin"); components.set(TransformComponent()) }
            content.addEntity(spin)
            for (i in 0 until 4) {
                val (r, g, b) = colors[i]
                val a = i * Math.PI / 2
                spin.addChild(cube("c$i", 0.07f, Vector3((0.11 * Math.cos(a)).toFloat(), 0f, (0.11 * Math.sin(a)).toFloat()), r, g, b))
            }
            spin.addChild(cube("top", 0.05f, Vector3(0f, 0.11f, 0f), 1f, 1f, 1f))
            var t = 0f
            sub = content.subscribe(SceneEvents.Update::class.java) { ev ->
                t += ev.deltaTime
                guard("spin") { spin.components.get<TransformComponent>()?.eulerAngles = EulerAngles(0f, t * 0.6f, 0f) }
            }
            Probe.log("体积窗内容就绪")
        }
    }
}

@Composable
private fun StageContent() {
    DisposableEffect(Unit) {
        Probe.stageOpen = true
        Probe.log("Stage 已打开")
        onDispose {
            Probe.stageOpen = false
            Probe.log("Stage 已关闭")
        }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content: SpatialViewContent, _ ->
        guard("Stage 内容") {
            val root = Entity().apply { setName("root"); components.set(TransformComponent()) }
            content.addEntity(root)
            // align with the Stage container frame (floor origin, -Z forward), same as huabi / spike-portal
            val p = root.convertPositionFrom(Vector3.ZERO, null)
            val q = root.convertRotationFrom(Quat.identity(), null)
            val anchor = Entity().apply { setName("anchor"); components.set(TransformComponent().apply { position = p; quaternion = q }) }
            root.addChild(anchor)
            // a ring of 8 cubes around the user at 1.3 m, eye-ish height, plus a big one straight ahead
            for (i in 0 until 8) {
                val (r, g, b) = colors[i % colors.size]
                val a = i * Math.PI / 4
                anchor.addChild(cube("ring$i", 0.25f, Vector3((1.3 * Math.sin(a)).toFloat(), 1.2f, (-1.3 * Math.cos(a)).toFloat()), r, g, b))
            }
            anchor.addChild(cube("front", 0.5f, Vector3(0f, 0.6f, -2.0f), 1f, 0.5f, 0.1f))
            Probe.log("Stage 内容就绪：8 个方块围一圈（半径 1.3 m）+ 正前方 2 m 一个大橙块")
        }
    }
}
