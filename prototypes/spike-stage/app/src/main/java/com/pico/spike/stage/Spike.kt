package com.pico.spike.stage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.animation.AnimationBindTarget
import com.pico.spatial.core.ecs.animation.AnimationPlaybackController
import com.pico.spatial.core.ecs.animation.EaseType
import com.pico.spatial.core.ecs.animation.RepeatMode
import com.pico.spatial.core.ecs.animation.TweenAnimation
import com.pico.spatial.core.ecs.event.AnimationEvents
import com.pico.spatial.core.ecs.event.CollisionEvents
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.AnimationResource
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import kotlin.math.atan2
import kotlin.math.asin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

fun Vector3.fmt() = "(%.3f, %.3f, %.3f)".format(x, y, z)

/**
 * Process-wide singleton shared by the three containers (main planar window, Volume, Stage). They
 * all run in the same process, so plain Compose snapshot state works across them.
 */
object Spike {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    const val VOLUME_ID = "CityVolume"
    const val STAGE_ID = "CityStage"
    const val FLIGHT_SEC = 2.6f
    const val SLOWMO_SPEED = 0.2f

    /** Where the cottage lands in Stage space (origin = floor under HMD at Stage open). */
    val LANDING = Vector3(0f, 0f, -3.2f)

    enum class Where { NONE, VOLUME, FLYING_OUT, STAGE, FLYING_BACK }

    // ---------------- observable state (read by the main panel)
    var volumeOpen by mutableStateOf(false)
    var stageOpen by mutableStateOf(false)
    var stageModeLabel by mutableStateOf("-")
    var where by mutableStateOf(Where.NONE)
    var slowMo by mutableStateOf(false)
    var fpsVolume by mutableStateOf("-")
    var fpsStage by mutableStateOf("-")
    var entityCount by mutableIntStateOf(0)
    var propCount by mutableIntStateOf(0)
    var hmdText by mutableStateOf("(Stage 未打开：HMD 只在 Full Space 可用)")
    var immersionText by mutableStateOf("-")
    var scaleText by mutableStateOf("-")
    var volumeSizeM by mutableFloatStateOf(0f)

    // ---------------- entities
    var volumeRoot: Entity? = null
        private set
    private var town: Entity? = null
    private var townScale = 1f
    private var cottage: Entity? = null
    private val props = ArrayList<Entity>()
    var stageRoot: Entity? = null
        private set
    /** Child of stageRoot whose local frame == Stage container frame (computed with null target). */
    var stageAnchor: Entity? = null
        private set
    private var lastHmdPos: Vector3? = null

    private var volumeArena: PhysicsArena? = null
    private var stageArena: PhysicsArena? = null
    private val volumeSubs = ArrayList<Cancellable>()
    private val stageSubs = ArrayList<Cancellable>()

    private var flight: AnimationPlaybackController? = null
    private var flightDest: Where = Where.NONE
    private var flightFallback: Job? = null
    val timeScale get() = if (slowMo) SLOWMO_SPEED else 1f

    // ============================================================ Volume

