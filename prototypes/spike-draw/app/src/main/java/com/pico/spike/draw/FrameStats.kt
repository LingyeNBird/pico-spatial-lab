package com.pico.spike.draw

import android.view.Choreographer
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System
import java.util.concurrent.atomic.AtomicInteger

/**
 * Two frame-rate estimates:
 *  - ui  : Android Choreographer vsync callbacks on the main thread (UI / Compose thread).
 *  - ecs : number of System.update() calls of the Spatial ECS scene (engine simulation tick).
 * Both are counted continuously and sampled once per second by the UI.
 */
object FrameStats {
    val ecsTicks = AtomicInteger()
    val uiTicks = AtomicInteger()
    /** raw SceneUpdateContext.deltaTime (unit not documented; displayed as-is) */
    @Volatile var lastEcsDeltaRaw = 0f

    class CounterSystem : System() {
        override fun update(context: SceneUpdateContext) {
            ecsTicks.incrementAndGet()
            lastEcsDeltaRaw = context.deltaTime
        }
    }

    private var running = false
    private val callback =
        object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running) return
                uiTicks.incrementAndGet()
                Choreographer.getInstance().postFrameCallback(this)
            }
        }

    fun startUi() {
        if (running) return
        running = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stopUi() {
        running = false
    }
}
