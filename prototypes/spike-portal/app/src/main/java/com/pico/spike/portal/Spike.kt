package com.pico.spike.portal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.event.CollisionEvents
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * One SpatialView container (Volume or Stage). Holds a root entity, the currently shown test scene,
 * per-frame tickers (driven by SceneEvents.Update) and collision listeners.
 */
class Host(val name: String, val content: SpatialViewContent, val root: Entity, val unitM: Float) {
    private val tickers = ArrayList<Pair<String, (Float) -> Unit>>()
    private val collisionListeners = ArrayList<(Entity?, Entity?) -> Unit>()
    private val onClear = ArrayList<() -> Unit>()
    private val beforeClear = ArrayList<() -> Unit>()
    private val subs = ArrayList<Cancellable>()
    var scene: Entity? = null
        private set
    var time = 0f
        private set
    var frames = 0L
        private set
    var firstFrameNanos = 0L
        private set
    val createdNanos = System.nanoTime()
    var onFps: (String) -> Unit = {}
    private val meter = FpsMeter { s -> onFps(s); lastFps = s }
    var lastFps = "-"
        private set
    var lastFpsValue = 0f
        private set

    fun start() {
        subs += content.subscribe(SceneEvents.Update::class.java) { ev -> tick(ev.deltaTime) }
        subs += content.subscribe(CollisionEvents.Enter::class.java) { ev ->
            collisionListeners.toList().forEach { l -> guard("$name collision listener") { l(ev.entityA, ev.entityB) } }
        }
    }

    private fun tick(dt: Float) {
        if (frames == 0L) {
            firstFrameNanos = System.nanoTime()
            Spike.onFirstFrame(this)
        }
        frames++
        time += dt
        if (dt > 0f) lastFpsValue = lastFpsValue * 0.9f + (1f / dt) * 0.1f
        meter.frame(dt)
        if (tickers.isEmpty()) return
        for ((tag, t) in tickers.toList()) {
            try {
                t(dt)
            } catch (e: Throwable) {
                tickers.removeAll { it.first == tag }
                SpikeLog.e("[$name] ticker '$tag' removed", e)
            }
        }
    }

    fun addTicker(tag: String, t: (Float) -> Unit) {
        tickers += tag to t
    }

    fun removeTicker(tag: String) {
        tickers.removeAll { it.first == tag }
    }

    fun onCollision(l: (Entity?, Entity?) -> Unit) {
        collisionListeners += l
    }

    fun onSceneClear(f: () -> Unit) {
        onClear += f
    }

    /** Runs BEFORE the scene subtree is destroyed (e.g. to rescue an attachment entity). */
    fun beforeSceneClear(f: () -> Unit) {
        beforeClear += f
    }

    /** Replace the current test scene with an empty group named [label]. */
    fun newScene(label: String): Entity {
        clearScene()
        val g = Geo.group("Scene-$label")
        root.addChild(g)
        scene = g
        Spike.sceneLabel(this, label)
        return g
    }

    fun clearScene() {
        tickers.clear()
        collisionListeners.clear()
        beforeClear.toList().forEach { guard("$name before-clear hook") { it() } }
        beforeClear.clear()
        // destroy users first, then release resources (materials/textures) in the hooks
        scene?.let { s -> guard("$name destroy scene") { if (s.valid) s.destroy(true) } }
        scene = null
        onClear.toList().forEach { guard("$name scene clear hook") { it() } }
        onClear.clear()
        Spike.portals.removeAll { !(guard("valid") { it.valid } ?: false) }
        Spike.sceneLabel(this, "-")
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        tickers.clear()
        collisionListeners.clear()
        onClear.toList().forEach { guard("$name dispose hook") { it() } }
        onClear.clear()
    }
}

object Spike {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    const val VOLUME_ID = "PortalVolume"
    const val STAGE_ID = "PortalStage"

    var volume: Host? = null
        private set
    var stage: Host? = null
        private set

    /** All portal entities currently alive (for the global toggles). */
    val portals = ArrayList<Entity>()

    // --------------- observable state for the panel
    var volumeOpen by mutableStateOf(false)
    var stageOpen by mutableStateOf(false)
    var stageMode by mutableStateOf("-")
    var volumeScene by mutableStateOf("-")
    var stageSceneName by mutableStateOf("-")
    var fpsVolume by mutableStateOf("-")
    var fpsStage by mutableStateOf("-")
    var volumeSizeM by mutableFloatStateOf(0f)
    var portalCount by mutableIntStateOf(0)
    var stageOpenRequestNanos = 0L

    fun sceneLabel(h: Host, label: String) {
        if (h === volume) volumeScene = label else if (h === stage) stageSceneName = label
        portalCount = portals.size
    }

