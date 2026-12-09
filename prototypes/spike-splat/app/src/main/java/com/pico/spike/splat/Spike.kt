package com.pico.spike.splat

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.GaussianSplattingComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.OpacityControllerComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.GaussianSplattingResource
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Process-wide state shared by the main window, the Volume and the Stage (same process, so plain
 * Compose snapshot state works across containers).
 */
object Spike {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    const val VOLUME_ID = "SplatVolume"
    const val STAGE_ID = "SplatStage"

    /** Where the 1:1 object sits in Stage space (origin = floor under the HMD when the Stage opened). */
    val STAGE_SPOT = Vector3(0f, 1.3f, -2.0f)
    private const val PUZZLE_DIST = 2.4f // m from the sweet spot to the assembled object
    private const val PUZZLE_SIZE = 1.4f // m, assembled object's largest extent
    private const val HALF_IPD = 0.032f

    enum class Placement(val label: String) { OBJECT("物体模式：包围盒中心放在前方 2 m"), SCENE("场景模式：文件原点 = Stage 原点（脚下）") }

    enum class OpacityTarget(val label: String) { SPLAT("挂在 splat 实体本身"), PARENT("挂在父节点（测试继承）") }

    // ------------------------------------------------------------ observable state
    var method by mutableStateOf(LoadMethod.STORAGE)
    var perfMode by mutableStateOf(true)
    var flipX by mutableStateOf(false)
    var placement by mutableStateOf(Placement.OBJECT)
    var opacityTarget by mutableStateOf(OpacityTarget.SPLAT)
    var opacity by mutableFloatStateOf(1f)
    var fading by mutableStateOf(false)
    var occluders by mutableStateOf(false)
    var autoAssemble by mutableStateOf(false)
    var busy by mutableStateOf(false)

    var volumeOpen by mutableStateOf(false)
    var stageOpen by mutableStateOf(false)
    var volumeSizeM by mutableFloatStateOf(0f)
    var fpsVolume by mutableStateOf("-")
    var fpsStage by mutableStateOf("-")
    var assetText by mutableStateOf("（未加载）")
    var loadText by mutableStateOf("-")
    var boundsText by mutableStateOf("-")
    var countVolume by mutableStateOf("-")
    var countStage by mutableStateOf("-")
    var hmdText by mutableStateOf("（Stage 未打开：HMD 只在 Full Space 可用）")
    var alignText by mutableStateOf("（未建立拼图）")
    var alignAngleText by mutableStateOf("-")
    var stageResText by mutableStateOf("与 Volume 共享同一个 GaussianSplattingResource")
    var files by mutableStateOf<List<SplatFile>>(emptyList())

    // ------------------------------------------------------------ assets
    var current: SplatAsset? = null
        private set
    /** Bounds of [current] measured by getVisualBounds (file units). */
    private var curCenter: Vector3? = null
    private var curMaxDim: Float? = null
    private var stageOwnRes: GaussianSplattingResource? = null

    // ------------------------------------------------------------ entities
    private var volumeRoot: Entity? = null
    private var volHolder: Entity? = null
    private var volSplat: Entity? = null
    private var volOccl: Entity? = null
    private val volumeSubs = ArrayList<Cancellable>()

    private var stageRoot: Entity? = null
    var stageAnchor: Entity? = null
        private set
    private var stHolder: Entity? = null
    private var stFader: Entity? = null
    private var stSplat: Entity? = null
    private var stOccl: Entity? = null
    private val stageSubs = ArrayList<Cancellable>()

    private var lastHmdPos: Vector3? = null
    private var lastHmdRot: Quat? = null

    // ============================================================ loading

    fun loadGenerated(context: Context, kind: String, n: Int, ext: String, sh3: Boolean = false) {
        runLoad("生成 $kind") {
            val (bytes, genMs) = withContext(Dispatchers.Default) {
                SplatLoader.timed {
                    val cloud = if (kind == "checker") SplatFormats.checkerSphere(n) else SplatFormats.galaxy(n)
                    if (ext == "spz") SplatFormats.writeSpz(cloud) else SplatFormats.writePly(cloud, sh3)
                }
            }
            val label = "$kind-${n / 1000}k${if (sh3) "-sh3" else ""}"
            SpikeLog.i("procedural $label.$ext: ${bytes.size / 1024} KB generated in ${genMs.ms()}")
            SplatLoader.loadGenerated(context, label, bytes, ext, method) to genMs
        }
    }

    fun loadFile(f: SplatFile) {
        runLoad("加载 ${f.file.name}") { SplatLoader.loadFile(f.file, method) to 0.0 }
    }

    private fun runLoad(what: String, block: suspend () -> Pair<SplatAsset, Double>) {
        if (busy) return SpikeLog.w("busy, wait for the previous load")
        busy = true
        scope.launch {
            try {
                val (asset, genMs) = block()
                setCurrent(asset)
                loadText =
                    (if (genMs > 0) "生成 ${genMs.ms()} · " else "") +
                        (if (asset.readMs > 0) "读文件 ${asset.readMs.ms()} · " else "") +
                        "${asset.method.name} 创建资源 ${asset.loadMs.ms()}"
                SpikeLog.ok("$what OK: ${asset.label} (${asset.ext}, splats=${asset.countText}) — $loadText")
            } catch (t: Throwable) {
                SpikeLog.e("$what via ${method.name}", t)
            } finally {
                busy = false
            }
        }
    }

