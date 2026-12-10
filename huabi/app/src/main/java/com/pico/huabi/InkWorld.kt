package com.pico.huabi

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Color4
import kotlin.random.Random

/**
 * The deep ink-wash landscape behind the frame (portal world, local coords = rig coords):
 * x right, y up (y = 0 is the ROOM floor), z toward the user; the painting plane is z = 0 and the
 * inner ground sits at y = [Painting.SILL]. Everything is Unlit; "fog" = colour lerp toward paper by distance.
 * Elements: paper sky with 烘云托月 moon, 4 layers of rounded ink mountains, mist bands, a pale path,
 * pines and three 牌坊 gates (strong parallax cues), a dark cave at the far end where 妖 come from.
 */
object InkWorld {
    val PAPER: Color4 = Geo.hex("#ECE6D6")
    val INK: Color4 = Geo.hex("#1A1918")
    val VERMILION: Color4 = Geo.hex("#C8341E")

    /** Colour of ink [c] seen at distance [d] in a world [depth] deep. */
    fun fog(c: Color4, d: Float, depth: Float, k: Float = 0.92f): Color4 = Geo.lerp(c, PAPER, (d / (depth + 6f)) * k)

    var moonInfo = ""
        private set

    fun build(world: Entity, depth: Float) {
        val D = depth.coerceIn(8f, 60f)
        val g = Painting.SILL
        val far = D + 6f
        val rnd = Random(7)
        val s = D / 32f // layout scale relative to the default 32 m world

        // ---------------- sky: paper with a faint wash toward the top
        val skyW = far * 6f
        val bands = listOf("#EFEADD", "#E9E3D4", "#E0DACB", "#D6D0C1")
        val bandH = far * 0.8f
        bands.forEachIndexed { i, c ->
            Geo.model(world, "sky$i", Geo.plane(skyW, bandH), Geo.unlit(c), v3(0f, g - 2f + bandH * (i + 0.5f), -far - 1f))
        }

        // ---------------- moon (烘云托月: grey cloud wash around a pale disc)
        val moonR = (0.045f * D).coerceAtLeast(0.5f)
        val mx = 0.1f * D
        val my = g + 0.5f + 0.075f * D
        val mz = -far + 0.5f
        moon = floatArrayOf(mx, my, mz, moonR)
        Geo.model(world, "moonWash2", Geo.plane(moonR * 5f, moonR * 5f, moonR * 2.5f), Geo.unlit("#CFC9BB"), v3(mx, my, mz))
        Geo.model(world, "moonWash1", Geo.plane(moonR * 3.2f, moonR * 3.2f, moonR * 1.6f), Geo.unlit("#B9B3A6"), v3(mx, my, mz + 0.05f))
        Geo.model(world, "moon", Geo.plane(moonR * 2f, moonR * 2f, moonR), Geo.unlit("#FBF9F2"), v3(mx, my, mz + 0.1f))
        moonInfo = "月亮 @ (%.1f, %.1f, %.1f) 半径 %.1f m".format(mx, my, mz, moonR)

        // ---------------- ground strips (fogged), slightly darker near
        var z0 = 0f
        var i = 0
        while (z0 > -far) {
            val len = if (z0 > -6f) 2f else 5f
            val zc = z0 - len / 2f
            val w = 4f + (-zc) * 2.6f
            val c = fog(Geo.hex("#B4AE9F"), -zc, D, 1.0f)
            Geo.model(world, "ground$i", Geo.box(w, 0.02f, len + 0.05f), Geo.unlit(c), v3(0f, g - 0.011f, zc))
            z0 -= len
            i++
        }
        // pale path to the far cave
        val pathLen = 0.82f * D
        Geo.model(world, "path", Geo.box(1.25f, 0.01f, pathLen), Geo.unlit("#D9D3C4"), v3(0f, g - 0.002f, -pathLen / 2f))
        // ink dots along the path edges (dry-brush texture)
        for (k in 0 until 26) {
            val z = -0.8f - k * (pathLen / 26f)
            val side = if (k % 2 == 0) -1f else 1f
            val c = fog(INK, -z, D, 0.85f)
            Geo.model(world, "pathDot$k", Geo.unitSphere, Geo.unlit(c), v3(side * (0.7f + rnd.nextFloat() * 0.25f), g, z), scale = v3(0.18f + rnd.nextFloat() * 0.2f, 0.05f, 0.12f))
        }

        // ---------------- mountains: rounded ink peaks in 4 layers
        data class Layer(val z: Float, val color: String, val hMin: Float, val hMax: Float, val xMin: Float, val xMax: Float, val n: Int)
        val layers =
            listOf(
                Layer(-0.27f * D, "#2B2A28", 2.5f * s + 1f, 4.5f * s + 1f, 2.2f, 4.8f * s + 1f, 3),
                Layer(-0.5f * D, "#55534E", 4f * s + 1f, 8f * s + 1f, 3f * s, 9f * s, 4),
                Layer(-0.78f * D, "#86827A", 7f * s + 1f, 12f * s + 1f, 4f * s, 15f * s, 5),
                Layer(-D - 1f, "#ADA89D", 6f * s + 1f, 11f * s + 1f, 5f * s, 22f * s, 6),
            )
        layers.forEachIndexed { li, L ->
            for (k in 0 until L.n) {
                val side = if (k % 2 == 0) -1f else 1f
                val h = L.hMin + rnd.nextFloat() * (L.hMax - L.hMin)
                val w = h * (0.45f + rnd.nextFloat() * 0.35f)
                val z = L.z - rnd.nextFloat() * 2f
                // keep the sight line to the moon clear (it is the 观深 test)
                val x = avoidMoon(side * (L.xMin + rnd.nextFloat() * (L.xMax - L.xMin)), z, w * 0.75f)
                val base = fog(Geo.hex(L.color), -z, D, 0.55f)
                Geo.model(world, "mtn$li-$k", Geo.unitSphere, Geo.unlit(base), v3(x, g, z), scale = v3(w, h * 2f, w * 0.8f))
                // darker ridge stroke + lighter shoulder give a brushed silhouette
                val ridge = Geo.lerp(base, INK, 0.25f)
                Geo.model(world, "mtnR$li-$k", Geo.unitSphere, Geo.unlit(ridge), v3(x - side * w * 0.12f, g, z + 0.3f), scale = v3(w * 0.35f, h * 1.75f, w * 0.3f))
                val sh = Geo.lerp(base, PAPER, 0.25f)
                Geo.model(world, "mtnS$li-$k", Geo.unitSphere, Geo.unlit(sh), v3(x + side * w * 0.38f, g, z + 0.2f), scale = v3(w * 0.7f, h * 1.1f, w * 0.5f))
            }
            // mist band in front of the layer's feet
            val mistZ = L.z + 1.2f
            val mw = 12f + (-mistZ) * 3f
            Geo.model(world, "mist$li", Geo.plane(mw, 1.2f + li * 0.3f), Geo.mist(PAPER, 0.62f), v3(0f, g + 0.3f + li * 0.1f, mistZ))
        }

        // ---------------- pines along the path
        val pineZs = listOf(-2.6f, -4.2f, -7.5f, -10.5f, -15f, -19f).filter { it > -0.75f * D }
        pineZs.forEachIndexed { k, z ->
            val side = if (k % 2 == 0) -1f else 1f
            val h = 1f + 0.15f * k
            val x = avoidMoon(side * (1.35f + 0.4f * (k % 3)), z, h * 1.4f)
            pine(world, "pine$k", x, g, z, h, D)
        }

        // ---------------- 牌坊 gates
        listOf(0.19f, 0.4f, 0.62f).forEachIndexed { k, f ->
            val z = -f * D
            if (z > -D + 3f) gate(world, "gate$k", z, g, D, plaque = k == 0)
        }

        // ---------------- the cave at the far end of the path (yao come out of it)
        val cz = -Painting.spawnZ(D) - 0.6f
        val cave = fog(INK, -cz, D, 0.5f)
        Geo.model(world, "caveRock", Geo.unitSphere, Geo.unlit(fog(Geo.hex("#3A3835"), -cz, D, 0.5f)), v3(0f, g, cz - 0.4f), scale = v3(4.2f, 3.2f, 1.6f))
        Geo.model(world, "caveMouth", Geo.unitSphere, Geo.unlit(cave), v3(0f, g, cz + 0.2f), scale = v3(1.8f, 2.6f, 0.6f))
    }

