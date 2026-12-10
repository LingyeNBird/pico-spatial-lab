package com.pico.huabi

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.PortalCrossableComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.abs
import kotlin.math.sin

enum class YaoState {
    WALK, // inside the painting, walking toward the frame
    PEEK, // half out of the frame: the decision window (铡 or wait)
    EMERGE, // climbing out over the sill
    DROP, // falling from the sill to the room floor
    LAND, // short recovery on the floor
    RUN, // room: running to the 魂灯
    HELD, // grabbed by the player
    FLY, // thrown, ballistic in the room
    DEEP, // flung back through the frame, falling deep into the painting
    STUN, // landed deep inside, dazed
    EAT, // jumping at the lantern
    IDLE, // calibration dummy waiting on the floor
}

/**
 * One 妖: ink-black body built from spheres/capsules (no assets), vermilion eyes. Animated every frame
 * by transforms (walk bob, leg/arm swing, lean-out, flail, tumble).
 * [p] is the feet position in RIG coordinates; the entity lives either under the portal world (inside) or
 * under the room root (outside) — both share rig coordinates.
 */
class Yao(val id: Int, val dummy: Boolean = false, val shadow: Boolean = false) {
    val root: Entity = Geo.group("Yao$id")
    private val pose: Entity = Geo.group("Yao$id-pose")
    private val head: Entity
    private val armL: Entity
    private val armR: Entity
    private val legL: Entity
    private val legR: Entity
    private val tail: Entity
    private var shadowDisc: Entity? = null
    val hit: Entity

    var state = YaoState.WALK
        private set
    var stateT = 0f
        private set
    val p = V()
    val vel = V()
    var yaw = 0f
    var pitch = 0f
    var roll = 0f
    var scale = 1f
    var laneX = 0f
    var speed = 1.5f
    var peekDur = 2.6f
    var inWorld = true
    var phase = (id * 1.7f) % 6.28f
    var dead = false
    var peekSounded = false

    /** Drag samples (time, position) for fling velocity. */
    val samples = ArrayDeque<FloatArray>()