    fun buildVolume(content: SpatialViewContent, volumeMeters: Float) {
        guard("buildVolume") {
            volumeSizeM = volumeMeters
            val root = SceneFactory.group("VolumeRoot")
            content.addEntity(root)
            volumeRoot = root

            root.addChild(SceneFactory.sun())

            // Fit the island (radius ~24 m incl. sand) into ~80% of the volume width.
            townScale = (volumeMeters * 0.40f) / (SceneFactory.ISLAND_RADIUS + 2.2f)
            val topY = -volumeMeters * 0.28f
            val t = SceneFactory.group("Town", Vector3(0f, topY, 0f), 0f, townScale)
            root.addChild(t)
            town = t
            SceneFactory.buildIsland(t)
            props.clear()
            props += SceneFactory.scatterProps(t, 40, seed = 7, startIndex = 0)
            val c = SceneFactory.buildCottage()
            c.components.get<TransformComponent>()?.position = SceneFactory.COTTAGE_HOME
            t.addChild(c)
            cottage = c
            where = Where.VOLUME
            propCount = props.size
            scaleText = "城镇比例 1:%.0f（townScale=%.5f）".format(1f / townScale, townScale)

            volumeArena =
                PhysicsArena(
                    name = "Volume",
                    parent = root,
                    floorTopY = topY,
                    floorHalf = (SceneFactory.ISLAND_RADIUS) * townScale,
                    crateSize = 0.9f * townScale * 3f,
                    dropHeight = volumeMeters * 0.35f,
                    spawnCenter = Vector3(-6f * townScale, 0f, 4f * townScale),
                    spawnHalf = 5f * townScale,
                )

            volumeSubs += content.subscribe(AnimationEvents.Completed::class.java) { ev ->
                onAnimationCompleted(ev.playbackController, "VolumeScene")
            }
            volumeSubs += content.subscribe(CollisionEvents.Enter::class.java) { ev ->
                volumeArena?.onCollision(ev.entityA, ev.entityB)
            }
            val meter = FpsMeter { fpsVolume = it }
            volumeSubs += content.subscribe(SceneEvents.Update::class.java) { meter.frame(it.deltaTime) }

            SpikeLog.ok(
                "Volume built: size≈%.3f m, %d props, scale 1:%.0f, entities=%d"
                    .format(volumeMeters, props.size, 1f / townScale, countEntities())
            )
        }
    }

    fun onVolumeDisposed() {
        volumeSubs.forEach { guard("cancel sub") { it.cancel() } }
        volumeSubs.clear()
        volumeArena = null
        if (where == Where.STAGE || where == Where.FLYING_OUT) {
            SpikeLog.w("Volume closed while cottage is in Stage: it stays in Stage, fly-back disabled")
        } else {
            cottage = null
            where = Where.NONE
        }
        town = null
        props.clear()
        propCount = 0
        volumeRoot = null
        volumeOpen = false
        fpsVolume = "-"
        SpikeLog.i("Volume disposed")
    }

    // ============================================================ Stage

    fun buildStage(content: SpatialViewContent) {
        guard("buildStage") {
            val root = SceneFactory.group("StageRoot")
            content.addEntity(root)
            stageRoot = root
            // Align an anchor with the Stage container frame (null = own container).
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
            stageAnchor = anchor
            SpikeLog.i("StageRoot origin in Stage space = ${root.convertPositionTo(Vector3.ZERO, null).fmt()}, anchor local pos=${p.fmt()} scale=${s.fmt()}")

            anchor.addChild(SceneFactory.sun(3000f))
            anchor.addChild(
                SceneFactory.landingPad(2.6f).apply {
                    components.get<TransformComponent>()?.position = LANDING
                }
            )
            stageArena =
                PhysicsArena(
                    name = "Stage",
                    parent = anchor,
                    floorTopY = 0f,
                    floorHalf = 4f,
                    crateSize = 0.35f,
                    dropHeight = 2.6f,
                    spawnCenter = LANDING + Vector3(1.8f, 0f, 0.6f),
                    spawnHalf = 0.8f,
                )

            stageSubs += content.subscribe(AnimationEvents.Completed::class.java) { ev ->
                onAnimationCompleted(ev.playbackController, "StageScene")
            }
            stageSubs += content.subscribe(CollisionEvents.Enter::class.java) { ev ->
                stageArena?.onCollision(ev.entityA, ev.entityB)
            }
            val meter = FpsMeter { fpsStage = it }
            stageSubs += content.subscribe(SceneEvents.Update::class.java) { meter.frame(it.deltaTime) }
            stageOpen = true
            SpikeLog.ok("Stage scene built (landing pad at ${LANDING.fmt()}, entities=${countEntities()})")
        }
    }

    fun onStageDisposed() {
        rescueCottage()
        stageSubs.forEach { guard("cancel sub") { it.cancel() } }
        stageSubs.clear()
        stageArena = null
        stageAnchor = null
        stageRoot = null
        stageOpen = false
        fpsStage = "-"
        hmdText = "(Stage 已关闭)"
        immersionText = "-"
        SpikeLog.i("Stage disposed")
    }