    /** (x, y, z, r) of the moon in rig coords. */
    private var moon = floatArrayOf(0f, 0f, -30f, 1f)

    /**
     * Shift an object at depth [z] with half-width [halfW] sideways so it does not cover the line of sight from
     * the default eye (0, 1.6, +2) to the moon. Objects on the far side of the moon are pushed outward.
     */
    private fun avoidMoon(x: Float, z: Float, halfW: Float): Float {
        val (mx, _, mz, r) = moon.let { listOf(it[0], it[1], it[2], it[3]) }
        val eyeZ = 2f
        val k = (eyeZ - z) / (eyeZ - mz)
        if (k <= 0f || k >= 1f) return x
        val lx = mx * k
        val lr = r * k + 0.6f
        if (x + halfW < lx - lr || x - halfW > lx + lr) return x
        return if (x >= lx) lx + lr + halfW else lx - lr - halfW
    }

    private fun pine(world: Entity, name: String, x: Float, g: Float, z: Float, h: Float, D: Float) {
        val c = fog(INK, -z, D, 0.8f)
        Geo.model(world, "$name-trunk", Geo.cylinder(1f, 0.5f), Geo.unlit(c), v3(x, g + h * 1.1f, z), scale = v3(0.12f, h * 2.2f, 0.12f), euler = com.pico.spatial.core.math.EulerAngles(0f, 0f, if (x < 0) 4f else -4f))
        val leaf = Geo.lerp(c, Geo.hex("#2F3A33"), 0.2f)
        for (k in 0 until 3) {
            val y = g + h * (1.3f + k * 0.45f)
            val w = h * (1.3f - k * 0.3f)
            val off = (if (k % 2 == 0) 0.25f else -0.2f) * h
            Geo.model(world, "$name-leaf$k", Geo.unitSphere, Geo.unlit(leaf), v3(x + off, y, z), scale = v3(w, 0.22f * h, w * 0.7f))
        }
    }

