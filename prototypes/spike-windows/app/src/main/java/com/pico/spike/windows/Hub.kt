package com.pico.spike.windows

import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Transform
import com.pico.spatial.core.math.Vector3
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val TAG = "SpikeWin"

/** Snapshot of everything we know about one window container. */
data class WinStatus(
    val label: String,
    val alive: Boolean = false,
    val form: String = "?",
    val lifecycle: String = "-",
    val focused: Boolean? = null,
    val onstage: Boolean? = null,
    val sighted: Boolean? = null,
    val lastStateEvent: String = "-",
    val sizePx: String = "-",
    val sizeDp: String = "-",
    val configDp: String = "-",
    val viewpoint: String = "-",
    val updatedAt: String = "-",
)

/** Process-wide shared state. All windows live in the same process, so a plain object works. */
object Hub {
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private val main = Handler(Looper.getMainLooper())
    private const val MAX_LOG = 500

    fun now(): String = synchronized(fmt) { fmt.format(Date()) }

    /** Newest entry last. */
    val log = mutableStateListOf<String>()

    val statuses = mutableStateMapOf<String, WinStatus>()

    fun log(src: String, msg: String) {
        val line = "${now()} [$src] $msg"
        Log.i(TAG, line)
        if (Looper.myLooper() == Looper.getMainLooper()) append(line) else main.post { append(line) }
    }

    private fun append(line: String) {
        log.add(line)
        while (log.size > MAX_LOG) log.removeAt(0)
    }

    fun update(label: String, f: (WinStatus) -> WinStatus) {
        val run = {
            val cur = statuses[label] ?: WinStatus(label)
            statuses[label] = f(cur).copy(updatedAt = now())
        }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else main.post { run() }
    }

    // ---------------------------------------------------------------- entities

    /** Root entity of the SpatialView in each window (recreated each time the window opens). */
    val roots = mutableMapOf<String, Entity>()

    /** A fixed marker sphere in each window; used for cross-window coordinate readout. */
    val markers = mutableMapOf<String, Entity>()

    /** Which window currently owns the travelling cube. */
    var cubeHome by mutableStateOf(L_A)

    /** Created lazily: Hub is first touched in Application.onCreate before the SDK is launched. */
    private var cubeOrNull: Entity? = null
    val cube: Entity
        get() = cubeOrNull ?: makeBox(0.06f, Color4(1f, 0.25f, 0.1f, 1f)).also { cubeOrNull = it }

    fun markerColor(label: String): Color4 =
        when (label) {
            L_A -> Color4(1f, 0.6f, 0.6f, 1f)
            L_B -> Color4(0.3f, 0.5f, 1f, 1f)
            L_C -> Color4(0.2f, 1f, 0.3f, 1f)
            else -> Color4(1f, 1f, 0.2f, 1f)
        }

    fun makeBox(size: Float, color: Color4): Entity =
        Entity().apply {
            val material =
                UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(color = color) }
            val mesh = MeshResource.createBox(size = Vector3(size, size, size))
            components[ModelComponent::class.java] = ModelComponent(mesh, material)
            setName("cube")
        }

    fun makeSphere(radius: Float, color: Color4, name: String): Entity =
        Entity().apply {
            val material =
                UnlitMaterial.create(BlendingMode.OPAQUE).apply { setBaseColor(color = color) }
            val mesh = MeshResource.createSphere(radius)
            components[ModelComponent::class.java] = ModelComponent(mesh, material)
            setName(name)
        }

    fun setPos(e: Entity, p: Vector3) {
        val t = e.components[TransformComponent::class.java]
        if (t != null) t.position = p
        else e.components.set(TransformComponent().apply { position = p })
    }

    /** Called from each window's SpatialView initial block. */
    fun onWindowSceneReady(label: String, root: Entity, marker: Entity) {
        roots[label] = root
        markers[label] = marker
        log(label, "SpatialView scene ready (root+marker created)")
        if (cubeHome == label) {
            try {
                cube.removeFromParent()
                root.addChild(cube)
                setPos(cube, Vector3(0.09f, 0f, 0f))
                log(label, "cube attached to this window (home)")
            } catch (t: Throwable) {
                log(label, "cube attach FAILED: $t")
            }
        }
    }

    fun onWindowSceneGone(label: String) {
        roots.remove(label)
        markers.remove(label)
        log(label, "SpatialView disposed (root/marker dropped). cubeHome=$cubeHome")
        if (cubeHome == label) {
            try {
                cube.removeFromParent()
            } catch (t: Throwable) {
                log("CUBE", "detach from closed window failed: $t")
            }
            cubeHome = "orphan(was $label)"
            log("CUBE", "cube orphaned because its window $label closed; use console 'Cube -> X'")
        }
    }

    /**
     * Reparent the cube into another window, preserving its world pose first
     * (official pattern: convertPositionTo + setParent), then snap to the window centre.
     */
    fun moveCubeTo(target: String, reason: String) {
        val dest = roots[target]
        if (dest == null) {
            log("CUBE", "move -> $target FAILED: window $target has no live SpatialView (open it first)")
            return
        }
        try {
            val src = cubeHome
            val hasParent = cube.hasParent()
            val converted: Transform? =
                if (hasParent) cube.convertTransformTo(Transform(), dest) else null
            cube.removeFromParent()
            dest.addChild(cube)
            if (converted != null) {
                cube.components.set(
                    TransformComponent().apply {
                        position = converted.position
                        quaternion = converted.quaternion
                        scaleVector = converted.scale
                    }
                )
            }
            cubeHome = target
            log(
                "CUBE",
                "moved $src -> $target ($reason). world-preserving local pos in $target = " +
                    (converted?.position?.fmt() ?: "n/a (cube had no parent)"),
            )
            main.postDelayed(
                {
                    if (cubeHome == target) {
                        setPos(cube, Vector3(-0.09f, 0f, 0f))
                        log("CUBE", "snapped into $target local (-0.09,0,0)")
                    }
                },
                1200,
            )
        } catch (t: Throwable) {
            log("CUBE", "move -> $target FAILED: $t")
        }
    }

    fun resetCube() {
        try {
            cube.removeFromParent()
        } catch (_: Throwable) {}
        cubeOrNull = null
        cube // recreate
        log("CUBE", "cube recreated (orphan, no parent)")
        val home = roots.keys.firstOrNull()
        if (home != null) {
            cubeHome = "?"
            moveCubeTo(home, "reset")
        }
    }
}

fun Vector3.fmt(): String = String.format(Locale.US, "(%.3f, %.3f, %.3f)", x, y, z)