    init {
        val body: Color4 = if (dummy) Geo.hex("#F2EEE3") else Geo.hex("#151414")
        val bodyM = Geo.unlit(body)
        val darkM = Geo.unlit(if (dummy) Geo.hex("#CFC8B6") else Geo.hex("#2B2826"))
        val eyeM = Geo.unlit(if (dummy) InkWorld.INK else InkWorld.VERMILION)
        root.addChild(pose)
        if (shadow) buildShadowBody(eyeM)
        // torso: pear-shaped ink blob
        Geo.model(pose, "Yao$id-body", Geo.unitSphere, bodyM, v3(0f, 0.27f, 0f), scale = v3(0.3f, 0.36f, 0.26f))
        Geo.model(pose, "Yao$id-belly", Geo.unitSphere, darkM, v3(0f, 0.22f, 0.05f), scale = v3(0.2f, 0.22f, 0.18f))
        head = Geo.group("Yao$id-head", v3(0f, 0.5f, 0.03f))
        pose.addChild(head)
        Geo.model(head, "Yao$id-skull", Geo.unitSphere, bodyM, Vector3.ZERO, scale = v3(0.22f, 0.19f, 0.2f))
        Geo.model(head, "Yao$id-hornL", Geo.cone(0.1f, 0.025f), bodyM, v3(-0.06f, 0.11f, 0f), euler = EulerAngles(0f, 0f, 22f))
        Geo.model(head, "Yao$id-hornR", Geo.cone(0.1f, 0.025f), bodyM, v3(0.06f, 0.11f, 0f), euler = EulerAngles(0f, 0f, -22f))
        Geo.model(head, "Yao$id-eyeL", Geo.sphere(0.022f), eyeM, v3(-0.05f, 0.01f, 0.09f))
        Geo.model(head, "Yao$id-eyeR", Geo.sphere(0.022f), eyeM, v3(0.05f, 0.01f, 0.09f))
        Geo.model(head, "Yao$id-mouth", Geo.box(0.07f, 0.012f, 0.01f), darkM, v3(0f, -0.045f, 0.098f))
        armL = limb(pose, "armL", v3(-0.15f, 0.36f, 0.02f), 0.2f, 0.028f, bodyM)
        armR = limb(pose, "armR", v3(0.15f, 0.36f, 0.02f), 0.2f, 0.028f, bodyM)
        legL = limb(pose, "legL", v3(-0.075f, 0.14f, 0f), 0.13f, 0.034f, bodyM)
        legR = limb(pose, "legR", v3(0.075f, 0.14f, 0f), 0.13f, 0.034f, bodyM)
        // ink-wisp tail
        tail = Geo.group("Yao$id-tail", v3(0f, 0.16f, -0.12f))
        pose.addChild(tail)
        Geo.model(tail, "Yao$id-tail1", Geo.unitSphere, bodyM, v3(0f, 0f, -0.05f), scale = v3(0.07f, 0.07f, 0.14f))
        Geo.model(tail, "Yao$id-tail2", Geo.unitSphere, bodyM, v3(0f, 0.04f, -0.14f), scale = v3(0.04f, 0.04f, 0.1f))
        if (shadow) hideBody()
        // portal crossing: the half-out part must stay visible in the room
        guard("PortalCrossable") { root.components.set(PortalCrossableComponent()) }
        // grab target (only enabled in the room)
        hit = Geo.group("YaoHit$id", v3(0f, 0.3f, 0f))
        hit.components.set(CollisionComponent(listOf(ShapeResource.createBox(Vector3(0.42f, 0.62f, 0.4f))), PhysicsMaterialResource()))
        hit.components.set(InteractableComponent())
        guard("Yao HoverEffect") { hit.components.set(HoverEffectComponent()) }
        root.addChild(hit)
        hit.enabled = false
    }

    /** 影妖: only a ground shadow and two vermilion eyes are visible. */
    private fun buildShadowBody(eyeM: com.pico.spatial.core.ecs.resource.Material) {
        shadowDisc = Geo.model(root, "Yao$id-shadow", Geo.unitSphere, Geo.unlit("#34302B"), v3(0f, 0.006f, 0f), scale = v3(0.46f, 0.01f, 0.36f))
        Geo.model(root, "Yao$id-shadowArmL", Geo.unitSphere, Geo.unlit("#34302B"), v3(-0.2f, 0.006f, 0.16f), scale = v3(0.08f, 0.01f, 0.26f))
        Geo.model(root, "Yao$id-shadowArmR", Geo.unitSphere, Geo.unlit("#34302B"), v3(0.2f, 0.006f, 0.16f), scale = v3(0.08f, 0.01f, 0.26f))
        Geo.model(root, "Yao$id-ghostEyeL", Geo.sphere(0.024f), eyeM, v3(-0.05f, 0.52f, 0.12f))
        Geo.model(root, "Yao$id-ghostEyeR", Geo.sphere(0.024f), eyeM, v3(0.05f, 0.52f, 0.12f))
    }

    private fun hideBody() {
        pose.enabled = false
    }

    /** Keep the shadow on the ground under the (possibly lifted) 影妖. */
    private fun placeShadow() {
        val d = shadowDisc ?: return
        val groundY = if (inWorld) Painting.SILL else 0f
        val ly = ((groundY - p.y) / scale).coerceAtMost(0f) + 0.006f
        Geo.setPos(d, 0f, ly, 0f)
    }

    private fun limb(parent: Entity, n: String, at: Vector3, len: Float, r: Float, m: com.pico.spatial.core.ecs.resource.Material): Entity {
        val pivot = Geo.group("Yao$id-$n", at)
        parent.addChild(pivot)
        Geo.model(pivot, "Yao$id-$n-c", Geo.capsule(len, r), m, v3(0f, -len / 2f, 0f))
        return pivot
    }