    /** Call BEFORE closing the Stage: moves the cottage back so it is not destroyed with the Stage scene. */
    fun rescueCottage() {
        val c = cottage
        val t = town
        if (c != null && (where == Where.STAGE || where == Where.FLYING_OUT || where == Where.FLYING_BACK)) {
            guard("rescue cottage") {
                flight?.stop()
                if (t != null) {
                    c.setParent(t)
                    c.components.set(
                        TransformComponent().apply { position = SceneFactory.COTTAGE_HOME }
                    )
                    where = Where.VOLUME
                    SpikeLog.w("Stage closing: cottage snapped back into the Volume")
                } else {
                    cottage = null
                    where = Where.NONE
                }
            }
        }
    }

    // ============================================================ flight (official moveAcrossContainersTo)

    /**
     * Same as official sample_coordinate `moveAcrossContainersTo`: convert pose into the
     * destination's space, setParent, then tween to [target].
     */
    private fun Entity.moveAcrossContainersTo(destination: Entity, target: Transform): AnimationPlaybackController {
        val positionConverted = convertPositionTo(Vector3.ZERO, destination)
        val rotationConverted = convertRotationTo(Quat.identity(), destination)
        val scaleConverted = convertScaleTo(Vector3.ONE, destination)
        setParent(destination)
        components.set(
            TransformComponent().apply {
                position = positionConverted
                quaternion = rotationConverted
                scaleVector = scaleConverted
            }
        )
        SpikeLog.i(
            "reparent → ${destination.getName()}: pos=${positionConverted.fmt()} scale=${scaleConverted.fmt()} → target pos=${target.position.fmt()} scale=${target.scale.fmt()}"
        )
        val animation =
            TweenAnimation.createTweenAnimation(
                bindTarget = AnimationBindTarget.bindTransform(),
                to = target,
                duration = FLIGHT_SEC,
                repeatMode = RepeatMode.NONE,
                easeType = EaseType.EASE_INOUT_CUBIC,
            )
        val ctrl = playAnimation(AnimationResource.generateWithTweenAnimation(animation))
        guard("setSpeed") { ctrl.setSpeed(timeScale) }
        return ctrl
    }

    fun flyToStage() {
        val c = cottage ?: return SpikeLog.w("No cottage (open the Volume first)")
        val anchor = stageAnchor ?: return SpikeLog.w("Stage not open: open Stage first")
        if (where != Where.VOLUME) return SpikeLog.w("Cottage is busy: $where")
        guard("flyToStage") {
            where = Where.FLYING_OUT
            flightDest = Where.STAGE
            flight = c.moveAcrossContainersTo(anchor, Transform(LANDING, Quat.identity(), Vector3.ONE))
            armFallback()
        }
    }

    fun flyBack() {
        val c = cottage ?: return SpikeLog.w("No cottage")
        val t = town ?: return SpikeLog.w("Volume not open: cannot fly back")
        if (where != Where.STAGE) return SpikeLog.w("Cottage is not in Stage: $where")
        guard("flyBack") {
            where = Where.FLYING_BACK
            flightDest = Where.VOLUME
            flight =
                c.moveAcrossContainersTo(
                    t,
                    Transform(SceneFactory.COTTAGE_HOME, Quat.identity(), Vector3.ONE),
                )
            armFallback()
        }
    }

    private fun armFallback() {
        flightFallback?.cancel()
        val waitMs = ((FLIGHT_SEC / timeScale) * 1000).toLong() + 2000
        flightFallback =
            scope.launch {
                delay(waitMs)
                if (where == Where.FLYING_OUT || where == Where.FLYING_BACK) {
                    SpikeLog.w("AnimationEvents.Completed not received within ${waitMs}ms → fallback landing")
                    onLanded("fallback-timer")
                }
            }
    }

    private fun onAnimationCompleted(ctrl: AnimationPlaybackController, scene: String) {
        val c = cottage ?: return
        if (where != Where.FLYING_OUT && where != Where.FLYING_BACK) return
        val same = guard("compare ctrl") { ctrl.entity == c } ?: false
        if (!same) return
        scope.launch { onLanded("AnimationEvents.Completed@$scene") }
    }

