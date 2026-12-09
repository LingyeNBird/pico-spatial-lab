package com.pico.spike.portal

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3

fun Vector3.fmt() = "(%.2f, %.2f, %.2f)".format(x, y, z)

fun v3(x: Float, y: Float, z: Float) = Vector3(x, y, z)

/** Procedural geometry helpers (no glb assets in this spike). */
object Geo {
    fun hex(h: String): Color4 = Color4.fromSRGBHex(h)

    fun lerp(a: Color4, b: Color4, t: Float): Color4 {
        val k = t.coerceIn(0f, 1f)
        return Color4(
            a.red + (b.red - a.red) * k,
            a.green + (b.green - a.green) * k,
            a.blue + (b.blue - a.blue) * k,
            1f,
        )
    }

    /** Unlit = independent of lights. Used for portal worlds so they are visible regardless of lighting. */
    fun unlit(c: Color4): UnlitMaterial = UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(c) }

    fun pbr(c: Color4, rough: Float = 0.85f, metal: Float = 0f): PhysicallyBasedMaterial =
        PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
            setBaseColor(c)
            setRoughness(rough)
            setMetallic(metal)
        }

    fun box(x: Float, y: Float, z: Float): MeshResource = MeshResource.createBox(Vector3(x, y, z), 0f)

    fun sphere(r: Float): MeshResource = MeshResource.createSphere(r)

    /** NOTE: MeshResource.createPanel (used in the portal doc) does NOT exist in 6.3.4 → createPlane. Faces +Z. */
    fun plane(w: Float, h: Float): MeshResource = MeshResource.createPlane(w, h, 0f)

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

    fun setPos(e: Entity, p: Vector3) {
        e.components.get<TransformComponent>()?.position = p
    }

    fun setEuler(e: Entity, a: EulerAngles) {
        e.components.get<TransformComponent>()?.eulerAngles = a
    }

    fun pos(e: Entity): Vector3 = e.components.get<TransformComponent>()?.position ?: Vector3.ZERO

    /** A "fish": stretched sphere body + tail fin, oriented along -Z (nose) by default. */
    fun fish(parent: Entity?, name: String, len: Float, color: Color4, pos: Vector3): Entity {
        val g = group(name, pos)
        model(g, "$name-body", sphere(0.5f), unlit(color), Vector3.ZERO, scale = Vector3(len * 0.38f, len * 0.42f, len))
        model(
            g,
            "$name-tail",
            box(len * 0.05f, len * 0.36f, len * 0.22f),
            unlit(lerp(color, Color4(1f, 1f, 1f, 1f), 0.3f)),
            Vector3(0f, 0f, len * 0.55f),
        )
        parent?.addChild(g)
        return g
    }

    /** Rectangular frame (4 bars) in the XY plane around a w×h opening. */
    fun frame(parent: Entity, name: String, center: Vector3, w: Float, h: Float, bar: Float, depth: Float, color: Color4, euler: EulerAngles? = null, isUnlit: Boolean = false): Entity {
        val g = group(name, center, euler)
        val m: Material = if (isUnlit) unlit(color) else pbr(color, 0.9f)
        model(g, "$name-top", box(w + 2 * bar, bar, depth), m, Vector3(0f, h / 2 + bar / 2, 0f))
        model(g, "$name-bot", box(w + 2 * bar, bar, depth), m, Vector3(0f, -h / 2 - bar / 2, 0f))
        model(g, "$name-l", box(bar, h, depth), m, Vector3(-w / 2 - bar / 2, 0f, 0f))
        model(g, "$name-r", box(bar, h, depth), m, Vector3(w / 2 + bar / 2, 0f, 0f))
        parent.addChild(g)
        return g
    }
}
