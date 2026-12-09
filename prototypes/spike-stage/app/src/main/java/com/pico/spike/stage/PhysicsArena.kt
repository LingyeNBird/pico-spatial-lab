package com.pico.spike.stage

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.PhysicsWorldComponent
import com.pico.spatial.core.ecs.RigidBodyComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionDetectionMode
import com.pico.spatial.core.ecs.simulation.MassProperties
import com.pico.spatial.core.ecs.simulation.RigidBodyMode
import com.pico.spatial.core.ecs.simulation.SimulationClock
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.random.Random

/**
 * A local physics world (PhysicsWorldComponent with its own SimulationClock) containing an
 * invisible static floor collider and dropped crates. Used to test SimulationClock slow motion and
 * "landing" (CollisionEvents.Enter → particle burst).
 */
class PhysicsArena(
    private val name: String,
    parent: Entity,
    floorTopY: Float,
    floorHalf: Float,
    private val crateSize: Float,
    private val dropHeight: Float,
    private val spawnCenter: Vector3,
    private val spawnHalf: Float,
) {
    private val root: Entity
    private val world: PhysicsWorldComponent
    private val floor: Entity
    private val pending = HashSet<Long>()
    private val crates = ArrayList<Entity>()
    private val rnd = Random(42)
    private val material = PhysicsMaterialResource(0.6f, 0.6f, 0.25f)
    private val crateShape = ShapeResource.createBox(Vector3(crateSize, crateSize, crateSize))
    private var dropT0 = 0L
    private val spawnFloorY: Float = floorTopY

    init {
        world =
            PhysicsWorldComponent(
                gravity = Vector3(0f, -9.81f, 0f),
                simulationClock = SimulationClock(timeSpeed = 1f),
            )
        root =
            Entity().apply {
                setName("PhysicsWorld-$name")
                components.set(TransformComponent())
                components.set(world)
            }
        parent.addChild(root)
        val th = 0.2f * maxOf(crateSize * 3f, 0.05f)
        floor =
            Entity().apply {
                setName("Floor-$name")
                components.set(
                    TransformComponent().apply { position = Vector3(spawnCenter.x, floorTopY - th / 2f, spawnCenter.z) }
                )
                components.set(
                    CollisionComponent(
                        collisionShape = listOf(ShapeResource.createBox(Vector3(floorHalf * 2f, th, floorHalf * 2f))),
                        physicsMaterial = material,
                    )
                )
            }
        root.addChild(floor)
        SpikeLog.i("PhysicsArena[$name] ready: floorY=$floorTopY crate=${"%.3f".format(crateSize)} m")
    }

    fun setTimeSpeed(s: Float) {
        guard("set SimulationClock ($name)") {
            world.simulationClock = SimulationClock(0.02f, 0.33f, s)
            // re-set so the change is pushed even if the component is copy-on-write
            root.components.set(world)
            SpikeLog.i("[$name] simulationClock now ${world.simulationClock}")
        }
    }

    fun drop(n: Int, timeSpeed: Float) {
        guard("drop crates ($name)") {
            dropT0 = System.currentTimeMillis()
            repeat(n) {
                val pos =
                    Vector3(
                        spawnCenter.x + (rnd.nextFloat() * 2f - 1f) * spawnHalf,
                        spawnFloorY + dropHeight + it * crateSize * 1.2f,
                        spawnCenter.z + (rnd.nextFloat() * 2f - 1f) * spawnHalf,
                    )
                val c =
                    SceneFactory.part(
                        root,
                        SceneFactory.crateMesh(crateSize),
                        listOf(
                            SceneFactory.Swatch.ROOF,
                            SceneFactory.Swatch.MUSTARD,
                            SceneFactory.Swatch.WALL_BLUE,
                            SceneFactory.Swatch.LEAF_LIGHT,
                        )[rnd.nextInt(4)],
                        pos,
                        euler = EulerAngles(rnd.nextFloat() * 40f, rnd.nextFloat() * 90f, rnd.nextFloat() * 40f),
                    )
                c.setName("Crate-$name")
                c.components.set(
                    CollisionComponent(collisionShape = listOf(crateShape), physicsMaterial = material)
                )
                c.components.set(
                    RigidBodyComponent().apply {
                        massProperties = MassProperties(1f, Vector3.ZERO, Vector3(0.1f, 0.1f, 0.1f), Quat.identity())
                        rigidBodyMode = RigidBodyMode.DYNAMIC
                        isAffectedByGravity = true
                        collisionDetectionMode = CollisionDetectionMode.CONTINUOUS
                    }
                )
                pending += c.id
                crates += c
            }
            SpikeLog.ok(
                "[$name] dropped $n crates from %.2f m (timeSpeed=$timeSpeed; real-time free fall ≈ %.2f s)"
                    .format(dropHeight, kotlin.math.sqrt(2f * dropHeight / 9.81f))
            )
            // keep the arena bounded
            while (crates.size > 60) {
                val old = crates.removeAt(0)
                pending -= old.id
                guard("destroy old crate") { if (old.valid) old.destroy(true) }
            }
        }
    }

    /** First CollisionEvents.Enter of a crate = landing → dust burst. */
    fun onCollision(a: Entity?, b: Entity?) {
        val crate = listOfNotNull(a, b).firstOrNull { it.id in pending } ?: return
        pending -= crate.id
        val dt = (System.currentTimeMillis() - dropT0) / 1000f
        val p = crate.components.get<TransformComponent>()?.position ?: return
        SpikeLog.i("[$name] crate landed (CollisionEvents.Enter) %.2f s after drop".format(dt))
        Particles.dustBurst(root, Vector3(p.x, spawnFloorY + crateSize * 0.1f, p.z), crateSize * 1.2f, count = 40, tag = "crate@$name")
    }
}
