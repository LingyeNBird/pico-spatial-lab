package com.pico.spike.stage

import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.GroundShadowComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Procedural "toy island town". All sizes are REAL-WORLD METERS (a cottage is ~3 m wide); the
 * whole town is shrunk by the parent's scale. That makes "fly out and grow to 1:1" just a scale
 * tween to 1.0 in Stage space.
 */
object SceneFactory {

    /** Unified matte palette (sRGB). Low saturation, warm, all roughness=1 / metallic=0. */
    enum class Swatch(val hex: String) {
        GRASS("#8DB37A"),
        GRASS_DARK("#6E9A63"),
        SAND("#E6D3A3"),
        WATER("#7FB2C8"),
        WALL("#F1E4CC"),
        WALL_PINK("#E9C3B4"),
        WALL_BLUE("#BFD3DA"),
        ROOF("#C46A4E"),
        ROOF_DARK("#8F4F3E"),
        WOOD("#8E6446"),
        LEAF("#5E8C5A"),
        LEAF_LIGHT("#86AD6B"),
        STONE("#A8A296"),
        MUSTARD("#DDB052"),
        PAD("#D9D2C3"),
    }

    private val materials = HashMap<Swatch, PhysicallyBasedMaterial>()
    private val meshCache = HashMap<String, MeshResource>()

    /** Counts every Entity this factory created (for the stats panel sanity check). */
    var createdEntities = 0
        private set

    fun material(s: Swatch): PhysicallyBasedMaterial =
        materials.getOrPut(s) {
            PhysicallyBasedMaterial.create(BlendingMode.OPAQUE).apply {
                setBaseColor(Color4.fromSRGBHex(s.hex))
                setRoughness(1.0f)
                setMetallic(0.0f)
            }
        }

    private fun box(x: Float, y: Float, z: Float) =
        meshCache.getOrPut("box$x/$y/$z") { MeshResource.createBox(Vector3(x, y, z), 0f) }

    private fun cyl(h: Float, r: Float) =
        meshCache.getOrPut("cyl$h/$r") { MeshResource.createCylinder(h, r) }

    private fun cone(h: Float, r: Float) =
        meshCache.getOrPut("cone$h/$r") { MeshResource.createCone(h, r) }

    private fun sphere(r: Float) = meshCache.getOrPut("sph$r") { MeshResource.createSphere(r) }

    fun group(name: String, pos: Vector3 = Vector3.ZERO, yawDeg: Float = 0f, scale: Float = 1f) =
        Entity().apply {
            setName(name)
            components.set(
                TransformComponent().apply {
                    position = pos
                    eulerAngles = EulerAngles(0f, yawDeg, 0f)
                    scaleVector = Vector3(scale, scale, scale)
                }
            )
            createdEntities++
        }

    /**
     * One mesh entity. GroundShadowComponent is added to EVERY model entity (it does not propagate
     * to children, see dynamic-shadowing doc).
     */
    fun part(
        parent: Entity,
        mesh: MeshResource,
        sw: Swatch,
        pos: Vector3,
        euler: EulerAngles = EulerAngles(0f, 0f, 0f),
        scale: Vector3 = Vector3(1f, 1f, 1f),
        casts: Boolean = true,
        receives: Boolean = false,
    ): Entity {
        val e =
            Entity().apply {
                components.set(
                    TransformComponent().apply {
                        position = pos
                        eulerAngles = euler
                        scaleVector = scale
                    }
                )
                components.set(ModelComponent(mesh, material(sw)))
                components.set(GroundShadowComponent(casts, receives))
            }
        parent.addChild(e)
        createdEntities++
        return e
    }

    // ---------------------------------------------------------------- island

    const val ISLAND_RADIUS = 22f // meters (real-world)
    const val ISLAND_TOP = 0f // grass top is y=0 in town space

    fun buildIsland(town: Entity) {
        // Sand rim and grass top: ground receivers (do not cast).
        part(town, cyl(1.6f, ISLAND_RADIUS + 2.2f), Swatch.SAND, Vector3(0f, -1.0f, 0f),
            casts = false, receives = true)
        part(town, cyl(1.2f, ISLAND_RADIUS), Swatch.GRASS, Vector3(0f, -0.6f, 0f),
            casts = false, receives = true)
        // Pond and a plaza.
        part(town, cyl(0.06f, 4.2f), Swatch.WATER, Vector3(-9f, 0.03f, 7f), casts = false,
            receives = true)
        part(town, cyl(0.08f, 5.5f), Swatch.STONE, Vector3(3f, 0.04f, -2f), casts = false,
            receives = true)
    }

    // ---------------------------------------------------------------- props

    /** The cottage that flies to the Stage. Origin = center of its footprint on the ground. */
    fun buildCottage(name: String = "Cottage"): Entity {
        val g = group(name)
        part(g, box(3.2f, 2.6f, 3.0f), Swatch.WALL, Vector3(0f, 1.3f, 0f))
        part(g, cone(1.9f, 2.55f), Swatch.ROOF, Vector3(0f, 2.6f + 0.95f, 0f),
            euler = EulerAngles(0f, 45f, 0f))
        part(g, box(0.9f, 1.8f, 0.12f), Swatch.WOOD, Vector3(0.6f, 0.9f, 1.52f))
        part(g, box(0.7f, 0.7f, 0.1f), Swatch.WALL_BLUE, Vector3(-0.8f, 1.5f, 1.52f))
        part(g, box(0.45f, 1.3f, 0.45f), Swatch.STONE, Vector3(-0.9f, 3.6f, -0.6f))
        return g
    }