    private fun setCurrent(a: SplatAsset) {
        clearPuzzle()
        clearVolumeDisplay()
        clearStageDisplay()
        val old = current
        val oldOwn = stageOwnRes
        stageOwnRes = null
        stageResText = "与 Volume 共享同一个 GaussianSplattingResource"
        current = a
        curCenter = null
        curMaxDim = null
        guard("close old resource") { old?.resource?.close() }
        guard("close old stage resource") { oldOwn?.close() }
        assetText = "${a.label} · ${a.ext.uppercase()} · ${a.method.label} · splats ${a.countText}"
        boundsText = "-"
        if (volumeRoot != null) showInVolume()
        if (stageAnchor != null) showInStage()
        if (volumeRoot == null && stageAnchor == null) SpikeLog.w("已加载但 Volume/Stage 都没打开：打开任一容器即可显示")
    }

    /** E2 cross-container check: give the Stage its own resource instead of sharing the Volume's. */
    fun reloadStageOwn() {
        val a = current ?: return SpikeLog.w("先加载一个资源")
        if (busy) return
        busy = true
        scope.launch {
            try {
                val res: GaussianSplattingResource
                val ms: Double
                val bytes = a.bytes
                if (bytes != null) {
                    val r = withContext(Dispatchers.IO) { SplatLoader.timed { SplatLoader.fromMemory(bytes, a.ext) } }
                    res = r.first; ms = r.second
                } else {
                    val f = a.file ?: throw IllegalStateException("no bytes and no file")
                    val r = SplatLoader.loadFile(f, a.method)
                    res = r.resource; ms = r.loadMs
                }
                stageOwnRes?.let { old -> clearStageDisplay(); guard("close") { old.close() } }
                stageOwnRes = res
                stageResText = "Stage 使用独立资源（重新加载 ${ms.ms()}）"
                SpikeLog.ok("Stage own resource loaded in ${ms.ms()}")
                if (stageAnchor != null) showInStage()
            } catch (t: Throwable) {
                SpikeLog.e("reload stage resource", t)
            } finally {
                busy = false
            }
        }
    }

    // ============================================================ Volume

    fun buildVolume(content: SpatialViewContent, volumeMeters: Float) {
        guard("buildVolume") {
            volumeSizeM = volumeMeters
            val root = group("VolumeRoot")
            content.addEntity(root)
            volumeRoot = root
            val meter = FpsMeter { fpsVolume = it }
            volumeSubs += content.subscribe(SceneEvents.Update::class.java) { meter.frame(it.deltaTime) }
            volumeOpen = true
            SpikeLog.ok("Volume scene ready (≈%.3f m cube)".format(volumeMeters))
            if (current != null) showInVolume() else SpikeLog.i("Volume: 还没有资源，先在主窗口加载一个")
            if (occluders) buildVolumeOccluders()
        }
    }

    fun onVolumeDisposed() {
        volumeSubs.forEach { guard("cancel sub") { it.cancel() } }
        volumeSubs.clear()
        volumeRoot = null
        volHolder = null
        volSplat = null
        volOccl = null
        volumeOpen = false
        fpsVolume = "-"
        countVolume = "-"
        SpikeLog.i("Volume disposed")
    }

    private fun clearVolumeDisplay() {
        guard("clear volume display") { volHolder?.destroy(true) }
        volHolder = null
        volSplat = null
        countVolume = "-"
    }

    private fun showInVolume() {
        val root = volumeRoot ?: return
        val a = current ?: return
        guard("showInVolume") {
            clearVolumeDisplay()
            val holder = group("VolHolder")
            root.addChild(holder)
            val e = SplatLoader.gsEntity("VolSplat", a.resource, perfMode)
            holder.addChild(e)
            volHolder = holder
            volSplat = e
            countVolume = a.countText
            applyOpacity()
            SpikeLog.i("Volume: GaussianSplattingComponent attached (${a.label}); waiting for visual bounds…")
            scope.launch {
                val m = measure(e, "Volume") ?: return@launch
                if (volSplat !== e) return@launch
                val fit = (volumeSizeM * 0.75f) / m.second
                holder.components.get<TransformComponent>()?.apply {
                    scaleVector = Vector3(fit, fit, fit)
                    eulerAngles = flipEuler()
                }
                e.components.get<TransformComponent>()?.position = neg(m.first)
                SpikeLog.ok("Volume: fitted, scale=%.4f (largest extent %.3f → %.3f m)".format(fit, m.second, m.second * fit))
            }
        }
    }

    private fun buildVolumeOccluders() {
        val root = volumeRoot ?: return
        guard("volume occluders") {
            volOccl?.destroy(true)
            volOccl = Occluders.build(Vector3(0f, 0f, 0f), volumeSizeM * 0.75f).also { root.addChild(it) }
        }
    }

    // ============================================================ Stage