    private fun gate(world: Entity, name: String, z: Float, g: Float, D: Float, plaque: Boolean) {
        val c = fog(INK, -z, D, 0.75f)
        val m = Geo.unlit(c)
        val ph = 3.0f
        Geo.model(world, "$name-L", Geo.box(0.22f, ph, 0.22f), m, v3(-1.3f, g + ph / 2f, z))
        Geo.model(world, "$name-R", Geo.box(0.22f, ph, 0.22f), m, v3(1.3f, g + ph / 2f, z))
        Geo.model(world, "$name-beam", Geo.box(3.2f, 0.22f, 0.3f), m, v3(0f, g + ph - 0.25f, z))
        Geo.model(world, "$name-beam2", Geo.box(2.8f, 0.14f, 0.22f), m, v3(0f, g + ph - 0.75f, z))
        Geo.model(world, "$name-roof", Geo.box(3.9f, 0.14f, 0.8f), m, v3(0f, g + ph + 0.02f, z))
        Geo.model(world, "$name-roofL", Geo.box(0.6f, 0.1f, 0.8f), m, v3(-2.05f, g + ph + 0.12f, z), euler = com.pico.spatial.core.math.EulerAngles(0f, 0f, 18f))
        Geo.model(world, "$name-roofR", Geo.box(0.6f, 0.1f, 0.8f), m, v3(2.05f, g + ph + 0.12f, z), euler = com.pico.spatial.core.math.EulerAngles(0f, 0f, -18f))
        if (plaque) Geo.model(world, "$name-plaque", Geo.box(0.62f, 0.34f, 0.05f), Geo.unlit(fog(VERMILION, -z, D, 0.5f)), v3(0f, g + ph - 0.5f, z + 0.14f))
    }
}
