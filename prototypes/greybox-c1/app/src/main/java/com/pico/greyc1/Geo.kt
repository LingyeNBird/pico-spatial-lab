package com.pico.greyc1

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import kotlin.math.sqrt

/** Small mutable vector for game logic (Vector3 in the SDK is immutable). */
class V(var x: Float = 0f, var y: Float = 0f, var z: Float = 0f) {
    fun set(a: Float, b: Float, c: Float): V {
        x = a; y = b; z = c
        return this
    }

    fun set(o: V): V = set(o.x, o.y, o.z)

    fun add(o: V, k: Float = 1f): V = set(x + o.x * k, y + o.y * k, z + o.z * k)

    fun len(): Float = sqrt(x * x + y * y + z * z)

    fun copy() = V(x, y, z)

    fun dot(o: V) = x * o.x + y * o.y + z * o.z

    fun vec() = Vector3(x, y, z)

    fun d() = Vec(x.toDouble(), y.toDouble(), z.toDouble())

    fun ok() = x.isFinite() && y.isFinite() && z.isFinite()

    override fun toString() = "(%.2f, %.2f, %.2f)".format(x, y, z)

    companion object {
        fun of(v: Vector3) = V(v.x, v.y, v.z)
    }
}

fun v3(x: Float, y: Float, z: Float) = Vector3(x, y, z)

fun Vector3.fmt() = "(%.2f, %.2f, %.2f)".format(x, y, z)

fun lerpF(a: Float, b: Float, t: Float) = a + (b - a) * t.coerceIn(0f, 1f)

/** Procedural geometry helpers (no glb assets). Meshes are cached and shared. */
object Geo {
    fun hex(h: String, a: Float = 1f): Color4 {
        val c = Color4.fromSRGBHex(h)
        return if (a >= 1f) c else Color4(c.red, c.green, c.blue, a)
    }

    fun lerp(a: Color4, b: Color4, t: Float): Color4 {
        val k = t.coerceIn(0f, 1f)
        return Color4(a.red + (b.red - a.red) * k, a.green + (b.green - a.green) * k, a.blue + (b.blue - a.blue) * k, 1f)
    }

    /**
     * Shared resources must be global: a resource created inside one scope (scene build,
     * an Update tick, a gesture callback) is released when that scope ends, and reusing it
     * later throws "can't construct ModelComponent with a closed ...". Global resources live
     * until [releaseCaches] (called after the Stage and its entities are gone).
     */
    private fun <T : Resource> cached(map: HashMap<String, T>, key: String, make: () -> T): T =
        map.getOrPut(key) { make().also { it.toGlobal() } }

    /** Close every cached resource. Only call once no entity uses them any more. */
    fun releaseCaches() {
        for (r in unlitCache.values) guard("close material") { r.close() }
        for (r in pbrCache.values) guard("close pbr") { r.close() }
        pbrCache.clear()
        for (r in meshCache.values) guard("close mesh") { r.close() }
        unlitCache.clear()
        meshCache.clear()
    }

    // ---- cached materials (same colour → same material; we never mutate shared ones)
    private val unlitCache = HashMap<String, UnlitMaterial>()