    fun onFirstFrame(h: Host) {
        val buildMs = (h.firstFrameNanos - h.createdNanos) / 1e6
        if (h === stage && stageOpenRequestNanos != 0L) {
            val ms = (h.firstFrameNanos - stageOpenRequestNanos) / 1e6
            SpikeLog.ok("[7] Stage 首帧 SceneEvents.Update：openStage 调用后 %.0f ms（场景构建后 %.0f ms）".format(ms, buildMs))
            stageOpenRequestNanos = 0L
        } else {
            SpikeLog.i("[${h.name}] first SceneEvents.Update %.0f ms after build".format(buildMs))
        }
    }

    // ============================================================ Volume

    fun buildVolume(content: SpatialViewContent, sizeM: Float) {
        guard("buildVolume") {
            val root = Geo.group("VolumeRoot")
            content.addEntity(root)
            val h = Host("Volume", content, root, sizeM)
            h.onFps = { fpsVolume = it }
            h.start()
            volume = h
            volumeSizeM = sizeM
            volumeOpen = true
            SpikeLog.ok("Volume ready: 边长 ≈ %.3f m（原点=中心，+Z 朝向用户）".format(sizeM))
        }
    }

    fun onVolumeDisposed() {
        guard("volume dispose") { volume?.dispose() }
        volume = null
        volumeOpen = false
        volumeScene = "-"
        fpsVolume = "-"
        portals.removeAll { !(guard("valid") { it.valid } ?: false) }
        portalCount = portals.size
        HoverScene.volumePanel = null
        SpikeLog.i("Volume disposed")
    }

    // ============================================================ Stage

    /** Child of the Stage SpatialView root aligned with the Stage container frame (floor origin, -Z forward). */
    fun buildStage(content: SpatialViewContent) {
        guard("buildStage") {
            val root = Geo.group("StageRoot")
            content.addEntity(root)
            val p = root.convertPositionFrom(Vector3.ZERO, null)
            val r = root.convertRotationFrom(Quat.identity(), null)
            val s = root.convertScaleFrom(Vector3.ONE, null)
            val anchor = Entity().apply {
                setName("StageAnchor")
                components.set(
                    TransformComponent().apply {
                        position = p
                        quaternion = r
                        scaleVector = s
                    }
                )
            }
            root.addChild(anchor)
            buildStageFloor(anchor)
            val h = Host("Stage", content, anchor, 1f)
            h.onFps = { fpsStage = it }
            h.start()
            stage = h
            stageOpen = true
            SpikeLog.ok("Stage ready: anchor local pos=${p.fmt()} scale=${s.fmt()}；地板碰撞体（在地洞处留空）已建")
        }
    }

    /** Hole in the floor used by the horizontal portal (Stage coordinates, meters). */
    val FLOOR_HOLE_CENTER = Vector3(0.8f, 0f, -1.6f)
    const val FLOOR_HOLE = 1.4f

    /** Invisible static floor at y=0 made of 4 slabs leaving a FLOOR_HOLE×FLOOR_HOLE opening. */
    private fun buildStageFloor(anchor: Entity) {
        val ext = 8f
        val th = 0.1f
        val c = FLOOR_HOLE_CENTER
        val hh = FLOOR_HOLE / 2f
        val mat = PhysicsMaterialResource(0.6f, 0.5f, 0.35f)
        fun slab(name: String, minX: Float, maxX: Float, minZ: Float, maxZ: Float) {
            val e = Geo.group(name, Vector3((minX + maxX) / 2f, -th / 2f, (minZ + maxZ) / 2f))
            e.components.set(
                CollisionComponent(
                    collisionShape = listOf(ShapeResource.createBox(Vector3(maxX - minX, th, maxZ - minZ))),
                    physicsMaterial = mat,
                )
            )
            anchor.addChild(e)
        }
        slab("Floor-W", -ext, c.x - hh, -ext, ext)
        slab("Floor-E", c.x + hh, ext, -ext, ext)
        slab("Floor-N", c.x - hh, c.x + hh, -ext, c.z - hh)
        slab("Floor-S", c.x - hh, c.x + hh, c.z + hh, ext)
    }

    fun onStageDisposed() {
        guard("stage dispose") { stage?.dispose() }
        stage = null
        stageOpen = false
        stageSceneName = "-"
        fpsStage = "-"
        stageMode = "-"
        portals.removeAll { !(guard("valid") { it.valid } ?: false) }
        portalCount = portals.size
        SpikeLog.i("Stage disposed")
    }
}

/** Frame-rate estimate from SceneEvents.Update deltaTime (per scene). */
class FpsMeter(private val publish: (String) -> Unit) {
    private var acc = 0f
    private var frames = 0
    private var worst = 0f

    fun frame(dt: Float) {
        acc += dt
        frames++
        if (dt > worst) worst = dt
        if (acc >= 0.5f) {
            val fps = frames / acc
            publish("%.1f fps (avg %.1f ms, worst %.1f ms)".format(fps, acc * 1000f / frames, worst * 1000f))
            acc = 0f
            frames = 0
            worst = 0f
        }
    }
}
