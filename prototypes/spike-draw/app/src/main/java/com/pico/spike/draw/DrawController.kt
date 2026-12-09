package com.pico.spike.draw

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.ViewCoordinateSpace
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.gesture.SpatialDragValue
import com.pico.spatial.ui.geometry.Offset3D
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.PhysicalLengthConverter
import com.pico.spike.draw.recognizer.StrokeRecognizer
import com.pico.spike.draw.recognizer.StrokeRecognizer.P3
import com.pico.spike.draw.recognizer.StrokeRecognizer.Shape
import com.pico.spike.draw.recognizer.SyntheticStrokes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** All methods are called on the main thread (gesture callbacks, button clicks, SpatialView). */
class DrawController(private val scope: CoroutineScope) {

    enum class Source(val label: String) {
        ACCUM("起点+累计dragAmount"),
        DEVICE("inputDevicePose.rawPosition"),
    }

    class StrokeRecord(
        val id: Int,
        val visual: StrokeRenderer.Visual,
        val startMs: Long,
        val kind: String,
    ) {
        var endMs = 0L
        var events = 0
        var result: StrokeRecognizer.Result? = null
    }

    // ---- observable UI state
    val logs = mutableStateListOf<String>()
    var mode by mutableStateOf(StrokeRenderer.Mode.TUBE)
    var source by mutableStateOf(Source.ACCUM)
    var uiFps by mutableIntStateOf(0)
    var ecsFps by mutableIntStateOf(0)
    var statusLine by mutableStateOf("等待 SpatialView 初始化…")
    var currentLine by mutableStateOf("当前笔: -")
    var resultLine by mutableStateOf("识别结果: -")

    // ---- scene
    private var content: SpatialViewContent? = null
    private val root = Entity().apply { setName("strokes-root") }
    private val renderer = StrokeRenderer(root)
    private val strokes = ArrayList<StrokeRecord>()
    private var current: StrokeRecord? = null
    private var nextId = 1

    // ---- gesture accumulation (view px)
    private var pxPos = Offset3D(0f, 0f, 0f)
    private var lastAccepted: Vector3? = null
    private var convertFailures = 0
    private var dragEventsTotal = 0

    // ---- set by the composable
    var density: Density? = null
    var converter: PhysicalLengthConverter? = null
    var viewSize = IntSize(0, 0)
    var viewDepthPx = 0f

    private val palette =
        listOf(
            Color4(0.20f, 0.60f, 1.00f, 1f),
            Color4(1.00f, 0.55f, 0.15f, 1f),
            Color4(0.85f, 0.30f, 0.95f, 1f),
            Color4(0.95f, 0.85f, 0.20f, 1f),
            Color4(0.30f, 0.90f, 0.90f, 1f),
        )
    private val okColor = Color4(0.15f, 0.95f, 0.35f, 1f)
    private val failColor = Color4(0.55f, 0.45f, 0.45f, 1f)

    fun attach(c: SpatialViewContent) {
        content = c
        c.addEntity(root)
        log("SpatialView 已初始化, root 实体已添加")
        refreshStatus()
    }

    // ------------------------------------------------------------------ gestures

    fun onDragStart(location: Offset3D, v: SpatialDragValue) {
        current?.let { finishStroke(it, cancelled = true, why = "新拖拽开始时上一笔未结束") }
        pxPos = location
        lastAccepted = null
        val visual = renderer.Visual(mode, palette[(nextId - 1) % palette.size])
        val rec = StrokeRecord(nextId++, visual, SystemClock.uptimeMillis(), v.interactionKind.toString())
        current = rec
        log(
            "▶ 第${rec.id}笔开始 kind=${v.interactionKind} 起点px=${fmt(location)} " +
                "devicePos=${fmt(v.inputDevicePose.rawPosition)} target=${v.targetEntity != null}"
        )
        addPoint(rec, v)
    }

    fun onDrag(v: SpatialDragValue) {
        val rec = current ?: return
        rec.events++
        dragEventsTotal++
        pxPos = pxPos + v.dragAmount
        addPoint(rec, v)
        if (rec.events % 30 == 1) {
            Log.d(TAG, "drag#${rec.events} delta=${fmt(v.dragAmount)} pos=${fmt(pxPos)} dev=${fmt(v.inputDevicePose.rawPosition)}")
        }
    }

    fun onDragEnd(v: SpatialDragValue) {
        val rec = current ?: return
        finishStroke(rec, cancelled = false, why = "松手")
    }

    fun onDragCancel(v: SpatialDragValue) {
        val rec = current ?: return
        finishStroke(rec, cancelled = true, why = "onDragCancel")
    }

    private fun addPoint(rec: StrokeRecord, v: SpatialDragValue) {
        val p =
            when (source) {
                Source.ACCUM -> toScene(pxPos, ViewCoordinateSpace.Local)
                Source.DEVICE -> toScene(v.inputDevicePose.rawPosition, ViewCoordinateSpace.Global)
            }
        val last = lastAccepted
        // 1.5 mm de-duplication keeps point counts bounded when the hand is still
        if (last != null && StrokeRenderer.distance(last, p) < 0.0015f) return
        lastAccepted = p
        rec.visual.add(p)
        currentLine = "当前笔 #${rec.id}: 点=${rec.visual.points.size} 事件=${rec.events} 末点=${fmtM(p)}"
    }