    fun set(s: YaoState) {
        state = s
        stateT = 0f
        hit.enabled = s == YaoState.RUN || s == YaoState.LAND || s == YaoState.FLY || s == YaoState.IDLE || s == YaoState.HELD || s == YaoState.DROP
        if (s != YaoState.HELD) samples.clear()
    }

    fun advance(dt: Float) {
        stateT += dt
    }

    /** Inside the painting (for the 连封 count / burst). */
    val inside: Boolean
        get() = inWorld && (state == YaoState.WALK || state == YaoState.PEEK || state == YaoState.DEEP || state == YaoState.STUN || state == YaoState.EMERGE)

    val grabbable: Boolean
        get() = !inWorld && (state == YaoState.RUN || state == YaoState.LAND || state == YaoState.FLY || state == YaoState.IDLE || state == YaoState.DROP)

    /** Writes transform + limb animation for this frame. */
    fun render(dt: Float, time: Float) {
        val tf = Geo.tf(root) ?: return
        tf.position = Vector3(p.x, p.y, p.z)
        tf.eulerAngles = EulerAngles(pitch, yaw, roll)
        tf.scaleVector = Vector3(scale)
        var legA = 0f
        var armA = 0f
        var armSpread = 0f
        var lean = 0f
        var bob = 0f
        var headYaw = 0f
        when (state) {
            YaoState.WALK, YaoState.RUN -> {
                phase += dt * (if (state == YaoState.RUN) 13f else 9f)
                legA = 32f * sin(phase)
                armA = -24f * sin(phase)
                bob = 0.025f * abs(sin(phase))
                headYaw = 8f * sin(phase * 0.5f)
            }
            YaoState.PEEK -> {
                phase += dt * 7f
                lean = 24f + 6f * sin(phase * 0.6f)
                armA = -95f + 22f * sin(phase) // reaching out into the room, clawing
                armSpread = 18f
                headYaw = 25f * sin(time * 1.3f + id)
                legA = 8f * sin(phase * 0.5f)
            }
            YaoState.EMERGE -> {
                phase += dt * 12f
                lean = 30f
                armA = -110f
                legA = 30f * sin(phase)
            }
            YaoState.HELD, YaoState.DROP -> {
                phase += dt * 22f
                legA = 45f * sin(phase)
                armA = -150f + 30f * sin(phase * 1.3f)
                armSpread = 30f
                headYaw = 20f * sin(phase * 0.7f)
            }
            YaoState.FLY, YaoState.DEEP -> {
                phase += dt * 18f
                legA = 40f * sin(phase)
                armA = -160f
                armSpread = 40f
            }
            YaoState.STUN, YaoState.LAND -> {
                phase += dt * 3f
                lean = -10f
                headYaw = 35f * sin(phase * 2f)
                armA = -20f
                armSpread = 35f
            }
            YaoState.EAT -> {
                phase += dt * 16f
                armA = -120f + 20f * sin(phase)
                lean = 20f
            }
            YaoState.IDLE -> {
                phase += dt * 2f
                bob = 0.01f * sin(phase)
                armA = -15f * sin(phase)
                armSpread = 15f
            }
        }
        Geo.tf(pose)?.apply {
            position = Vector3(0f, bob, 0f)
            eulerAngles = EulerAngles(lean, 0f, 0f)
        }
        Geo.setEuler(legL, legA, 0f, 0f)
        Geo.setEuler(legR, -legA, 0f, 0f)
        Geo.setEuler(armL, armA, 0f, -armSpread)
        Geo.setEuler(armR, if (state == YaoState.WALK || state == YaoState.RUN) -armA else armA, 0f, armSpread)
        Geo.setEuler(head, 0f, headYaw, 0f)
        Geo.setEuler(tail, 0f, 25f * sin(time * 4f + id), 0f)
        if (shadow) placeShadow()
    }

    fun destroy() {
        dead = true
        Geo.destroy(root)
    }
}