    fun unlit(c: Color4): UnlitMaterial {
        val key = "%.3f,%.3f,%.3f".format(c.red, c.green, c.blue)
        return cached(unlitCache, key) { UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(c) } }
    }

    fun unlit(h: String) = unlit(hex(h))

    private val pbrCache = HashMap<String, PhysicallyBasedMaterial>()

    /** Lit material (needed to show dynamic light and shadows). */
    fun pbr(h: String, rough: Float = 0.8f): PhysicallyBasedMaterial =
        cached(pbrCache, "$h,$rough") {
            PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
                setBaseColor(hex(h))
                setRoughness(rough)
                setMetallic(0f)
            }
        }

    /** Fresh (non-shared) unlit material, for things whose colour changes at runtime. */
    fun unlitOwn(c: Color4): UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(c) }

    /** Semi-transparent unlit (mist / glow). Not cached. */
    fun mist(c: Color4, opacity: Float): UnlitMaterial =
        UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
            setBaseColor(Color4(c.red, c.green, c.blue, opacity))
            guard("mist opacity") { setOpacity(opacity) }
            guard("mist depthWrite") { setDepthWrite(false) }
        }

    // ---- cached meshes
    private val meshCache = HashMap<String, MeshResource>()

    private fun mesh(key: String, f: () -> MeshResource) = cached(meshCache, key, f)

    fun box(x: Float, y: Float, z: Float) = mesh("b$x,$y,$z") { MeshResource.createBox(Vector3(x, y, z), 0f) }

    val unitBox: MeshResource get() = box(1f, 1f, 1f)

    fun sphere(r: Float) = mesh("s$r") { MeshResource.createSphere(r) }

    val unitSphere: MeshResource get() = sphere(0.5f)

    /** Faces +Z. createPanel does NOT exist in 6.3.4. */
    fun plane(w: Float, h: Float, corner: Float = 0f) = mesh("p$w,$h,$corner") { MeshResource.createPlane(w, h, corner) }

    /** Axis = +Y. */
    fun cylinder(h: Float, r: Float) = mesh("cy$h,$r") { MeshResource.createCylinder(h, r) }

    fun cone(h: Float, r: Float) = mesh("co$h,$r") { MeshResource.createCone(h, r) }

    fun capsule(h: Float, r: Float) = mesh("ca$h,$r") { MeshResource.createCapsule(h, r) }

    fun group(name: String, pos: Vector3 = Vector3.ZERO, euler: EulerAngles? = null, scale: Vector3? = null): Entity =
        Entity().apply {
            setName(name)
            components.set(
                TransformComponent().apply {
                    position = pos
                    if (euler != null) eulerAngles = euler
                    if (scale != null) scaleVector = scale
                }
            )
        }

    fun model(
        parent: Entity?,
        name: String,
        mesh: MeshResource,
        mat: Material,
        pos: Vector3,
        euler: EulerAngles? = null,
        scale: Vector3? = null,
    ): Entity {
        val e = group(name, pos, euler, scale)
        e.components.set(ModelComponent(mesh, mat))
        parent?.addChild(e)
        return e
    }

    fun tf(e: Entity): TransformComponent? = e.components.get<TransformComponent>()

    fun setPos(e: Entity, x: Float, y: Float, z: Float) {
        tf(e)?.position = Vector3(x, y, z)
    }

    fun setPos(e: Entity, p: V) = setPos(e, p.x, p.y, p.z)

    fun setPos(e: Entity, p: Vector3) {
        tf(e)?.position = p
    }

    fun setEuler(e: Entity, x: Float, y: Float, z: Float) {
        tf(e)?.eulerAngles = EulerAngles(x, y, z)
    }

    fun setScale(e: Entity, x: Float, y: Float, z: Float) {
        tf(e)?.scaleVector = Vector3(x, y, z)
    }

    fun setScale(e: Entity, s: Float) = setScale(e, s, s, s)

    fun pos(e: Entity): V = tf(e)?.position?.let { V.of(it) } ?: V()

    /** Makes [e] hittable by system tap / pinch-drag (box collider in [e]'s local space). */
    fun hittable(e: Entity, size: Vector3) {
        guard("collider ${guard("n") { e.getName() }}") {
            e.components.set(CollisionComponent(listOf(ShapeResource.createBox(size)), PhysicsMaterialResource()))
            e.components.set(InteractableComponent())
        }
        guard("hover") { e.components.set(HoverEffectComponent()) }
    }

    /** Rotation whose −Z axis points along [f] with +Y as close to world up as possible (camera convention). */
    fun lookQuat(f: Vec, r: Vec, u: Vec): Quat {
        // columns of the rotation matrix: X = r, Y = u, Z = −f
        val m00 = r.x; val m01 = u.x; val m02 = -f.x
        val m10 = r.y; val m11 = u.y; val m12 = -f.y
        val m20 = r.z; val m21 = u.z; val m22 = -f.z
        val tr = m00 + m11 + m22
        val qw: Double; val qx: Double; val qy: Double; val qz: Double
        if (tr > 0) {
            val s = sqrt(tr + 1.0) * 2
            qw = 0.25 * s; qx = (m21 - m12) / s; qy = (m02 - m20) / s; qz = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1.0 + m00 - m11 - m22) * 2
            qw = (m21 - m12) / s; qx = 0.25 * s; qy = (m01 + m10) / s; qz = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1.0 + m11 - m00 - m22) * 2
            qw = (m02 - m20) / s; qx = (m01 + m10) / s; qy = 0.25 * s; qz = (m12 + m21) / s
        } else {
            val s = sqrt(1.0 + m22 - m00 - m11) * 2
            qw = (m10 - m01) / s; qx = (m02 + m20) / s; qy = (m12 + m21) / s; qz = 0.25 * s
        }
        return Quat(qx.toFloat(), qy.toFloat(), qz.toFloat(), qw.toFloat())
    }

    /** Shortest-arc rotation taking +Z to [d] (for stretched boxes such as the seam line). */
    fun zTo(d: Vec): Quat {
        val l = d.len()
        if (l < 1e-9) return Quat.identity()
        val bx = d.x / l; val by = d.y / l; val bz = d.z / l
        // a = (0,0,1): q = (a × b, 1 + a·b)
        val cx = -by; val cy = bx
        val w = 1.0 + bz
        if (w < 1e-6) return Quat(0f, 1f, 0f, 0f)
        val n = sqrt(cx * cx + cy * cy + w * w)
        return Quat((cx / n).toFloat(), (cy / n).toFloat(), 0f, (w / n).toFloat())
    }

    fun destroy(e: Entity?) {
        if (e == null) return
        guard("destroy ${guard("name") { e.getName() }}") { if (e.valid) e.destroy(true) }
    }
}