    /** View px -> SpatialView local metres. Falls back to manual conversion if the SDK call throws. */
    private fun toScene(px: Offset3D, space: ViewCoordinateSpace): Vector3 {
        val c = content
        if (c != null) {
            try {
                return c.convertPosition(Vector3(px.x, px.y, px.z), space, c.localSpatialCoordinateSpace)
            } catch (t: Throwable) {
                if (convertFailures++ < 3) log("⚠ convertPosition 失败, 改用手动换算: ${t.javaClass.simpleName} ${t.message}")
            }
        }
        val m = { v: Float -> pxToM(v) }
        return Vector3(m(px.x - viewSize.width / 2f), m(viewSize.height / 2f - px.y), m(px.z - viewDepthPx / 2f))
    }

    private fun pxToM(px: Float): Float {
        val d = density ?: return px / 1000f
        val conv = converter ?: return px / 1000f
        return with(d) { conv.dpToLength(px.toDp(), LengthUnit.Meters) }
    }

    private fun finishStroke(rec: StrokeRecord, cancelled: Boolean, why: String) {
        current = null
        rec.endMs = SystemClock.uptimeMillis()
        rec.visual.finish()
        strokes.add(rec)
        val pts = rec.visual.points
        log("■ 第${rec.id}笔结束($why${if (cancelled) ", cancel" else ""}) " + describe(rec))
        if (pts.size < 2) {
            resultLine = "识别结果: 第${rec.id}笔点数不足"
            refreshStatus()
            return
        }
        val t0 = SystemClock.elapsedRealtimeNanos()
        val r = StrokeRecognizer.recognize(pts.map { P3(it.x, it.y, it.z) })
        val us = (SystemClock.elapsedRealtimeNanos() - t0) / 1000
        rec.result = r
        val pStr = r.pDistances.entries.joinToString(" ") { "${it.key.label}=%.1f".format(it.value) }
        if (r.ok) {
            resultLine = "识别结果: 第${rec.id}笔 = 【${r.shape!!.label}】 置信%.2f".format(r.confidence)
            log("✔ 识别=${r.shape.label} 置信=%.2f 用时=${us}µs 依据: ${r.reason} | \$P: $pStr".format(r.confidence))
            celebrate(rec, r.shape)
        } else {
            resultLine = "识别结果: 第${rec.id}笔 未识别 (${r.reason})"
            log("✘ 未识别 用时=${us}µs 原因: ${r.reason} | \$P: $pStr")
            rec.visual.setColor(failColor)
        }
        r.features?.let {
            log(
                "   特征: 直度=%.2f 闭合间隙=%.2f 拐角=%d 弦角=%.0f° bbox=%.1f×%.1fcm 深度跨度=%.1fcm"
                    .format(it.straightness, it.closureGap, it.corners, it.chordAngleDeg, it.bboxW * 100, it.bboxH * 100, it.depthRange * 100)
            )
        }
        refreshStatus()
    }

    private fun describe(rec: StrokeRecord): String {
        val pts = rec.visual.points
        if (pts.isEmpty()) return "点=0"
        var len = 0f
        for (i in 1 until pts.size) len += StrokeRenderer.distance(pts[i - 1], pts[i])
        val a = pts.first()
        val b = pts.last()
        val dx = b.x - a.x
        val dy = b.y - a.y
        val dz = b.z - a.z
        val chord = sqrt(dx * dx + dy * dy + dz * dz)
        val dir = if (chord < 1e-6f) Vector3(0f, 0f, 0f) else Vector3(dx / chord, dy / chord, dz / chord)
        return "点=${pts.size} 事件=${rec.events} 长=%.1fcm 起=${fmtM(a)} 止=${fmtM(b)} 方向=${arrow(dx, dy, dz)} (%.2f,%.2f,%.2f) 时长=%.2fs 实体=${rec.visual.entityCount} [${rec.visual.mode.label}]"
            .format(len * 100, dir.x, dir.y, dir.z, (rec.endMs - rec.startMs) / 1000f)
    }