    private fun onLanded(source: String) {
        if (where != Where.FLYING_OUT && where != Where.FLYING_BACK) return
        flightFallback?.cancel()
        val c = cottage ?: return
        where = flightDest
        guard("onLanded") {
            if (flightDest == Where.STAGE) {
                val anchor = stageAnchor ?: return@guard
                val worldScale = c.convertScaleTo(Vector3.ONE, anchor)
                SpikeLog.ok("LANDED in Stage via $source; cottage scale in Stage space=${worldScale.fmt()} (1.0 = 1:1, cottage is 3.2 m wide / 4.5 m tall)")
                lastHmdPos?.let {
                    SpikeLog.i("distance HMD→cottage ≈ %.2f m".format((it - LANDING).length()))
                }
                Particles.dustBurst(anchor, LANDING + Vector3(0f, 0.05f, 0f), 1f, tag = "land@Stage")
            } else {
                val root = volumeRoot ?: return@guard
                val t = town ?: return@guard
                val p = t.convertPositionTo(SceneFactory.COTTAGE_HOME, root)
                SpikeLog.ok("LANDED back in Volume via $source")
                Particles.dustBurst(root, p, 1.5f * townScale * 3f, count = 80, tag = "land@Volume")
            }
        }
    }

    fun testParticles() {
        val anchor = stageAnchor
        val root = volumeRoot
        when {
            anchor != null -> Particles.dustBurst(anchor, LANDING + Vector3(0f, 0.3f, 0f), 1f, tag = "manual@Stage")
            root != null -> Particles.dustBurst(root, Vector3.ZERO, 0.1f, tag = "manual@Volume")
            else -> SpikeLog.w("Open Volume or Stage first")
        }
    }

    // ============================================================ slow motion / physics

    fun toggleSlowMo() {
        slowMo = !slowMo
        val s = timeScale
        guard("set flight speed") { flight?.takeIf { it.isPlaying() }?.setSpeed(s) }
        volumeArena?.setTimeSpeed(s)
        stageArena?.setTimeSpeed(s)
        SpikeLog.ok(
            "Slow-mo ${if (slowMo) "ON" else "OFF"}: PhysicsWorldComponent.simulationClock.timeSpeed=$s, " +
                "AnimationPlaybackController.speed=$s; particles: NO speed API (unaffected)"
        )
    }

    fun dropCrates() {
        val a = stageArena ?: volumeArena ?: return SpikeLog.w("Open Volume or Stage first")
        a.drop(6, timeScale)
    }

    // ============================================================ stress

    fun doubleEntities() {
        val t = town ?: return SpikeLog.w("Open the Volume first")
        val before = countEntities()
        if (before > 6000) return SpikeLog.w("Already $before entities, refusing to double (cap 6000)")
        guard("double") {
            val n = props.size
            val t0 = System.nanoTime()
            props += SceneFactory.scatterProps(t, n, seed = props.size * 31 + 1, startIndex = props.size)
            val ms = (System.nanoTime() - t0) / 1e6
            propCount = props.size
            val after = countEntities()
            entityCount = after
            SpikeLog.ok("×2: props $n → ${props.size}, entities $before → $after (built in %.1f ms)".format(ms))
        }
    }

    // ============================================================ stats

    fun countEntities(): Int {
        fun count(e: Entity?): Int {
            if (e == null) return 0
            if (!(guard("valid") { e.valid } ?: false)) return 0
            var n = 1
            for (ch in e.getChildren()) n += count(ch)
            return n
        }
        return count(volumeRoot) + count(stageRoot)
    }

    private var hmdLastUi = 0L

    fun onHmd(pos: Vector3, rot: Quat) {
        lastHmdPos = pos
        val now = System.currentTimeMillis()
        if (now - hmdLastUi < 100) return
        hmdLastUi = now
        val f = rot.rotateVector(Vector3(0f, 0f, -1f))
        val yaw = Math.toDegrees(atan2(-f.x, -f.z).toDouble())
        val pitch = Math.toDegrees(asin(f.y.coerceIn(-1f, 1f)).toDouble())
        val dist = (pos - LANDING).length()
        hmdText =
            "pos=%s  眼高=%.2f m  yaw=%.0f° pitch=%.0f°  距落点=%.2f m".format(pos.fmt(), pos.y, yaw, pitch, dist)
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
            publish("%.1f fps (avg dt %.1f ms, worst %.1f ms)".format(fps, acc * 1000f / frames, worst * 1000f))
            acc = 0f
            frames = 0
            worst = 0f
        }
    }
}
