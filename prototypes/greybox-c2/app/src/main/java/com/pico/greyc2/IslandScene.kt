package com.pico.greyc2

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** 岛 Volume（0.30 m 立方）：程序化小岛 + 半透明天穹 + 天穹上"这座岛看到的太阳"。i = 0 牛郎岛，1 织女岛。 */
@Composable
fun IslandContent(i: Int) {
    val scene = remember(i) { IslandScene(i) }
    DisposableEffect(i) {
        Hub.setIslOpen(i, true)
        GLog.i("${Hub.ISL_CN[i]} Volume 已打开")
        onDispose { scene.dispose() }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ -> scene.build(content) }
}

/** Mutable colour used for smoothing. */
class Rgba(var r: Float, var g: Float, var b: Float, var a: Float) {
    fun set(c: Color4, alpha: Float) {
        r = c.red
        g = c.green
        b = c.blue
        a = alpha
    }

    fun approach(c: Color4, alpha: Float, k: Float) {
        r += (c.red - r) * k
        g += (c.green - g) * k
        b += (c.blue - b) * k
        a += (alpha - a) * k
    }

    fun c4() = Color4(r, g, b, a)

    fun dist(o: Rgba) = abs(r - o.r) + abs(g - o.g) + abs(b - o.b) + abs(a - o.a)

    fun copy() = Rgba(r, g, b, a)
}

private class Caster(var bx: Double, var bz: Double, val h: Double, val w: Double, val e: Entity, val owner: Entity?)

class IslandScene(val i: Int) {
    private val subs = ArrayList<Cancellable>()
    private var root: Entity? = null
    private val O = C.O_LOCAL
    private val oy = O.y.toFloat()

    private var lightE: Entity? = null
    private var light: DirectionalLightComponent? = null
    private var domeMat: UnlitMaterial? = null
    private var stars: Entity? = null
    private var disc: Entity? = null
    private var discMat: UnlitMaterial? = null
    private var halo: Entity? = null
    private var haloMat: UnlitMaterial? = null
    private val casters = ArrayList<Caster>()
    private var shadowMat: UnlitMaterial? = null
    private val stalks = ArrayList<Entity>()
    private var riceMat: PhysicallyBasedMaterial? = null
    private var rice: Entity? = null
    private var barn: Entity? = null
    private val pebbleMat = arrayOfNulls<UnlitMaterial>(3)
    private var pepper: Entity? = null
    private var pepperMat: PhysicallyBasedMaterial? = null
    private var pepperString: Entity? = null
    private var brocade: Entity? = null
    private val stripE = ArrayList<Entity>()
    private val stripMat = ArrayList<PhysicallyBasedMaterial>()
    private var guardMat: UnlitMaterial? = null
    private var person: Entity? = null
    private var body: Entity? = null
    private val hands = arrayOfNulls<Entity>(2)
    private var bubble: Entity? = null
    private val wishIcon = arrayOfNulls<Entity>(4)
    private var danger: Entity? = null
    private var bridge: Entity? = null
    private val planks = ArrayList<Entity>()
    private val rails = arrayOfNulls<Entity>(2)
    private val magpies = ArrayList<Entity>()
    private var lanterns: Entity? = null
    private val lanternE = ArrayList<Entity>()

    private var lightBroken = false
    private val sky = Rgba(0f, 0f, 0f, 0.5f)
    private val shownSky = Rgba(-1f, -1f, -1f, -1f)
    private val lightCol = Rgba(1f, 1f, 1f, 0f)
    private var lightI = 200f
    private var t = 0.0
    private var personPos = Vec3.ZERO
    private var homePos = Vec3.ZERO
    private val shown = HashMap<String, Any>()

    private val STRIP_COLS = listOf("#E53935", "#FB8C00", "#FDD835", "#43A047", "#1E88E5")

