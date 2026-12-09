package com.pico.spike.draw

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Renders strokes as entities under [root]. Two modes so their cost can be compared on device:
 *  - TUBE : one ModelEntity per stroke, a procedural tube mesh (MeshModel) rebuilt while drawing
 *           via MeshResource.replaceWithMeshModel (throttled).
 *  - BEADS: one small sphere ModelEntity per sample point (shared sphere mesh). Simple but the
 *           entity count grows with the number of points.
 * All calls must happen on the main thread.
 */
class StrokeRenderer(private val root: Entity) {

    enum class Mode(val label: String) {
        TUBE("管状网格"),
        BEADS("小球串"),
    }

    var radius = 0.004f // 4 mm
    private val tubeSides = 8
    private val rebuildIntervalMs = 40L

    private val sphereMesh: MeshResource by lazy { MeshResource.createSphere(radius * 1.25f) }

    inner class Visual(val mode: Mode, color: Color4) {
        /** Container entity; animations (bounce) move this. */
        val container = Entity().also { root.addChild(it) }
        val points = ArrayList<Vector3>()
        var material: Material = makeMaterial(color)
        var tubeMesh: MeshResource? = null
        var tubeEntity: ModelEntity? = null
        val beads = ArrayList<ModelEntity>()
        private var lastBeadPos: Vector3? = null
        private var lastRebuild = 0L
        private var dirty = false

        val entityCount: Int
            get() = 1 + (if (tubeEntity != null) 1 else 0) + beads.size

        fun add(p: Vector3) {
            points.add(p)
            when (mode) {
                Mode.TUBE -> {
                    dirty = true
                    val now = SystemClock.uptimeMillis()
                    if (now - lastRebuild >= rebuildIntervalMs) rebuildTube(now)
                }
                Mode.BEADS -> {
                    val last = lastBeadPos
                    // fill gaps so fast movements still give a continuous chain
                    if (last == null) {
                        addBead(p)
                    } else {
                        val dist = distance(last, p)
                        val spacing = radius * 1.2f
                        val n = (dist / spacing).toInt()
                        for (k in 1..n) addBead(lerp(last, p, k * spacing / dist))
                    }
                }
            }
        }

        fun finish() {
            if (mode == Mode.TUBE && dirty) rebuildTube(SystemClock.uptimeMillis())
        }

        private fun addBead(p: Vector3) {
            val e = ModelEntity(sphereMesh, material)
            e.components[TransformComponent::class.java]?.setPosition(p)
            container.addChild(e)
            beads.add(e)
            lastBeadPos = p
        }

        private fun rebuildTube(now: Long) {
            lastRebuild = now
            dirty = false
            if (points.size < 2) return
            val (model, bounds) = buildTube(points, radius, tubeSides)
            try {
                val mesh = tubeMesh
                if (mesh == null) {
                    val m = MeshResource.createWithMeshModel(model, bounds, "stroke")
                    tubeMesh = m
                    tubeEntity = ModelEntity(m, material).also { container.addChild(it) }
                } else {
                    mesh.replaceWithMeshModel(model, bounds)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "tube mesh build failed", t)
                throw t
            }
        }

        fun setColor(c: Color4) {
            val m = makeMaterial(c)
            material = m
            tubeEntity?.let { e -> tubeMesh?.let { e.components.set(ModelComponent(it, m)) } }
            for (b in beads) b.components.set(ModelComponent(sphereMesh, m))
        }

        fun setOffset(y: Float) {
            container.components[TransformComponent::class.java]?.setPosition(Vector3(0f, y, 0f))
        }

        fun destroy() {
            container.removeFromParent()
            container.destroy(true)
            tubeMesh?.close()
            tubeMesh = null
            tubeEntity = null
            beads.clear()
        }
    }

    fun makeMaterial(c: Color4): Material =
        PhysicallyBasedMaterial.create().apply {
            setBaseColor(c)
            setRoughness(0.4f)
            setMetallic(0f)
            // tubes have open ends; render both sides so winding order can never hide a stroke
            setCullingMode(MaterialCullingMode.NONE)
            // emissive keeps the stroke visible even if the scene has no light
            setEmissiveColor(Color4(c.red * 0.45f, c.green * 0.45f, c.blue * 0.45f, 1f))
        }

