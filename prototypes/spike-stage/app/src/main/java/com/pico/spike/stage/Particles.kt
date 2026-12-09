package com.pico.spike.stage

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ParticleComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.particle.ParticleBlendingMode
import com.pico.spatial.core.ecs.particle.ParticleColorGradient
import com.pico.spatial.core.ecs.particle.ParticleColorVaryingProperty
import com.pico.spatial.core.ecs.particle.ParticleEmitterShape
import com.pico.spatial.core.ecs.particle.ParticleEmitterShapeType
import com.pico.spatial.core.ecs.particle.ParticleFloatProperty
import com.pico.spatial.core.ecs.particle.ParticleFloatVaryingProperty
import com.pico.spatial.core.ecs.particle.ParticleIntVaryingProperty
import com.pico.spatial.core.ecs.particle.ParticlePropertyType
import com.pico.spatial.core.ecs.particle.ParticleVaryingPropertyType
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Code-created one-shot "dust puff" (6.2.8+/6.3 ParticleComponent API, no Editor bundle). */
object Particles {

    /**
     * Spawns a one-shot burst under [parent] at local [pos]. [s] = size factor in meters of the
     * parent space (1 = real-world 1:1, ~0.01 inside the miniature).
     */
    fun dustBurst(parent: Entity, pos: Vector3, s: Float, count: Int = 140, tag: String) {
        guard("particle burst ($tag)") {
            val pc =
                ParticleComponent().apply {
                    isEmitting = true
                    isLoop = false
                    emissionDuration = ParticleFloatProperty(ParticlePropertyType.CONSTANT, 0.6f, 0f)
                    // no continuous emission; one burst only
                    birthRateFull =
                        ParticleFloatVaryingProperty(ParticleVaryingPropertyType.CONSTANT, 0f, 0f)
                    mainBurstCount =
                        ParticleIntVaryingProperty(
                            ParticleVaryingPropertyType.RANDOM,
                            (count * 0.8f).toInt(),
                            count,
                        )
                    mainBurstTime = -1f
                    mainBurstCycles = 1
                    mainBurstInterval = 1f
                    mainBurstStartTime = 0f
                    mainBurstProbability = 1f
                    maxParticleCount = count * 2
                    emitterShape =
                        ParticleEmitterShape(
                            type = ParticleEmitterShapeType.SPHERE,
                            size = Vector3(1.2f * s, 0.2f * s, 1.2f * s),
                        )
                    mainSimulation.apply {
                        startColor =
                            ParticleColorVaryingProperty(
                                ParticleVaryingPropertyType.RANDOM,
                                Color4.fromSRGBHex("#EADBB8"),
                                Color4.fromSRGBHex("#C9B58E"),
                            )
                        startSize =
                            ParticleFloatVaryingProperty(
                                ParticleVaryingPropertyType.RANDOM,
                                0.10f * s,
                                0.28f * s,
                            )
                        startSpeed =
                            ParticleFloatVaryingProperty(
                                ParticleVaryingPropertyType.RANDOM,
                                0.6f * s,
                                1.8f * s,
                            )
                        lifetime =
                            ParticleFloatVaryingProperty(
                                ParticleVaryingPropertyType.RANDOM,
                                0.9f,
                                1.8f,
                            )
                        emitSpreadingAngle = 75f
                        isMotionEnabled = true
                        acceleration = Vector3(0f, -0.9f * s, 0f)
                        isColorGradientEnabled = true
                        colorGradient =
                            ParticleColorGradient(
                                startColor = Color4(1f, 1f, 1f, 0.9f),
                                endColor = Color4(1f, 1f, 1f, 0f),
                            )
                        material.blendingMode = ParticleBlendingMode.ALPHA
                    }
                }
            val e =
                Entity().apply {
                    setName("DustBurst-$tag")
                    components.set(TransformComponent().apply { position = pos })
                    components.set(pc)
                }
            parent.addChild(e)
            SpikeLog.ok("Particle burst spawned ($tag) at ${pos.fmt()} size×$s, ~$count particles")
            Spike.scope.launch {
                delay(4000)
                guard("destroy burst") { if (e.valid) e.destroy(true) }
            }
        }
    }
}