    fun build(content: SpatialViewContent) {
        guard("build island $i") {
            val r = Geo.group("IslandRoot$i")
            content.addEntity(r)
            root = r
            buildLight(r)
            buildLand(r)
            buildDome(r)
            if (i == 0) {
                buildRice(r)
                buildPepper(r)
            } else buildBrocade(r)
            buildPebbles(r)
            buildPerson(r)
            buildBridge(r)
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        Game.frame(i, ev.deltaTime)
                        tick(ev.deltaTime.toDouble().coerceIn(0.0, 0.1))
                    } catch (t: Throwable) {
                        GLog.e("island $i tick", t)
                    }
                }
            Hub.islandRoot[i] = r
            GLog.ok("${Hub.ISL_CN[i]} 场景就绪")
            Game.onIslandBuilt(i)
        }
    }

    // ------------------------------------------------------------------ build

    private fun v(x: Double, y: Double, z: Double) = Vector3(x.toFloat(), y.toFloat(), z.toFloat())

    private fun buildLight(r: Entity) {
        val l = Geo.group("Light$i")
        val c = DirectionalLightComponent(Color4.WHITE, 200f, false)
        l.components.set(c)
        r.addChild(l)
        lightE = l
        light = c
    }

    private fun buildLand(r: Entity) {
        Geo.model(r, "Land", Geo.cylinder(0.014f, C.LAND_R.toFloat()), Geo.pbr(if (i == 0) "#7DB35A" else "#8DBF7A"), Vector3(0f, oy - 0.007f, 0f))
        Geo.model(r, "Rock", Geo.cone(0.08f, 0.085f), Geo.pbr("#8C7B6B"), Vector3(0f, oy - 0.014f - 0.04f, 0f), EulerAngles(180f, 0f, 0f))
        shadowMat = Geo.mist(Geo.hex("#000000"), 0.38f).also { it.toGlobal() }
        // house
        val hx = -0.032
        val hz = -0.03
        Geo.model(r, "HouseWall", Geo.box(0.032f, 0.024f, 0.026f), Geo.pbr("#E8DCC0"), v(hx, O.y + 0.012, hz))
        Geo.model(r, "HouseRoof", Geo.box(0.024f, 0.024f, 0.03f), Geo.pbr("#8A4B3A"), v(hx, O.y + 0.025, hz), EulerAngles(0f, 0f, 45f))
        caster(r, hx, hz, 0.04, 0.032)
        // trees
        val trees = if (i == 0) listOf(0.055 to -0.035, 0.02 to -0.065, -0.07 to 0.01) else listOf(-0.05 to 0.04, 0.06 to 0.03, -0.065 to -0.035)
        for ((k, p) in trees.withIndex()) {
            val (x, z) = p
            Geo.model(r, "Trunk$k", Geo.cylinder(0.018f, 0.003f), Geo.pbr("#6B4A2E"), v(x, O.y + 0.009, z))
            Geo.model(r, "Leaf$k", Geo.cone(0.036f, 0.014f), Geo.pbr("#2F7D3A"), v(x, O.y + 0.036, z))
            caster(r, x, z, 0.054, 0.02)
        }
    }

    private fun caster(r: Entity, x: Double, z: Double, h: Double, w: Double, owner: Entity? = null): Caster? {
        val m = shadowMat ?: return null
        val e = Geo.model(r, "Shadow${casters.size}", Geo.unitBox, m, v(x, O.y + 0.0012, z))
        e.enabled = false
        return Caster(x, z, h, w, e, owner).also { casters += it }
    }

    private var personCaster: Caster? = null

    private fun buildDome(r: Entity) {
        val dm = Geo.mist(Geo.hex("#0E1640"), 0.5f).also { it.toGlobal() }
        domeMat = dm
        Geo.model(r, "Dome", Geo.sphere(C.DOME_R.toFloat()), dm, Vector3(0f, oy, 0f))
        // horizon ring
        val ringMat = Geo.unlit("#DDE6F0")
        val n = 48
        val rr = 0.121
        for (k in 0 until n) {
            val a = 2 * PI * k / n
            Geo.model(r, "Ring$k", Geo.box(0.0018f, 0.0018f, (2 * PI * rr / n * 0.55).toFloat()), ringMat, v(rr * sin(a), O.y, rr * cos(a)), EulerAngles(0f, Math.toDegrees(a).toFloat() + 90f, 0f))
        }
        // stars
        val s = Geo.group("Stars")
        r.addChild(s)
        val rnd = Random(7 + i)
        val starMat = Geo.unlit("#FFFFFF")
        for (k in 0 until 30) {
            val az = rnd.nextDouble() * 2 * PI
            val el = rad(12.0 + rnd.nextDouble() * 70)
            Geo.model(s, "Star$k", Geo.sphere(if (k % 5 == 0) 0.0022f else 0.0015f), starMat, v(0.121 * cos(el) * sin(az), O.y + 0.121 * sin(el), 0.121 * cos(el) * cos(az)))
        }
        stars = s
        // the sun this island sees
        val dmat = Geo.unlitOwn(Geo.hex("#FFF6D0")).also { it.toGlobal() }
        discMat = dmat
        disc = Geo.model(r, "Disc", Geo.sphere(0.5f), dmat, Vector3(0f, 0.1f, 0f)).also { it.enabled = false }
        val hm = Geo.mist(Geo.hex("#FFE080"), 0.35f).also { it.toGlobal() }
        haloMat = hm
        halo = Geo.model(r, "DiscHalo", Geo.sphere(0.5f), hm, Vector3(0f, 0.1f, 0f)).also { it.enabled = false }
        // danger latitude (1-2 hint for 织女岛): sun above this line is what hurts the brocade
        if (i == 1) {
            val g = Geo.group("Danger")
            r.addChild(g)
            val dmat2 = Geo.unlit("#FF5252")
            val el = rad(C.TH.eDay)
            for (k in 0 until 32) {
                val a = 2 * PI * k / 32
                Geo.model(g, "D$k", Geo.sphere(0.0022f), dmat2, v(0.121 * cos(el) * sin(a), O.y + 0.121 * sin(el), 0.121 * cos(el) * cos(a)))
            }
            g.enabled = false
            danger = g
        }
    }

    private fun buildRice(r: Entity) {
        val g = Geo.group("Rice", v(0.03, O.y, 0.04))
        r.addChild(g)
        Geo.model(g, "Soil", Geo.box(0.05f, 0.003f, 0.036f), Geo.pbr("#6B4A2E"), Vector3(0f, 0.0015f, 0f))
        val m = PhysicallyBasedMaterial.create(com.pico.spatial.core.ecs.resource.BlendingMode.OPAQUE).apply {
            setBaseColor(Geo.hex("#5FBF3F"))
            setRoughness(0.8f)
            setMetallic(0f)
        }
        m.toGlobal()
        riceMat = m
        for (a in 0..3) for (b in 0..2) {
            stalks += Geo.model(g, "Stalk$a$b", Geo.unitBox, m, v(-0.018 + a * 0.012, 0.006, -0.011 + b * 0.011), scale = Vector3(0.003f, 0.006f, 0.003f))
        }
        rice = g
        val bn = Geo.group("Barn", v(-0.055, O.y, 0.035))
        r.addChild(bn)
        Geo.model(bn, "BarnWall", Geo.box(0.026f, 0.022f, 0.022f), Geo.pbr("#B23A2A"), Vector3(0f, 0.011f, 0f))
        Geo.model(bn, "BarnRoof", Geo.box(0.02f, 0.02f, 0.026f), Geo.pbr("#5A3020"), Vector3(0f, 0.022f, 0f), EulerAngles(0f, 0f, 45f))
        bn.enabled = false
        barn = bn
    }

    private fun buildPepper(r: Entity) {
        val g = Geo.group("Pepper", v(0.05, O.y, -0.005))
        r.addChild(g)
        Geo.model(g, "Stand", Geo.box(0.004f, 0.012f, 0.004f), Geo.pbr("#6B4A2E"), Vector3(0f, 0.006f, 0f))
        Geo.model(g, "Tray", Geo.box(0.036f, 0.003f, 0.028f), Geo.pbr("#C8A060"), Vector3(0f, 0.0135f, 0f))
        val m = PhysicallyBasedMaterial.create(com.pico.spatial.core.ecs.resource.BlendingMode.OPAQUE).apply {
            setBaseColor(Geo.hex("#3C8C3C"))
            setRoughness(0.5f)
            setMetallic(0f)
        }
        m.toGlobal()
        pepperMat = m
        for (k in 0 until 6) {
            val x = -0.012 + (k % 3) * 0.012
            val z = if (k < 3) -0.006 else 0.006
            Geo.model(g, "P$k", Geo.cone(0.012f, 0.0035f), m, v(x, 0.021, z), EulerAngles(if (k % 2 == 0) 70f else -70f, 0f, 0f))
        }
        val s = Geo.group("PepperString", Vector3(0f, 0f, 0f))
        g.addChild(s)
        Geo.model(s, "Cord", Geo.cylinder(0.04f, 0.0008f), Geo.unlit("#A08050"), Vector3(0.022f, 0.035f, 0f))
        for (k in 0 until 5) Geo.model(s, "SP$k", Geo.cone(0.008f, 0.003f), Geo.pbr("#E02020", 0.4f), Vector3(0.022f, 0.02f + k * 0.007f, 0.002f), EulerAngles(180f, 0f, 0f))
        s.enabled = false
        pepperString = s
        g.enabled = false
        pepper = g
        caster(r, 0.05, -0.005, 0.03, 0.03, g)
    }

    private fun buildBrocade(r: Entity) {
        val g = Geo.group("Brocade", v(0.035, O.y, -0.01))
        r.addChild(g)
        val wood = Geo.pbr("#7A5230")
        Geo.model(g, "PostL", Geo.cylinder(0.044f, 0.0018f), wood, Vector3(-0.027f, 0.022f, 0f))
        Geo.model(g, "PostR", Geo.cylinder(0.044f, 0.0018f), wood, Vector3(0.027f, 0.022f, 0f))
        Geo.model(g, "Bar", Geo.box(0.058f, 0.003f, 0.003f), wood, Vector3(0f, 0.043f, 0f))
        for ((k, c) in STRIP_COLS.withIndex()) {
            val m = PhysicallyBasedMaterial.create(com.pico.spatial.core.ecs.resource.BlendingMode.OPAQUE).apply {
                setBaseColor(Geo.hex(c))
                setRoughness(0.6f)
                setMetallic(0f)
            }
            m.toGlobal()
            stripMat += m
            stripE += Geo.model(g, "Strip$k", Geo.box(0.0095f, 0.03f, 0.0015f), m, Vector3(-0.02f + k * 0.01f, 0.0265f, 0f))
        }
        // guard icon: "日 + 斜杠"
        val icon = Geo.group("Guard", Vector3(0f, 0.058f, 0.002f))
        g.addChild(icon)
        val gm = Geo.unlitOwn(Geo.hex("#FFC400")).also { it.toGlobal() }
        guardMat = gm
        Geo.model(icon, "GuardSun", Geo.cylinder(0.0015f, 0.007f), gm, Vector3.ZERO, EulerAngles(90f, 0f, 0f))
        Geo.model(icon, "GuardSlash", Geo.box(0.02f, 0.0026f, 0.0024f), Geo.unlit("#D32F2F"), Vector3(0f, 0f, 0.0015f), EulerAngles(0f, 0f, -45f))
        brocade = g
        caster(r, 0.035, -0.01, 0.045, 0.058)
    }

    private fun buildPebbles(r: Entity) {
        for (k in 0..2) {
            val m = Geo.unlitOwn(Geo.hex("#6E6E6E")).also { it.toGlobal() }
            pebbleMat[k] = m
            Geo.model(r, "Pebble$k", Geo.sphere(0.0055f), m, v(-0.025 + k * 0.025, O.y + 0.003, 0.082))
        }
    }

    private fun buildPerson(r: Entity) {
        homePos = if (i == 0) Vec3(-0.005, O.y, 0.015) else Vec3(-0.012, O.y, 0.03)
        personPos = homePos
        val p = Geo.group("Person", homePos.v3())
        r.addChild(p)
        val b = Geo.group("Body")
        p.addChild(b)
        val col = if (i == 0) "#3A6FD8" else "#E05A9A"
        Geo.model(b, "Torso", Geo.cylinder(0.026f, 0.007f), Geo.pbr(col), Vector3(0f, 0.013f, 0f))
        Geo.model(b, "Head", Geo.sphere(0.0085f), Geo.pbr("#F2D2B0"), Vector3(0f, 0.0345f, 0f))
        Geo.model(b, "Hair", Geo.sphere(0.0072f), Geo.pbr("#222222"), Vector3(0f, 0.038f, -0.003f))
        Geo.model(b, "Nose", Geo.sphere(0.0022f), Geo.pbr("#E0B090"), Vector3(0f, 0.034f, 0.0085f))
        for (k in 0..1) hands[k] = Geo.model(b, "Hand$k", Geo.sphere(0.003f), Geo.pbr("#F2D2B0"), Vector3(if (k == 0) -0.0095f else 0.0095f, 0.018f, 0.003f))
        body = b
        person = p
        personCaster = caster(r, homePos.x, homePos.z, 0.045, 0.016)
        // wish bubble (child of the person group, does not turn with the body)
        val bb = Geo.group("Bubble", Vector3(0f, 0.065f, 0f))
        p.addChild(bb)
        Geo.model(bb, "BubbleGlass", Geo.sphere(0.02f), Geo.mist(Geo.hex("#FFFFFF"), 0.22f).also { it.toGlobal() }, Vector3.ZERO)
        Geo.model(bb, "BubbleTail", Geo.sphere(0.004f), Geo.mist(Geo.hex("#FFFFFF"), 0.3f).also { it.toGlobal() }, Vector3(0f, -0.025f, 0f))
        // 1: 三颗稻穗 + 三个点
        val w1 = Geo.group("Wish1")
        bb.addChild(w1)
        for (k in 0..2) {
            Geo.model(w1, "Ear$k", Geo.cylinder(0.014f, 0.0024f), Geo.unlit("#E8C040"), Vector3(-0.007f + k * 0.007f, 0.003f, 0f), EulerAngles(0f, 0f, (k - 1) * 12f))
            Geo.model(w1, "Dot$k", Geo.sphere(0.0017f), Geo.unlit("#FFFFFF"), Vector3(-0.006f + k * 0.006f, -0.009f, 0.002f))
        }
        // 2: 红辣椒 + 太阳
        val w2 = Geo.group("Wish2")
        bb.addChild(w2)
        Geo.model(w2, "Chili", Geo.cone(0.018f, 0.0045f), Geo.unlit("#E02020"), Vector3(-0.003f, -0.002f, 0f), EulerAngles(0f, 0f, 160f))
        Geo.model(w2, "ChiliStem", Geo.cylinder(0.004f, 0.0015f), Geo.unlit("#2E7D32"), Vector3(-0.0055f, -0.0115f, 0f), EulerAngles(0f, 0f, 160f))
        Geo.model(w2, "Sun", Geo.sphere(0.0055f), Geo.unlit("#FFC400"), Vector3(0.008f, 0.008f, 0f))
        // 3: 喜鹊
        val w3 = Geo.group("Wish3")
        bb.addChild(w3)
        Geo.model(w3, "BirdBody", Geo.sphere(0.006f), Geo.unlit("#151515"), Vector3.ZERO, scale = Vector3(1.4f, 1f, 1f))
        Geo.model(w3, "BirdBelly", Geo.sphere(0.004f), Geo.unlit("#FFFFFF"), Vector3(0.001f, -0.002f, 0.003f))
        Geo.model(w3, "BirdTail", Geo.box(0.012f, 0.002f, 0.004f), Geo.unlit("#1A2A6A"), Vector3(-0.01f, 0.002f, 0f), EulerAngles(0f, 0f, 20f))
        Geo.model(w3, "BirdHead", Geo.sphere(0.0035f), Geo.unlit("#151515"), Vector3(0.008f, 0.004f, 0f))
        wishIcon[1] = w1
        wishIcon[2] = w2
        wishIcon[3] = w3
        for (w in listOf(w1, w2, w3)) w.enabled = false
        bubble = bb
    }

    private fun buildBridge(r: Entity) {
        val g = Geo.group("Bridge", v(0.0, O.y + 0.003, 0.0))
        r.addChild(g)
        val wood = Geo.pbr("#B07A40")
        for (k in 0 until 10) planks += Geo.model(g, "Plank$k", Geo.box(0.024f, 0.003f, 0.0045f), wood, Vector3(0f, 0f, 0.1f))
        for (k in 0..1) rails[k] = Geo.model(g, "Rail$k", Geo.unitBox, Geo.pbr("#8A5A2A"), Vector3(0f, 0.006f, 0.1f))
        for (k in 0 until 4) {
            val b = Geo.group("Magpie$k")
            g.addChild(b)
            Geo.model(b, "MB", Geo.sphere(0.0045f), Geo.unlit("#151515"), Vector3.ZERO, scale = Vector3(1f, 1f, 1.5f))
            Geo.model(b, "MW", Geo.box(0.016f, 0.0015f, 0.005f), Geo.unlit("#F5F5F5"), Vector3(0f, 0.002f, 0f))
            b.enabled = false
            magpies += b
        }
        g.enabled = false
        bridge = g
        val l = Geo.group("Lanterns")
        r.addChild(l)
        val lm = Geo.unlit("#FFA040")
        for (k in 0..2) lanternE += Geo.model(l, "Lantern$k", Geo.box(0.008f, 0.01f, 0.008f), lm, Vector3(0f, 0f, 0f))
        l.enabled = false
        lanterns = l
    }

    // ------------------------------------------------------------------ per frame

    private fun <T : Any> changed(key: String, v: T): Boolean {
        if (shown[key] == v) return false
        shown[key] = v
        return true
    }

    private fun setOn(e: Entity?, on: Boolean) {
        if (e != null && e.enabled != on) e.enabled = on
    }

    private fun tick(dt: Double) {
        t += dt
        val vw = Game.isl[i]
        val s = vw.sky
        val band = if (s.has) s.band else Band.NIGHT

        // ---- sky colour (smoothed)
        val (hex, op) =
            when (band) {
                Band.NIGHT -> "#0E1640" to 0.55f
                Band.DUSK -> "#FF8A3D" to 0.32f
                Band.DAY -> "#9FD4FF" to 0.20f
                Band.NOON -> "#FFE070" to 0.30f
            }
        var target = Geo.hex(hex)
        var targetOp = op
        if (vw.sinceRewind < 0.6) {
            val k = (1 - vw.sinceRewind / 0.6).toFloat()
            target = Geo.lerp(target, Geo.hex("#FFFFFF"), k * 0.8f)
            targetOp = op + (0.6f - op) * k
        }
        val fade = Exp.skyFade
        val k = if (fade <= 0.01f) 1f else (1f - exp(-dt / (fade / 3.0))).toFloat()
        sky.approach(target, targetOp, k)
        if (sky.dist(shownSky) > 0.004f) {
            domeMat?.let { m ->
                guard("dome colour") {
                    m.setBaseColor(sky.c4())
                    m.setOpacity(sky.a)
                }
            }
            shownSky.r = sky.r
            shownSky.g = sky.g
            shownSky.b = sky.b
            shownSky.a = sky.a
        }
        setOn(stars, band == Band.NIGHT)

        // ---- light
        val (lhex, li) =
            when (band) {
                Band.NIGHT -> "#6A7DFF" to 120f
                Band.DUSK -> "#FFB070" to 900f
                Band.DAY -> "#FFFFFF" to 2400f
                Band.NOON -> "#FFF2C0" to 3600f
            }
        lightCol.approach(Geo.hex(lhex), 1f, k)
        lightI += (li - lightI) * k
        if (!lightBroken) light?.let { lc ->
            val ok = guard("改光照（之后不再尝试）") {
                lc.color = Color4(lightCol.r, lightCol.g, lightCol.b, 1f)
                lc.intensity = lightI
                true
            }
            if (ok == null) lightBroken = true
        }
        lightE?.let { le ->
            val dir = if (s.has) s.v.norm() else Vec3(0.3, 0.6, 0.5).norm()
            // keep the light at least 8° above the horizon so the island is lit from the side, not from below
            val h = sqrt(dir.x * dir.x + dir.z * dir.z).coerceAtLeast(1e-6)
            val minE = rad(8.0)
            val e = max(kotlin.math.asin(dir.y.coerceIn(-1.0, 1.0)), minE)
            val toSun = Vec3(dir.x / h * cos(e), sin(e), dir.z / h * cos(e))
            val f = if (Exp.flipLight) toSun else toSun * -1.0
            Geo.setQuat(le, Geo.lookAlong(f))
        }

        // ---- the sun this island sees
        val showDisc = Exp.discs && s.discVisible
        setOn(disc, showDisc)
        setOn(halo, showDisc)
        if (showDisc) {
            val p = discPos(s.v)
            val rr = discRadius(s.dist).toFloat()
            disc?.let {
                Geo.setPos(it, p.v3())
                Geo.setScale(it, rr * 2f)
            }
            halo?.let {
                Geo.setPos(it, p.v3())
                Geo.setScale(it, rr * 3.6f * (1f + 0.08f * sin(t * 4).toFloat()))
            }
            if (changed("discBand", band)) {
                val c = when (band) {
                    Band.NOON -> "#FFD000"
                    Band.DAY -> "#FFF6D0"
                    else -> "#FF9040"
                }
                guard("disc colour") {
                    discMat?.setBaseColor(Geo.hex(c))
                    haloMat?.setBaseColor(Geo.hex(c, 0.35f))
                }
            }
        }

        // ---- shadows (self-computed, R6: 直射且 e > 0)
        val shadowOn = Exp.shadows && s.has && s.dist != Dist.OUT && s.e > 0.5
        val sh = Vec3(-s.v.x, 0.0, -s.v.z).norm()
        for (c in casters) {
            var len = if (shadowOn) shadowLen(c.h, s.e) else 0.0
            if (len > 0) {
                // keep the tip on the land disc
                val bs = c.bx * sh.x + c.bz * sh.z
                val bb = c.bx * c.bx + c.bz * c.bz
                val R = C.LAND_R + 0.004
                val disc2 = bs * bs - (bb - R * R)
                if (disc2 > 0) len = min(len, -bs + sqrt(disc2))
            }
            val on = len > 0.003 && (c.owner?.enabled ?: true)
            setOn(c.e, on)
            if (on) {
                Geo.setPos(c.e, (c.bx + sh.x * len / 2).toFloat(), (O.y + 0.0012).toFloat(), (c.bz + sh.z * len / 2).toFloat())
                Geo.setQuat(c.e, Geo.yaw(Math.toDegrees(atan2(sh.x, sh.z))))
                Geo.setScale(c.e, c.w.toFloat(), 0.0008f, len.toFloat())
            }
        }

        // ---- days (pebbles) + rice
        val lit = min(vw.days, 3)
        if (changed("pebbles", lit)) for (k in 0..2) guard("pebble") { pebbleMat[k]?.setBaseColor(Geo.hex(if (k < lit) "#FFE36B" else "#6E6E6E")) }
        if (i == 0) {
            setOn(rice, vw.showRice)
            val stage = vw.riceStage
            if (changed("rice", stage)) {
                val h = floatArrayOf(0.006f, 0.012f, 0.018f, 0.026f)[stage]
                for (e in stalks) {
                    val p = Geo.tf(e)?.position ?: continue
                    Geo.setPos(e, p.x, h / 2f, p.z)
                    Geo.setScale(e, 0.003f, h, 0.003f)
                }
                guard("rice colour") { riceMat?.setBaseColor(Geo.hex(if (stage >= 3) "#E8C040" else "#5FBF3F")) }
            }
            setOn(barn, vw.ripe)
            setOn(pepper, vw.showPepper)
            if (vw.showPepper) {
                val f = (vw.pepperFrac * 20).toInt()
                if (changed("pepper", f)) guard("pepper colour") { pepperMat?.setBaseColor(Geo.lerp(Geo.hex("#3C8C3C"), Geo.hex("#E02020"), f / 20f)) }
                setOn(pepperString, vw.pepperDone)
            }
        } else {
            val tier = if (vw.broken) C.BROCADE_TIERS else vw.tier
            if (changed("tier", tier)) {
                for ((k, m) in stripMat.withIndex()) {
                    val c = if (tier >= C.BROCADE_TIERS) Geo.hex("#8E8E8E") else Geo.lerp(Geo.hex(STRIP_COLS[k]), Geo.hex("#EDEDED"), tier / 3f * 0.9f)
                    guard("strip") { m.setBaseColor(c) }
                }
                for ((k, e) in stripE.withIndex()) {
                    Geo.setEuler(e, 0f, 0f, if (tier >= C.BROCADE_TIERS) (if (k % 2 == 0) 25f else -18f) else 0f)
                }
            }
            val hot = vw.guardOn && s.bask
            val pulse = hot && (t * 6).toInt() % 2 == 0
            if (changed("guard", pulse)) guard("guard icon") { guardMat?.setBaseColor(Geo.hex(if (pulse) "#FF3030" else "#FFC400")) }
            setOn(danger, vw.dangerRing)
        }

        // ---- person: look at the sun (or at the other island on 七夕); cover face when the brocade is being burnt
        val p = person
        val b = body
        if (p != null && b != null) {
            val other = vw.other
            val faceAz =
                when {
                    vw.night42 && other != null -> azimuth(other)
                    s.has && s.e > -12 -> s.az
                    else -> 0.0
                }
            Geo.setQuat(b, Geo.yaw(faceAz))
            val covering = vw.guardOn && (s.bask || vw.broken)
            for (k in 0..1) {
                val hx = if (k == 0) -1f else 1f
                hands[k]?.let { h -> if (covering) Geo.setPos(h, 0.004f * hx, 0.034f, 0.0095f) else Geo.setPos(h, 0.0095f * hx, 0.018f, 0.003f) }
            }
            // shake when broken, hop when a wish comes true
            val hop = if (vw.wishDone) abs(sin(t * 9)).toFloat() * 0.006f else 0f
            val shake = if (vw.broken) (sin(t * 40) * 0.0025).toFloat() else 0f
            // 4-2: walk to the bridge tip once the two have met
            var target = homePos
            var u: Vec3? = null
            var lmax = 0.0
            if (vw.night42 && other != null && other.len() > 1e-6) {
                u = other.norm()
                lmax = exitDist(u!!) - 0.005
                if (vw.met) target = O + u!! * (lmax - 0.012) + Vec3(0.0, 0.003, 0.0)
            }
            personPos = personPos + (target - personPos) * min(1.0, dt * 1.5)
            Geo.setPos(p, (personPos.x + shake).toFloat(), personPos.y.toFloat() + hop, personPos.z.toFloat())
            personCaster?.let {
                it.bx = personPos.x
                it.bz = personPos.z
            }
            // wish bubble
            val wish = vw.wish
            for (w in 1..3) setOn(wishIcon[w], wish == w)
            setOn(bubble, wish != 0 && !vw.wishDone)
            bubble?.let { Geo.setPos(it, 0f, 0.065f + 0.002f * sin(t * 2).toFloat(), 0f) }

            // ---- bridge
            val showBridge = vw.night42 && u != null && vw.bridgeFrac > 0.001
            setOn(bridge, showBridge)
            setOn(lanterns, vw.met)
            if (showBridge) {
                val br = bridge!!
                Geo.setQuat(br, Geo.zTo(u!!))
                val L0 = C.LAND_R
                val span = (lmax - L0) * vw.bridgeFrac
                val n = planks.size
                for ((k, pk) in planks.withIndex()) {
                    val z = L0 + (k + 0.5) * (lmax - L0) / n
                    val on = z <= L0 + span + 1e-4
                    setOn(pk, on)
                    if (on) Geo.setPos(pk, 0f, 0f, z.toFloat())
                }
                for (k in 0..1) rails[k]?.let { rl ->
                    setOn(rl, span > 0.004)
                    Geo.setPos(rl, if (k == 0) -0.011f else 0.011f, 0.005f, (L0 + span / 2).toFloat())
                    Geo.setScale(rl, 0.0015f, 0.0015f, span.toFloat().coerceAtLeast(0.001f))
                }
                val birds = vw.bridgeFrac >= 0.999
                for ((k, m) in magpies.withIndex()) {
                    setOn(m, birds)
                    if (birds) {
                        val ph = t * 2.2 + k * PI / 2
                        Geo.setPos(m, (0.014 * cos(ph)).toFloat(), (0.022 + 0.004 * sin(2 * ph)).toFloat(), (lmax - 0.018 + 0.01 * sin(ph)).toFloat())
                    }
                }
            }
            if (vw.met) lanterns?.let { l ->
                val up = min(0.075, 0.012 * vw.sinceMet)
                Geo.setPos(l, 0f, (O.y + 0.03 + up).toFloat(), 0f)
                for ((kk, c) in lanternE.withIndex()) {
                    val a = kk * 2.1 + t * 0.3
                    Geo.setPos(c, (0.03 * cos(a)).toFloat(), (kk * 0.008).toFloat(), (0.03 * sin(a)).toFloat())
                }
            }
        }
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        Hub.islandRoot[i] = null
        root = null
        Game.clearFps(i)
        Hub.setIslOpen(i, false)
        GLog.i("${Hub.ISL_CN[i]} Volume 已关闭")
    }

    @Suppress("unused")
    private fun mat(m: Material) = m
}