    /** One-shot burst of small spheres flying outward (feedback "particles"). */
    fun spawnBurst(center: Vector3, color: Color4, count: Int = 14): List<Pair<ModelEntity, Vector3>> {
        val mat = makeMaterial(color)
        return (0 until count).map { i ->
            val a = i * 2.0 * Math.PI / count
            val dir = Vector3(cos(a).toFloat(), sin(a).toFloat(), ((i % 3) - 1) * 0.5f)
            val e = ModelEntity(sphereMesh, mat)
            e.components[TransformComponent::class.java]?.setPosition(center)
            root.addChild(e)
            e to dir
        }
    }

    companion object {
        private const val TAG = "SpikeDraw"

        fun distance(a: Vector3, b: Vector3): Float {
            val dx = a.x - b.x
            val dy = a.y - b.y
            val dz = a.z - b.z
            return sqrt(dx * dx + dy * dy + dz * dz)
        }

        fun lerp(a: Vector3, b: Vector3, t: Float) =
            Vector3(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t)

        private fun sub(a: Vector3, b: Vector3) = Vector3(a.x - b.x, a.y - b.y, a.z - b.z)

        private fun cross(a: Vector3, b: Vector3) =
            Vector3(a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x)

        private fun norm(a: Vector3): Vector3 {
            val l = sqrt(a.x * a.x + a.y * a.y + a.z * a.z)
            return if (l < 1e-9f) Vector3(0f, 0f, 1f) else Vector3(a.x / l, a.y / l, a.z / l)
        }

        /** Build a tube (no end caps) around the polyline; returns mesh + bounds. */
        fun buildTube(pts: List<Vector3>, r: Float, sides: Int): Pair<MeshModel, BoundingBox> {
            val n = pts.size
            val positions = ArrayList<Vector3>(n * sides)
            val normals = ArrayList<Vector3>(n * sides)
            val indices = ArrayList<Int>((n - 1) * sides * 6)
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var minZ = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE
            var maxZ = -Float.MAX_VALUE
            var prevNormal: Vector3? = null
            for (i in 0 until n) {
                val t = norm(sub(pts[min(i + 1, n - 1)], pts[max(i - 1, 0)]))
                // parallel-transport-ish frame: reuse the previous normal when possible to avoid twisting
                val ref = prevNormal ?: if (abs(t.y) < 0.9f) Vector3(0f, 1f, 0f) else Vector3(1f, 0f, 0f)
                var b = cross(t, ref)
                if (b.x * b.x + b.y * b.y + b.z * b.z < 1e-8f) b = cross(t, Vector3(0f, 0f, 1f))
                b = norm(b)
                val nrm = norm(cross(b, t))
                prevNormal = nrm
                val p = pts[i]
                for (s in 0 until sides) {
                    val a = s * 2.0 * Math.PI / sides
                    val ca = cos(a).toFloat()
                    val sa = sin(a).toFloat()
                    val dir = Vector3(nrm.x * ca + b.x * sa, nrm.y * ca + b.y * sa, nrm.z * ca + b.z * sa)
                    val v = Vector3(p.x + dir.x * r, p.y + dir.y * r, p.z + dir.z * r)
                    positions.add(v)
                    normals.add(dir)
                    minX = min(minX, v.x); minY = min(minY, v.y); minZ = min(minZ, v.z)
                    maxX = max(maxX, v.x); maxY = max(maxY, v.y); maxZ = max(maxZ, v.z)
                }
            }
            for (i in 0 until n - 1) {
                val r0 = i * sides
                val r1 = (i + 1) * sides
                for (s in 0 until sides) {
                    val s1 = (s + 1) % sides
                    // counter-clockwise seen from outside (outward face normals)
                    indices.add(r0 + s); indices.add(r1 + s1); indices.add(r1 + s)
                    indices.add(r0 + s); indices.add(r0 + s1); indices.add(r1 + s1)
                }
            }
            val center = Vector3((minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2)
            val half = Vector3((maxX - minX) / 2, (maxY - minY) / 2, (maxZ - minZ) / 2)
            return MeshModel(positions, indices, normals) to BoundingBox(center, half)
        }
    }
}