    private fun arrow(dx: Float, dy: Float, dz: Float): String {
        val xy = sqrt(dx * dx + dy * dy)
        val deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble()))
        val arrows = listOf("→右", "↗右上", "↑上", "↖左上", "←左", "↙左下", "↓下", "↘右下")
        val idx = (((deg + 360 + 22.5) % 360) / 45).toInt() % 8
        val planar = if (xy < 0.005f) "原地" else arrows[idx]
        val depth =
            when {
                abs(dz) < 0.01f || abs(dz) < xy * 0.5f -> ""
                dz > 0 -> "+朝向用户"
                else -> "+远离用户"
            }
        return planar + depth
    }

    // ------------------------------------------------------------------ feedback

    private fun celebrate(rec: StrokeRecord, shape: Shape) {
        val visual = rec.visual
        visual.setColor(okColor)
        val pts = visual.points
        val center =
            Vector3(pts.sumOf { it.x.toDouble() }.toFloat() / pts.size, pts.sumOf { it.y.toDouble() }.toFloat() / pts.size, pts.sumOf { it.z.toDouble() }.toFloat() / pts.size)
        val burst = renderer.spawnBurst(center, okColor)
        scope.launch {
            val start = SystemClock.uptimeMillis()
            val dur = 700f
            while (true) {
                val t = (SystemClock.uptimeMillis() - start) / dur
                if (t >= 1f) break
                if (!strokes.contains(rec)) break // cleared meanwhile
                // damped bounce: three hops, 3 cm high
                visual.setOffset(0.03f * abs(sin(t * 3 * PI.toFloat())) * (1f - t))
                val r = 0.07f * t
                for ((e, dir) in burst) {
                    e.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(center.x + dir.x * r, center.y + dir.y * r, center.z + dir.z * r))
                        ?.setScaleVector(Vector3(1f - t * 0.8f))
                }
                delay(16)
            }
            if (strokes.contains(rec)) visual.setOffset(0f)
            for ((e, _) in burst) destroyEntity(e)
        }
    }

    private fun destroyEntity(e: ModelEntity) {
        e.removeFromParent()
        e.destroy(true)
    }

    // ------------------------------------------------------------------ buttons

    fun clear() {
        current?.let { it.visual.destroy() }
        current = null
        val n = strokes.size
        strokes.forEach { it.visual.destroy() }
        strokes.clear()
        resultLine = "识别结果: -"
        currentLine = "当前笔: -"
        log("🧹 清空 $n 笔")
        refreshStatus()
    }

    fun undo() {
        val last = strokes.removeLastOrNull() ?: return
        last.visual.destroy()
        log("↶ 撤销第${last.id}笔")
        refreshStatus()
    }

    fun toggleMode() {
        mode = if (mode == StrokeRenderer.Mode.TUBE) StrokeRenderer.Mode.BEADS else StrokeRenderer.Mode.TUBE
        log("渲染模式 -> ${mode.label} (对之后的新笔画生效)")
    }

    fun toggleSource() {
        source = if (source == Source.ACCUM) Source.DEVICE else Source.ACCUM
        log("轨迹来源 -> ${source.label} (对之后的新笔画生效)")
    }

    /** Adds [n] synthetic strokes (same generator as the unit tests) to load the renderer. */
    fun stress(n: Int) {
        val rnd = Random(SystemClock.uptimeMillis())
        val t0 = SystemClock.elapsedRealtime()
        var ok = 0
        repeat(n) {
            val shape = Shape.values()[rnd.nextInt(Shape.values().size)]
            val c = P3(rnd.nextFloat() * 0.4f - 0.2f, rnd.nextFloat() * 0.24f - 0.12f, rnd.nextFloat() * 0.16f - 0.08f)
            val pts = SyntheticStrokes.stroke(shape, center = c, halfSize = 0.04f + rnd.nextFloat() * 0.03f, rotationDeg = rnd.nextFloat() * 20 - 10, random = rnd)
            val visual = renderer.Visual(mode, palette[(nextId - 1) % palette.size])
            val rec = StrokeRecord(nextId++, visual, SystemClock.uptimeMillis(), "synthetic")
            pts.forEach { visual.add(Vector3(it.x, it.y, it.z)) }
            visual.finish()
            rec.endMs = rec.startMs
            strokes.add(rec)
            val r = StrokeRecognizer.recognize(pts)
            rec.result = r
            if (r.shape == shape) ok++
        }
        log("压测: 添加 $n 笔合成笔画(${mode.label}) 用时 ${SystemClock.elapsedRealtime() - t0}ms, 合成识别正确 $ok/$n")
        refreshStatus()
    }

    // ------------------------------------------------------------------ status

    /** Called once per second by the UI. */
    fun tickSecond() {
        uiFps = FrameStats.uiTicks.getAndSet(0)
        ecsFps = FrameStats.ecsTicks.getAndSet(0)
        refreshStatus()
    }

    private fun refreshStatus() {
        val points = strokes.sumOf { it.visual.points.size } + (current?.visual?.points?.size ?: 0)
        val entities = strokes.sumOf { it.visual.entityCount } + (current?.visual?.entityCount ?: 0)
        val ok = strokes.count { it.result?.ok == true }
        statusLine =
            "FPS ui=$uiFps ecs=$ecsFps (ecs dt raw=%.4f) | 笔画=${strokes.size} (识别成功 $ok) 点=$points 实体≈$entities | 拖拽事件累计=$dragEventsTotal"
                .format(FrameStats.lastEcsDeltaRaw)
    }

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(msg: String) {
        Log.i(TAG, msg)
        logs.add(0, "${timeFmt.format(Date())} $msg")
        while (logs.size > 300) logs.removeAt(logs.size - 1)
    }

    companion object {
        const val TAG = "SpikeDraw"

        fun fmt(o: Offset3D) = "(%.0f,%.0f,%.0f)".format(o.x, o.y, o.z)

        fun fmtM(v: Vector3) = "(%.1f,%.1f,%.1f)cm".format(v.x * 100, v.y * 100, v.z * 100)
    }
}