    fun buildStage(content: SpatialViewContent) {
        guard("buildStage") {
            val root = group("StageRoot")
            content.addEntity(root)
            stageRoot = root
            // Align an anchor with the Stage container frame (null = own container); HMD poses are in that frame.
            val anchor = Entity().apply {
                setName("StageAnchor")
                components.set(
                    TransformComponent().apply {
                        position = root.convertPositionFrom(Vector3(0f, 0f, 0f), null)
                        quaternion = root.convertRotationFrom(Quat.identity(), null)
                        scaleVector = root.convertScaleFrom(Vector3(1f, 1f, 1f), null)
                    }
                )
            }
            root.addChild(anchor)
            stageAnchor = anchor
            val meter = FpsMeter { fpsStage = it }
            stageSubs += content.subscribe(SceneEvents.Update::class.java) { ev ->
                meter.frame(ev.deltaTime)
                val dt = ev.deltaTime
                // Component writes must happen on the main thread; log once which thread events use.
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) stageTick(dt)
                else {
                    if (!offMainLogged) { offMainLogged = true; SpikeLog.w("SceneEvents.Update arrives off the main thread → posting to main") }
                    mainHandler.post { stageTick(dt) }
                }
            }
            stageOpen = true
            SpikeLog.ok("Stage scene ready")
            if (current != null) showInStage() else SpikeLog.i("Stage: 还没有资源，先在主窗口加载一个")
            if (occluders) buildStageOccluders()
        }
    }

    fun onStageDisposed() {
        stageSubs.forEach { guard("cancel sub") { it.cancel() } }
        stageSubs.clear()
        clearPuzzle()
        stageRoot = null
        stageAnchor = null
        stHolder = null
        stFader = null
        stSplat = null
        stOccl = null
        stageOpen = false
        fpsStage = "-"
        countStage = "-"
        hmdText = "（Stage 已关闭）"
        lastHmdPos = null
        SpikeLog.i("Stage disposed")
    }

    private fun clearStageDisplay() {
        descent = null
        guard("clear stage display") { stHolder?.destroy(true) }
        stHolder = null
        stFader = null
        stSplat = null
        updateStageCount()
    }

    fun showInStage() {
        val anchor = stageAnchor ?: return
        val a = current ?: return
        guard("showInStage") {
            clearStageDisplay()
            val holder = group("StageHolder")
            val fader = group("StageFader")
            val e = SplatLoader.gsEntity("StageSplat", stageOwnRes ?: a.resource, perfMode)
            holder.addChild(fader)
            fader.addChild(e)
            anchor.addChild(holder)
            stHolder = holder
            stFader = fader
            stSplat = e
            holder.components.get<TransformComponent>()?.apply {
                position = if (placement == Placement.OBJECT) STAGE_SPOT else Vector3(0f, 0f, 0f)
                eulerAngles = flipEuler()
            }
            updateStageCount()
            applyOpacity()
            SpikeLog.i("Stage: splat attached 1:1 (${placement.name}, ${if (stageOwnRes != null) "own" else "shared"} resource)")
            scope.launch {
                val m = measure(e, "Stage") ?: return@launch
                if (stSplat !== e) return@launch
                if (placement == Placement.OBJECT) e.components.get<TransformComponent>()?.position = neg(m.first)
                SpikeLog.ok(
                    "Stage 1:1: largest extent %.2f m (file units assumed = meters), center %s"
                        .format(m.second, m.first.fmt())
                )
            }
        }
    }

    private fun buildStageOccluders() {
        val anchor = stageAnchor ?: return
        guard("stage occluders") {
            stOccl?.destroy(true)
            val e = if (placement == Placement.OBJECT) (curMaxDim ?: 1f).coerceIn(0.4f, 2.5f) else 1.5f
            stOccl = Occluders.build(STAGE_SPOT, e).also { anchor.addChild(it) }
        }
    }

    // ------------------------------------------------------------ descent (miniature → 1:1)

    private class Descent(val from: Vector3, val to: Vector3, val s0: Float, var t: Float = 0f)

    private var descent: Descent? = null
    private const val DESCENT_SEC = 3f

    fun startDescent() {
        val holder = stHolder ?: return SpikeLog.w("先打开 Stage 并加载资源")
        val maxDim = curMaxDim ?: return SpikeLog.w("包围盒还没测出来，稍等再试")
        val to = if (placement == Placement.OBJECT) STAGE_SPOT else Vector3(0f, 0f, 0f)
        val s0 = min(1f, 0.35f / maxDim)
        descent = Descent(Vector3(0.15f, 1.05f, -0.7f), to, s0)
        holder.components.get<TransformComponent>()?.apply {
            position = Vector3(0.15f, 1.05f, -0.7f)
            scaleVector = Vector3(s0, s0, s0)
        }
        SpikeLog.ok("降临开始：scale %.3f → 1.0，%.0f s，透明度 0.15 → 1（挂在中间的 fader 节点上）".format(s0, DESCENT_SEC))
    }

    private fun stepDescent(dt: Float) {
        val d = descent ?: return
        val holder = stHolder ?: run { descent = null; return }
        d.t = min(1f, d.t + dt / DESCENT_SEC)
        val k = d.t * d.t * (3f - 2f * d.t)
        // scale interpolated geometrically so growth feels uniform
        val s = d.s0 * Math.pow((1f / d.s0).toDouble(), k.toDouble()).toFloat()
        holder.components.get<TransformComponent>()?.apply {
            position = Vector3(lerp(d.from.x, d.to.x, k), lerp(d.from.y, d.to.y, k), lerp(d.from.z, d.to.z, k))
            scaleVector = Vector3(s, s, s)
        }
        setOpacityOn(stFader, 0.15f + 0.85f * k)
        if (d.t >= 1f) {
            descent = null
            SpikeLog.ok("降临完成：1:1")
        }
    }

    // ============================================================ per-frame Stage tick

    private var uiAcc = 0f
    private var offMainLogged = false
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun stageTick(dt: Float) {
        stepDescent(dt)
        stepPuzzle(dt)
        uiAcc += dt
        if (uiAcc >= 0.1f) {
            uiAcc = 0f
            updateAlignText()
        }
    }

    fun onHmd(pos: Vector3, rot: Quat) {
        lastHmdPos = pos
        lastHmdRot = rot
    }

    // ============================================================ viewpoint puzzle (E1)

    private class Piece(
        val holder: Entity,
        val splat: Entity,
        val sScatter: Float,
        var s: Float,
        /** Mean of the piece's splats, file coordinates. */
        val mean: FloatArray,
        val count: Int,
        val ownRes: GaussianSplattingResource?,
    )

    private class Puzzle(
        val c: FloatArray, // sweet spot (Stage space)
        val p0: FloatArray, // assembled object center (Stage space)
        val sigma: Float, // display scale (file → meters)
        val center: FloatArray, // file-space center
        val flip: Boolean,
        val mode: String,
        val pieces: List<Piece>,
        val markers: Entity,
        var assembled: Boolean = false,
    )

    private var puzzle: Puzzle? = null
    private val SCATTER = floatArrayOf(0.55f, 1.6f, 0.75f, 2.0f, 0.62f, 1.35f, 1.8f, 0.5f, 1.2f, 0.85f, 1.5f, 0.7f)
    private val COPY_SCATTER = floatArrayOf(0.5f, 0.72f, 1.0f, 1.4f, 1.8f, 2.3f)

    private fun sweetSpot(): FloatArray {
        val h = lastHmdPos
        return if (h != null) floatArrayOf(h.x, h.y, h.z) else {
            SpikeLog.w("没有 HMD 数据，视点 C 用默认 (0, 1.6, 0)")
            floatArrayOf(0f, 1.6f, 0f)
        }
    }

    /** Slices the current asset into a GX×GY grid of view cones around the sweet spot. */
    fun buildPuzzleSliced(gx: Int = 4, gy: Int = 3) {
        val a = current ?: return SpikeLog.w("先加载一个资源（推荐 程序生成 星系 / 棋盘球）")
        val anchor = stageAnchor ?: return SpikeLog.w("先打开 Stage")
        if (a.ext != "ply" && a.ext != "spz") return SpikeLog.w("${a.ext} 不能在应用内切块（只支持 PLY / SPZ v2/v3）→ 用『复制多份』")
        if (busy) return
        busy = true
        val c = sweetSpot()
        val p0 = floatArrayOf(c[0], c[1], c[2] - PUZZLE_DIST)
        val flip = flipX
        scope.launch {
            try {
                clearPuzzle()
                val t0 = System.nanoTime()
                val sliced = withContext(Dispatchers.IO) {
                    val bytes = a.bytes ?: a.file?.let { f ->
                        if (f.length() > 200L * 1024 * 1024) throw IllegalStateException("文件 > 200 MB，不切块")
                        f.readBytes()
                    } ?: throw IllegalStateException("no bytes")
                    val sl = SplatFormats.sliceable(bytes, a.ext)
                        ?: throw IllegalStateException("无法解析（PLY 需 binary_little_endian + float；SPZ 需 v2/v3）")
                    slice(sl, c, p0, flip, gx, gy)
                }
                val sliceMs = (System.nanoTime() - t0) / 1e6
                val t1 = System.nanoTime()
                val resources = withContext(Dispatchers.IO) {
                    sliced.cells.map { SplatLoader.fromMemory(it.bytes, a.ext) }
                }
                val loadMs = (System.nanoTime() - t1) / 1e6
                val markers = buildMarkers(c)
                anchor.addChild(markers)
                val pieces = sliced.cells.mapIndexed { i, cell ->
                    val s = SCATTER[i % SCATTER.size]
                    makePiece(anchor, resources[i], true, s, cell.mean, cell.count, "Piece$i")
                }
                puzzle = Puzzle(c, p0, sliced.sigma, sliced.center, flip, "切块 ${gx}×$gy", pieces, markers)
                pieces.forEach { placePiece(puzzle!!, it) }
                updateStageCount()
                applyOpacity()
                SpikeLog.ok(
                    "拼图(切块) ready: ${pieces.size} pieces, %,d splats; slice ${sliceMs.ms()}, ${pieces.size}×loadFromMemory ${loadMs.ms()}; C=%s, σ=%.3f"
                        .format(pieces.sumOf { it.count }, fmt3(c), sliced.sigma)
                )
                SpikeLog.i("站到绿色圆盘上方、眼睛对准原来的高度，面朝 -Z（Stage 打开时的正前方）→ 碎片应拼成完整物体")
            } catch (t: Throwable) {
                SpikeLog.e("build puzzle (slice)", t)
            } finally {
                busy = false
            }
        }
    }

    /** Fallback for formats we cannot slice: K full copies of one shared resource at different s. */
    fun buildPuzzleCopies() {
        val a = current ?: return SpikeLog.w("先加载一个资源")
        val anchor = stageAnchor ?: return SpikeLog.w("先打开 Stage")
        val center = curCenter ?: return SpikeLog.w("包围盒还没测出来（先在 Volume 或 Stage 显示一次）")
        val maxDim = curMaxDim ?: return
        guard("build puzzle (copies)") {
            clearPuzzle()
            val c = sweetSpot()
            val p0 = floatArrayOf(c[0], c[1], c[2] - PUZZLE_DIST)
            val markers = buildMarkers(c)
            anchor.addChild(markers)
            val cf = floatArrayOf(center.x, center.y, center.z)
            val pieces = COPY_SCATTER.mapIndexed { i, s ->
                makePiece(anchor, stageOwnRes ?: a.resource, false, s, cf, a.count ?: 0, "Copy$i")
            }
            puzzle = Puzzle(c, p0, PUZZLE_SIZE / maxDim, cf, flipX, "复制 ${pieces.size} 份", pieces, markers)
            pieces.forEach { placePiece(puzzle!!, it) }
            updateStageCount()
            applyOpacity()
            SpikeLog.ok("拼图(复制) ready: ${pieces.size} copies share ONE resource; C=${fmt3(c)}")
        }
    }

    private fun makePiece(anchor: Entity, res: GaussianSplattingResource, own: Boolean, s: Float, mean: FloatArray, count: Int, name: String): Piece {
        val holder = group(name)
        val e = SplatLoader.gsEntity("${name}Splat", res, perfMode)
        holder.addChild(e)
        anchor.addChild(holder)
        return Piece(holder, e, s, s, mean, count, if (own) res else null)
    }

    /** position = C + s·(P0 − C), scale = σ·s, child offset = −center → projection from C is invariant. */
    private fun placePiece(p: Puzzle, pc: Piece) {
        val s = pc.s
        pc.holder.components.get<TransformComponent>()?.apply {
            position = Vector3(
                p.c[0] + s * (p.p0[0] - p.c[0]),
                p.c[1] + s * (p.p0[1] - p.c[1]),
                p.c[2] + s * (p.p0[2] - p.c[2]),
            )
            scaleVector = Vector3(p.sigma * s, p.sigma * s, p.sigma * s)
            eulerAngles = if (p.flip) EulerAngles(180f, 0f, 0f) else EulerAngles(0f, 0f, 0f)
        }
        pc.splat.components.get<TransformComponent>()?.position = Vector3(-p.center[0], -p.center[1], -p.center[2])
    }

    fun toggleAssemble() {
        val p = puzzle ?: return SpikeLog.w("先建立拼图")
        p.assembled = !p.assembled
        SpikeLog.i(if (p.assembled) "拼合：所有 s → 1（真实摆放）" else "打散：s → 各自的散开系数")
    }

    private fun stepPuzzle(dt: Float) {
        val p = puzzle ?: return
        if (autoAssemble) {
            val h = lastHmdPos
            if (h != null) {
                val err = dist(h, p.c)
                if (!p.assembled && err < 0.05f) { p.assembled = true; SpikeLog.ok("自动拼合：视点误差 %.1f cm < 5 cm".format(err * 100)) }
                else if (p.assembled && err > 0.15f) { p.assembled = false; SpikeLog.i("自动打散：视点误差 %.1f cm > 15 cm".format(err * 100)) }
            }
        }
        val k = min(1f, dt * 2.2f)
        for (pc in p.pieces) {
            val target = if (p.assembled) 1f else pc.sScatter
            if (kotlin.math.abs(pc.s - target) > 1e-4f) {
                pc.s += (target - pc.s) * k
                if (kotlin.math.abs(pc.s - target) < 1e-3f) pc.s = target
                placePiece(p, pc)
            }
        }
    }

    fun clearPuzzle() {
        val p = puzzle ?: return
        puzzle = null
        guard("clear puzzle") {
            p.pieces.forEach { it.holder.destroy(true) }
            p.markers.destroy(true)
            p.pieces.forEach { pc -> pc.ownRes?.let { guard("close piece res") { it.close() } } }
        }
        alignText = "（未建立拼图）"
        alignAngleText = "-"
        updateStageCount()
        SpikeLog.i("puzzle cleared")
    }

    /** Green floor disc under C + a thin pole up to 25 cm below eye height. */
    private fun buildMarkers(c: FloatArray): Entity {
        val g = group("PuzzleMarkers")
        val green = UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(Color4(0.2f, 0.9f, 0.35f, 1f)) }
        g.addChild(
            Entity().apply {
                components.set(TransformComponent().apply { position = Vector3(c[0], 0.005f, c[2]) })
                components.set(ModelComponent(MeshResource.createCylinder(0.01f, 0.2f), green))
            }
        )
        val poleH = max(0.2f, c[1] - 0.25f)
        g.addChild(
            Entity().apply {
                components.set(TransformComponent().apply { position = Vector3(c[0], poleH / 2f, c[2]) })
                components.set(ModelComponent(MeshResource.createCylinder(poleH, 0.008f), green))
            }
        )
        return g
    }

    private fun updateAlignText() {
        val h = lastHmdPos
        val r = lastHmdRot
        if (h != null && r != null) {
            val f = r.rotateVector(Vector3(0f, 0f, -1f))
            val yaw = Math.toDegrees(atan2(-f.x, -f.z).toDouble())
            hmdText = "pos=%s 眼高 %.2f m yaw %.0f°".format(h.fmt(), h.y, yaw)
        }
        val p = puzzle ?: return
        if (h == null || r == null) {
            alignText = "（无 HMD 数据）"
            return
        }
        val dx = h.x - p.c[0]
        val dy = h.y - p.c[1]
        val dz = h.z - p.c[2]
        val err = sqrt(dx * dx + dy * dy + dz * dz)
        alignText = "距视点 C %.1f cm（Δx %+.1f Δy %+.1f Δz %+.1f cm）%s · %s".format(
            err * 100, dx * 100, dy * 100, dz * 100, if (err < 0.03f) "✔ 已到位" else "", p.mode
        )
        val right = r.rotateVector(Vector3(1f, 0f, 0f))
        val head = floatArrayOf(h.x, h.y, h.z)
        val le = floatArrayOf(h.x - right.x * HALF_IPD, h.y - right.y * HALF_IPD, h.z - right.z * HALF_IPD)
        val re = floatArrayOf(h.x + right.x * HALF_IPD, h.y + right.y * HALF_IPD, h.z + right.z * HALF_IPD)
        alignAngleText = "最大错位角：头中心 %.2f° · 左眼 %.2f° · 右眼 %.2f°（0° = 完美拼合；双眼残余来自瞳距）".format(
            maxMisalign(p, head), maxMisalign(p, le), maxMisalign(p, re)
        )
    }

    /** Max angle (deg) between where each piece's mean appears now vs. where it would at s=1, seen from [eye]. */
    private fun maxMisalign(p: Puzzle, eye: FloatArray): Float {
        var worst = 0f
        for (pc in p.pieces) {
            val mx = (pc.mean[0] - p.center[0]) * p.sigma
            var my = (pc.mean[1] - p.center[1]) * p.sigma
            var mz = (pc.mean[2] - p.center[2]) * p.sigma
            if (p.flip) { my = -my; mz = -mz }
            val w1 = floatArrayOf(p.p0[0] + mx, p.p0[1] + my, p.p0[2] + mz)
            val ws = FloatArray(3) { p.c[it] + pc.s * (w1[it] - p.c[it]) }
            val a = FloatArray(3) { ws[it] - eye[it] }
            val b = FloatArray(3) { w1[it] - eye[it] }
            val la = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
            val lb = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
            if (la < 1e-4f || lb < 1e-4f) continue
            val cos = ((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (la * lb)).coerceIn(-1f, 1f)
            worst = max(worst, Math.toDegrees(acos(cos).toDouble()).toFloat())
        }
        return worst
    }

    // ------------------------------------------------------------ slicing (IO thread, pure math)

    private class Cell(val bytes: ByteArray, val mean: FloatArray, val count: Int)

    private class Sliced(val cells: List<Cell>, val sigma: Float, val center: FloatArray)

    private fun slice(sl: SplatFormats.Sliceable, c: FloatArray, p0: FloatArray, flip: Boolean, gx: Int, gy: Int): Sliced {
        val n = sl.count
        val xyz = sl.xyz
        val rb = SplatFormats.robustBounds(xyz)
        val center = floatArrayOf((rb[0] + rb[3]) / 2f, (rb[1] + rb[4]) / 2f, (rb[2] + rb[5]) / 2f)
        val maxDim = max(1e-3f, max(rb[3] - rb[0], max(rb[4] - rb[1], rb[5] - rb[2])))
        val sigma = PUZZLE_SIZE / maxDim
        val az = FloatArray(n)
        val el = FloatArray(n)
        for (i in 0 until n) {
            var x = (xyz[i * 3] - center[0]) * sigma
            var y = (xyz[i * 3 + 1] - center[1]) * sigma
            var z = (xyz[i * 3 + 2] - center[2]) * sigma
            if (flip) { y = -y; z = -z }
            val dx = p0[0] + x - c[0]
            val dy = p0[1] + y - c[1]
            val dz = p0[2] + z - c[2]
            az[i] = atan2(dx, -dz)
            el[i] = atan2(dy, sqrt(dx * dx + dz * dz))
        }
        fun range(v: FloatArray): Pair<Float, Float> {
            val s = v.copyOf().also { it.sort() }
            return s[(s.size * 0.02f).toInt().coerceIn(0, s.size - 1)] to s[(s.size * 0.98f).toInt().coerceIn(0, s.size - 1)]
        }
        val (a0, a1) = range(az)
        val (e0, e1) = range(el)
        val buckets = Array(gx * gy) { ArrayList<Int>() }
        for (i in 0 until n) {
            val cx = (((az[i] - a0) / max(1e-6f, a1 - a0)) * gx).toInt().coerceIn(0, gx - 1)
            val cy = (((el[i] - e0) / max(1e-6f, e1 - e0)) * gy).toInt().coerceIn(0, gy - 1)
            buckets[cy * gx + cx].add(i)
        }
        val cells = buckets.filter { it.isNotEmpty() }.map { b ->
            val idx = b.toIntArray()
            val mean = FloatArray(3)
            for (i in idx) for (k in 0..2) mean[k] += xyz[i * 3 + k]
            for (k in 0..2) mean[k] /= idx.size
            Cell(sl.build(idx), mean, idx.size)
        }
        return Sliced(cells, sigma, center)
    }

    // ============================================================ occlusion / opacity (E4)

    fun toggleOccluders() {
        occluders = !occluders
        if (occluders) {
            buildVolumeOccluders()
            buildStageOccluders()
            SpikeLog.ok("遮挡测试物体 ON：灰色长条斜穿 splat、橙色方块半嵌入、青色半透明板在前、红色小球在后")
        } else {
            guard("remove occluders") {
                volOccl?.destroy(true)
                stOccl?.destroy(true)
            }
            volOccl = null
            stOccl = null
            SpikeLog.i("遮挡测试物体 OFF")
        }
    }

    fun setOpacityAll(v: Float) {
        fading = false
        opacity = v
        applyOpacity()
        SpikeLog.i("opacity = %.2f (${opacityTarget.name})".format(v))
    }

    fun toggleFade() {
        fading = !fading
        if (!fading) return
        SpikeLog.i("渐变循环：opacity 1 → 0 → 1，每 3 s 一个来回")
        scope.launch {
            var t = 0f
            var last = System.nanoTime()
            while (fading) {
                delay(16)
                val now = System.nanoTime()
                t += (now - last) / 1e9f
                last = now
                val ph = (t % 3f) / 3f
                opacity = if (ph < 0.5f) 1f - ph * 2f else (ph - 0.5f) * 2f
                applyOpacity()
            }
        }
    }

    fun cycleOpacityTarget() {
        // reset both levels to 1 before switching
        val old = opacity
        opacity = 1f
        applyOpacity()
        opacityTarget = if (opacityTarget == OpacityTarget.SPLAT) OpacityTarget.PARENT else OpacityTarget.SPLAT
        opacity = old
        applyOpacity()
        SpikeLog.i("OpacityControllerComponent → ${opacityTarget.label}")
    }

    private fun applyOpacity() {
        val onSplat = opacityTarget == OpacityTarget.SPLAT
        val pairs = buildList {
            add(volHolder to volSplat)
            add(stHolder to stSplat)
            puzzle?.pieces?.forEach { add(it.holder to it.splat) }
        }
        for ((parent, splat) in pairs) {
            setOpacityOn(if (onSplat) splat else parent, opacity)
            setOpacityOn(if (onSplat) parent else splat, 1f)
        }
    }

    private fun setOpacityOn(e: Entity?, v: Float) {
        if (e == null) return
        guard("set opacity") {
            val c = e.components.get<OpacityControllerComponent>()
            if (c != null) c.opacity = v else if (v < 0.999f) e.components.set(OpacityControllerComponent(v))
        }
    }

    // ============================================================ toggles

    fun togglePerfMode() {
        perfMode = !perfMode
        val all = buildList {
            add(volSplat); add(stSplat)
            puzzle?.pieces?.forEach { add(it.splat) }
        }.filterNotNull()
        all.forEach { e -> guard("perf mode") { e.components.get<GaussianSplattingComponent>()?.enablePerformanceMode = perfMode } }
        SpikeLog.i("enablePerformanceMode = $perfMode (${all.size} entities)")
    }

    fun toggleFlip() {
        flipX = !flipX
        guard("flip") {
            volHolder?.components?.get<TransformComponent>()?.eulerAngles = flipEuler()
            stHolder?.components?.get<TransformComponent>()?.eulerAngles = flipEuler()
        }
        SpikeLog.i("绕 X 轴翻转 180° = $flipX（拼图需重建才生效）")
    }

    fun togglePlacement() {
        placement = if (placement == Placement.OBJECT) Placement.SCENE else Placement.OBJECT
        SpikeLog.i("Stage 摆放 → ${placement.label}")
        if (stageAnchor != null && current != null) showInStage()
        if (occluders) buildStageOccluders()
    }

    // ============================================================ helpers

    private fun updateStageCount() {
        val a = current
        val disp = if (stSplat != null) a?.count ?: 0 else 0
        val pz = puzzle?.pieces?.sumOf { it.count } ?: 0
        countStage = if (stSplat == null && puzzle == null) "-" else
            "%,d（展示 %,d + 拼图 %,d，%d 个 GS 实体）".format(disp + pz, disp, pz, (if (stSplat != null) 1 else 0) + (puzzle?.pieces?.size ?: 0))
    }

    /** Waits for getVisualBounds on a GS entity; returns (center, largest extent) in file units. */
    private suspend fun measure(e: Entity, where: String): Pair<Vector3, Float>? {
        val t0 = System.nanoTime()
        repeat(180) {
            delay(16)
            if (!(guard("valid") { e.valid } ?: false)) return null
            val b = guard("getVisualBounds") { e.getVisualBounds(relativeTo = e, recursive = true) }
            if (b != null) {
                val s = b.size
                val ok = listOf(s.x, s.y, s.z, b.center.x).all { it.isFinite() } && max(s.x, max(s.y, s.z)) > 1e-5f
                if (ok) {
                    val ms = (System.nanoTime() - t0) / 1e6
                    val maxDim = max(s.x, max(s.y, s.z))
                    curCenter = b.center
                    curMaxDim = maxDim
                    boundsText = "size %s center %s（getVisualBounds，%s 后可用）".format(s.fmt(), b.center.fmt(), ms.ms())
                    SpikeLog.ok("$where getVisualBounds OK after ${ms.ms()}: size=${s.fmt()} center=${b.center.fmt()}")
                    return b.center to maxDim
                }
            }
        }
        // Fallback: robust bounds from the raw bytes, when we have them.
        val a = current
        val bytes = a?.bytes
        val fb = if (bytes != null) withContext(Dispatchers.IO) {
            SplatFormats.sliceable(bytes, a.ext)?.let { SplatFormats.robustBounds(it.xyz) }
        } else null
        if (fb != null) {
            val c = Vector3((fb[0] + fb[3]) / 2f, (fb[1] + fb[4]) / 2f, (fb[2] + fb[5]) / 2f)
            val m = max(fb[3] - fb[0], max(fb[4] - fb[1], fb[5] - fb[2]))
            curCenter = c
            curMaxDim = m
            boundsText = "getVisualBounds 超时 → 用文件数据 2–98% 分位包围盒：最大边 %.3f".format(m)
            SpikeLog.w("$where getVisualBounds unavailable after ~3 s → robust bounds from bytes (max %.3f)".format(m))
            return c to m
        }
        curCenter = Vector3(0f, 0f, 0f)
        curMaxDim = 1f
        boundsText = "getVisualBounds 超时，假设中心 0、尺寸 1"
        SpikeLog.w("$where getVisualBounds unavailable after ~3 s → assume center 0, size 1 m")
        return curCenter!! to 1f
    }

    private fun flipEuler() = if (flipX) EulerAngles(180f, 0f, 0f) else EulerAngles(0f, 0f, 0f)

    private fun neg(v: Vector3) = Vector3(-v.x, -v.y, -v.z)

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    private fun dist(h: Vector3, c: FloatArray): Float {
        val dx = h.x - c[0]; val dy = h.y - c[1]; val dz = h.z - c[2]
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    private fun fmt3(c: FloatArray) = "(%.2f, %.2f, %.2f)".format(c[0], c[1], c[2])

    fun group(name: String) = Entity().apply {
        setName(name)
        components.set(TransformComponent())
    }
}

/** Mesh props for the occlusion / blending test, built around [center] at size [e] (m). */
object Occluders {
    private fun mat(r: Float, g: Float, b: Float, a: Float = 1f) =
        UnlitMaterial.create(if (a < 1f) BlendingMode.TRANSPARENT else BlendingMode.OPAQUE).apply {
            setBaseColor(Color4(r, g, b, 1f))
            if (a < 1f) setOpacity(a)
        }

    private fun part(parent: Entity, mesh: MeshResource, m: UnlitMaterial, pos: Vector3, euler: EulerAngles = EulerAngles(0f, 0f, 0f)) {
        parent.addChild(
            Entity().apply {
                components.set(TransformComponent().apply { position = pos; eulerAngles = euler })
                components.set(ModelComponent(mesh, m))
            }
        )
    }

    fun build(center: Vector3, e: Float): Entity {
        val g = Spike.group("Occluders")
        g.components.get<TransformComponent>()?.position = center
        // 1. long opaque bar crossing the splat plane at 35° (one end in front, one behind)
        part(g, MeshResource.createBox(Vector3(1.1f * e, 0.035f * e, 0.035f * e), 0f), mat(0.8f, 0.8f, 0.8f),
            Vector3(0f, -0.05f * e, 0f), EulerAngles(0f, 35f, 0f))
        // 2. opaque orange cube half-embedded
        part(g, MeshResource.createBox(Vector3(0.18f * e, 0.18f * e, 0.18f * e), 0f), mat(1f, 0.55f, 0.1f),
            Vector3(0.28f * e, -0.2f * e, 0f))
        // 3. transparent cyan panel in front (alpha 0.5)
        part(g, MeshResource.createPlane(0.45f * e, 0.3f * e, 0f), mat(0.2f, 0.9f, 1f, 0.5f),
            Vector3(-0.2f * e, 0.18f * e, 0.15f * e))
        // 4. small opaque red sphere behind
        part(g, MeshResource.createSphere(0.07f * e), mat(1f, 0.15f, 0.15f),
            Vector3(-0.3f * e, -0.2f * e, -0.2f * e))
        return g
    }
}