    private fun house(r: Random, pos: Vector3): Entity {
        val g = group("House", pos, r.nextFloat() * 360f)
        val w = 2.6f + r.nextFloat() * 2.2f
        val h = 2.4f + r.nextFloat() * 3.0f
        val d = 2.6f + r.nextFloat() * 1.8f
        val wall = listOf(Swatch.WALL, Swatch.WALL_PINK, Swatch.WALL_BLUE)[r.nextInt(3)]
        part(g, box(w, h, d), wall, Vector3(0f, h / 2f, 0f))
        val roofR = maxOf(w, d) * 0.78f
        part(g, cone(1.6f + r.nextFloat(), roofR), if (r.nextBoolean()) Swatch.ROOF else Swatch.ROOF_DARK,
            Vector3(0f, h + 0.8f, 0f), euler = EulerAngles(0f, 45f, 0f))
        return g
    }

    private fun tree(r: Random, pos: Vector3): Entity {
        val g = group("Tree", pos, r.nextFloat() * 360f, 0.8f + r.nextFloat() * 0.6f)
        part(g, cyl(2.0f, 0.22f), Swatch.WOOD, Vector3(0f, 1.0f, 0f))
        if (r.nextBoolean()) {
            part(g, sphere(1.5f), if (r.nextBoolean()) Swatch.LEAF else Swatch.LEAF_LIGHT,
                Vector3(0f, 3.1f, 0f))
        } else {
            part(g, cone(3.6f, 1.5f), Swatch.LEAF, Vector3(0f, 3.6f, 0f))
        }
        return g
    }

    private fun tower(r: Random, pos: Vector3): Entity {
        val g = group("Tower", pos)
        part(g, cyl(9f, 1.6f), Swatch.STONE, Vector3(0f, 4.5f, 0f))
        part(g, cone(3.2f, 2.1f), Swatch.MUSTARD, Vector3(0f, 9f + 1.6f, 0f))
        return g
    }

    private fun rock(r: Random, pos: Vector3): Entity {
        val g = group("Rock", pos, r.nextFloat() * 360f)
        val s = 0.6f + r.nextFloat() * 1.0f
        part(g, sphere(1f), Swatch.STONE, Vector3(0f, s * 0.35f, 0f),
            scale = Vector3(s * 1.3f, s * 0.7f, s))
        return g
    }

    /** Random point on the island avoiding the cottage spot. */
    private fun randomSpot(r: Random): Vector3 {
        while (true) {
            val a = r.nextFloat() * 6.2832f
            val d = sqrt(r.nextFloat()) * (ISLAND_RADIUS - 2.5f)
            val p = Vector3(cos(a) * d, ISLAND_TOP, sin(a) * d)
            if ((p.x - COTTAGE_HOME.x) * (p.x - COTTAGE_HOME.x) +
                    (p.z - COTTAGE_HOME.z) * (p.z - COTTAGE_HOME.z) > 25f
            )
                return p
        }
    }

    val COTTAGE_HOME = Vector3(6f, ISLAND_TOP, 8f)

    /** Builds [count] random props under [town]; returns the prop group entities. */
    fun scatterProps(town: Entity, count: Int, seed: Int, startIndex: Int): List<Entity> {
        val r = Random(seed)
        val out = ArrayList<Entity>(count)
        repeat(count) { i ->
            val p = randomSpot(r)
            val e =
                when {
                    startIndex + i == 0 -> tower(r, Vector3(-4f, ISLAND_TOP, -10f))
                    r.nextFloat() < 0.42f -> house(r, p)
                    r.nextFloat() < 0.8f -> tree(r, p)
                    else -> rock(r, p)
                }
            town.addChild(e)
            out += e
        }
        return out
    }

    // ---------------------------------------------------------------- lights / pads

    /** Sun-like directional light. Real-time shadow casting OFF: we rely on ground shadows only
     *  (doc: do not mix GroundShadow and DynamicShadow). */
    fun sun(intensity: Float = 2500f): Entity =
        Entity().apply {
            setName("Sun")
            components.set(
                TransformComponent().apply { eulerAngles = EulerAngles(-55f, 35f, 0f) }
            )
            components.set(DirectionalLightComponent(Color4.fromSRGBHex("#FFF3E0"), intensity, false))
            createdEntities++
        }

    /** A thin matte disc on the Stage floor that RECEIVES ground shadows. */
    fun landingPad(radius: Float): Entity {
        val g = group("LandingPad")
        part(g, cyl(0.02f, radius), Swatch.PAD, Vector3(0f, 0.01f, 0f), casts = false,
            receives = true)
        part(g, cyl(0.025f, radius * 0.18f), Swatch.MUSTARD, Vector3(0f, 0.012f, 0f),
            casts = false, receives = true)
        return g
    }

    fun crateMesh(size: Float) = box(size, size, size)
}
