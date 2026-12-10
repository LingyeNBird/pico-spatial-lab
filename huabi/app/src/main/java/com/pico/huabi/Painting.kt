@file:OptIn(ExperimentalSpatialApi::class)

package com.pico.huabi

import com.pico.spatial.core.annotation.ExperimentalSpatialApi
import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.HoverEffectComponent
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.PortalComponent
import com.pico.spatial.core.ecs.PortalWorldComponent
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.PortalMaterial
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.math.Color3
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.atan2
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The hanging scroll in the room (Mixed Stage) and everything attached to it. All positions are in RIG
 * coordinates: origin on the room floor right under the painting centre, painting plane z = 0 facing +Z
 * (toward the user), y up.
 *
 * Hierarchy: anchor → rig (placement from Settings) → { paper (shakes) → { door(portal), world, frame…, cover,
 * roller, dots }, room (yao that left the painting), lantern, fx }.
 */
object Painting {
    const val OW = 1.4f // opening width
    const val OH = 1.1f // opening height
    const val SILL = 0.8f // bottom edge of the opening = inner ground height
    const val TOP = SILL + OH
    const val CY = SILL + OH / 2f
    const val ROLLER_REST = SILL - 0.19f
    val LANTERN = V(0.72f, 0f, 1.15f)

    fun spawnZ(depth: Float) = (0.68f * depth).coerceIn(7f, 24f)

    var rig: Entity? = null
        private set
    var paper: Entity? = null
        private set
    var door: Entity? = null
        private set
    var world: Entity? = null
        private set
    var room: Entity? = null
        private set
    var fxRoot: Entity? = null
        private set
    var roller: Entity? = null
        private set
    private var rollerSpin: Entity? = null
    private var cover: Entity? = null
    private var stamp: Entity? = null
    private var crack: Entity? = null
    private val dotsOn = ArrayList<Entity>()
    private val flames = ArrayList<Entity>()
    private var lanternBody: Entity? = null
    private var lanternDim: Entity? = null
    var paperEmitter: Entity? = null
        private set
    var lanternEmitter: Entity? = null
        private set
    var roomEmitter: Entity? = null
        private set
    var banner: Entity? = null

    var builtDepth = 0f
        private set

    private val rnd = Random(3)
    private var shakeAmt = 0f
    private var still = false

    fun build(anchor: Entity) {
        val r = Geo.group("Rig")
        anchor.addChild(r)
        rig = r
        applyPlacement()

        val p = Geo.group("Paper")
        r.addChild(p)
        paper = p

        // ---- portal world + door (siblings, like spike-portal)
        val w = Geo.group("InkWorld")
        w.components.set(PortalWorldComponent())
        p.addChild(w)
        world = w
        InkWorld.build(w, Settings.depth)
        builtDepth = Settings.depth
        HLog.i("水墨世界：深 %.0f m，${InkWorld.moonInfo}".format(Settings.depth))

        val d = Geo.group("Door", v3(0f, CY, 0f))
        d.components.set(ModelComponent(Geo.plane(OW, OH), PortalMaterial()))
        // (targetEntity, enable, doubleSide, allowClipping, allowEntityCrossing)
        d.components.set(PortalComponent(w, true, false, true, true))
        p.addChild(d)
        door = d
        d.components.get<PortalComponent>()?.let { pc -> guard("panelColor(experimental)") { pc.panelColor = Color3(0.925f, 0.902f, 0.84f) } }

        buildFrame(p)
        buildRoller(p)
        buildCover(p)
        buildDots(p)

        val rm = Geo.group("Room")
        r.addChild(rm)
        room = rm
        val fx = Geo.group("Fx")
        r.addChild(fx)
        fxRoot = fx
        buildLantern(r)

        paperEmitter = Geo.group("PaperEmitter", v3(0f, CY, 0.05f)).also { p.addChild(it); Sfx.makeEmitter(it) }
        lanternEmitter = Geo.group("LanternEmitter", v3(LANTERN.x, 0.9f, LANTERN.z)).also { r.addChild(it); Sfx.makeEmitter(it) }
        roomEmitter = Geo.group("RoomEmitter", v3(0f, 0.3f, 0.6f)).also { r.addChild(it); Sfx.makeEmitter(it) }

        setCover(0f)
        setRoller(ROLLER_REST, 0f)
        setPressure(0)
        setFlames(3)
        HLog.ok("画轴已挂：开口 ${OW}×${OH} m，下沿 ${SILL} m；位置 (%.2f, %.2f, %.2f) 缩放 %.2f".format(Settings.rigX, Settings.rigY, Settings.rigZ, Settings.rigScale))
    }

    fun clear() {
        rig = null; paper = null; door = null; world = null; room = null; fxRoot = null; roller = null; rollerSpin = null
        cover = null; stamp = null; crack = null; lanternBody = null; lanternDim = null
        paperEmitter = null; lanternEmitter = null; roomEmitter = null; banner = null
        dotsOn.clear(); flames.clear()
        lastPressure = -1
        still = false
    }

    /** Rebuild the ink world with a new depth (观深). Yao inside must be cleared by the caller first. */
    fun rebuildWorld(depth: Float) {
        val p = paper ?: return
        val old = world ?: return
        val dr = door ?: return
        guard("rebuildWorld") {
            val w = Geo.group("InkWorld")
            w.components.set(PortalWorldComponent())
            p.addChild(w)
            InkWorld.build(w, depth)
            dr.components.get<PortalComponent>()?.targetEntity = w
            Geo.destroy(old)
            world = w
            builtDepth = depth
            HLog.ok("水墨世界重建：深 %.0f m，${InkWorld.moonInfo}".format(depth))
        }
    }

    fun applyPlacement() {
        val r = rig ?: return
        Geo.tf(r)?.apply {
            position = v3(Settings.rigX, Settings.rigY, Settings.rigZ)
            eulerAngles = EulerAngles(0f, Settings.rigYaw, 0f)
            scaleVector = Vector3(Settings.rigScale)
        }
    }

    // ------------------------------------------------------------------ frame & mounting (装裱)

    private fun buildFrame(p: Entity) {
        val silk = Geo.unlit("#E2D9C3")
        val silkDark = Geo.unlit("#CBBFA3")
        val brocade = Geo.unlit("#3A4441")
        val wood = Geo.unlit("#2A211B")
        val side = 0.13f
        val topH = 0.38f
        val botH = 0.17f
        val th = 0.012f
        val zc = -th / 2f + 0.001f
        // mounting (4 pieces around the opening, NOTHING behind the opening)
        Geo.model(p, "MountTop", Geo.box(OW + 2 * side, topH, th), silk, v3(0f, TOP + topH / 2f, zc))
        Geo.model(p, "MountBot", Geo.box(OW + 2 * side, botH, th), silk, v3(0f, SILL - botH / 2f, zc))
        Geo.model(p, "MountL", Geo.box(side, OH, th), silk, v3(-OW / 2f - side / 2f, CY, zc))
        Geo.model(p, "MountR", Geo.box(side, OH, th), silk, v3(OW / 2f + side / 2f, CY, zc))
        // darker silk band on the 天头 + two 惊燕 ribbons
        Geo.model(p, "MountTopBand", Geo.box(OW + 2 * side, 0.09f, th), silkDark, v3(0f, TOP + topH - 0.05f, zc + 0.002f))
        Geo.model(p, "Ribbon1", Geo.box(0.035f, topH - 0.06f, 0.004f), silkDark, v3(-0.2f, TOP + topH / 2f - 0.02f, 0.004f))
        Geo.model(p, "Ribbon2", Geo.box(0.035f, topH - 0.06f, 0.004f), silkDark, v3(0.2f, TOP + topH / 2f - 0.02f, 0.004f))
        // brocade inner border (绫)
        val b = 0.028f
        Geo.model(p, "BrocT", Geo.box(OW + 2 * b, b, 0.014f), brocade, v3(0f, TOP + b / 2f, 0.002f))
        Geo.model(p, "BrocB", Geo.box(OW + 2 * b, b, 0.014f), brocade, v3(0f, SILL - b / 2f, 0.002f))
        Geo.model(p, "BrocL", Geo.box(b, OH, 0.014f), brocade, v3(-OW / 2f - b / 2f, CY, 0.002f))
        Geo.model(p, "BrocR", Geo.box(b, OH, 0.014f), brocade, v3(OW / 2f + b / 2f, CY, 0.002f))
        // top rod (天杆) + hanging cord to a nail
        val rodY = TOP + topH + 0.02f
        Geo.model(p, "TopRod", Geo.box(OW + 2 * side + 0.06f, 0.035f, 0.035f), wood, v3(0f, rodY, 0.006f))
        val nail = v3(0f, rodY + 0.32f, 0.006f)
        for (sgn in listOf(-1f, 1f)) {
            val ax = sgn * (OW / 2f - 0.1f)
            val dx = nail.x - ax
            val dy = nail.y - rodY
            val len = sqrt(dx * dx + dy * dy)
            val ang = Math.toDegrees(atan2(-dx, dy).toDouble()).toFloat()
            Geo.model(p, "Cord$sgn", Geo.box(0.008f, len, 0.008f), wood, v3((ax + nail.x) / 2f, (rodY + nail.y) / 2f, 0.006f), euler = EulerAngles(0f, 0f, ang))
        }
        Geo.model(p, "Nail", Geo.sphere(0.018f), wood, nail)
    }

    private fun buildRoller(p: Entity) {
        val g = Geo.group("Roller", v3(0f, ROLLER_REST, 0.035f))
        p.addChild(g)
        val spin = Geo.group("RollerSpin")
        g.addChild(spin)
        val len = OW + 0.32f
        Geo.model(spin, "RollerRod", Geo.cylinder(len, 0.032f), Geo.unlit("#2E241D"), Vector3.ZERO, euler = EulerAngles(0f, 0f, 90f))
        // a light stripe so the spin is visible
        Geo.model(spin, "RollerStripe", Geo.box(len - 0.02f, 0.012f, 0.012f), Geo.unlit("#6B5A48"), v3(0f, 0.027f, 0f))
        for (sgn in listOf(-1f, 1f)) {
            Geo.model(g, "Knob$sgn", Geo.cylinder(0.08f, 0.045f), Geo.unlit("#EFE8D8"), v3(sgn * (len / 2f + 0.04f), 0f, 0f), euler = EulerAngles(0f, 0f, 90f))
            Geo.model(g, "KnobCap$sgn", Geo.cylinder(0.015f, 0.047f), Geo.unlit("#2E241D"), v3(sgn * (len / 2f + 0.085f), 0f, 0f), euler = EulerAngles(0f, 0f, 90f))
        }
        // generous hit box: tap / drag the roller to roll the scroll
        g.components.set(CollisionComponent(listOf(ShapeResource.createBox(Vector3(len + 0.3f, 0.2f, 0.2f))), PhysicsMaterialResource()))
        g.components.set(InteractableComponent())
        guard("Roller HoverEffect") { g.components.set(HoverEffectComponent()) }
        roller = g
        rollerSpin = spin
    }

    private fun buildCover(p: Entity) {
        // blank paper that "rolls up" over the opening, in FRONT of the portal plane
        val c = Geo.model(p, "Cover", Geo.plane(OW + 0.01f, OH), Geo.unlit("#E7DFCB"), v3(0f, CY, 0.008f))
        cover = c
        // 朱印 on the sealed paper: vermilion square, inner paper square, small vermilion mark
        val st = Geo.group("Stamp", v3(0.34f, CY + 0.18f, 0.012f))
        p.addChild(st)
        Geo.model(st, "StampOuter", Geo.plane(0.24f, 0.24f, 0.02f), Geo.unlit(InkWorld.VERMILION), Vector3.ZERO)
        Geo.model(st, "StampInner", Geo.plane(0.19f, 0.19f, 0.01f), Geo.unlit("#E7DFCB"), v3(0f, 0f, 0.002f))
        Geo.model(st, "StampMark1", Geo.plane(0.13f, 0.035f), Geo.unlit(InkWorld.VERMILION), v3(0f, 0.04f, 0.004f))
        Geo.model(st, "StampMark2", Geo.plane(0.035f, 0.13f), Geo.unlit(InkWorld.VERMILION), v3(0f, -0.005f, 0.004f))
        Geo.model(st, "StampMark3", Geo.plane(0.13f, 0.035f), Geo.unlit(InkWorld.VERMILION), v3(0f, -0.05f, 0.004f))
        st.enabled = false
        stamp = st
        // tear (burst): ink-black zigzag
        val cr = Geo.group("Crack", v3(0f, CY, 0.012f))
        p.addChild(cr)
        var x = -0.55f
        var y = 0.1f
        var k = 0
        while (x < 0.55f) {
            val nx = x + 0.12f + rnd.nextFloat() * 0.08f
            val ny = (rnd.nextFloat() - 0.5f) * 0.3f
            val dx = nx - x
            val dy = ny - y
            val len = sqrt(dx * dx + dy * dy)
            val ang = Math.toDegrees(atan2(dy, dx).toDouble()).toFloat()
            Geo.model(cr, "Crack$k", Geo.plane(len + 0.01f, 0.025f), Geo.unlit(InkWorld.INK), v3((x + nx) / 2f, (y + ny) / 2f, 0f), euler = EulerAngles(0f, 0f, ang))
            x = nx
            y = ny
            k++
        }
        cr.enabled = false
        crack = cr
    }

    private fun buildDots(p: Entity) {
        // 5-slot pressure gauge on the 天头: how many 妖 are inside the painting
        for (i in 0 until 5) {
            val x = (i - 2) * 0.12f
            Geo.model(p, "DotOff$i", Geo.plane(0.07f, 0.07f, 0.035f), Geo.unlit("#A39C8D"), v3(x, TOP + 0.17f, 0.004f))
            dotsOn += Geo.model(p, "DotOn$i", Geo.plane(0.08f, 0.08f, 0.04f), Geo.unlit(InkWorld.VERMILION), v3(x, TOP + 0.17f, 0.007f))
        }
    }

    private fun buildLantern(r: Entity) {
        val l = Geo.group("Lantern", v3(LANTERN.x, 0f, LANTERN.z))
        r.addChild(l)
        val ink = Geo.unlit("#211E1B")
        Geo.model(l, "LBase", Geo.cylinder(0.03f, 0.13f), ink, v3(0f, 0.015f, 0f))
        Geo.model(l, "LPole", Geo.cylinder(0.82f, 0.014f), ink, v3(0f, 0.41f, 0f))
        Geo.model(l, "LCapB", Geo.cylinder(0.03f, 0.07f), ink, v3(0f, 0.74f, 0f))
        lanternBody = Geo.model(l, "LBody", Geo.unitSphere, Geo.unlit(InkWorld.VERMILION), v3(0f, 0.86f, 0f), scale = v3(0.22f, 0.25f, 0.22f))
        lanternDim = Geo.model(l, "LBodyDim", Geo.unitSphere, Geo.unlit("#5E2A20"), v3(0f, 0.86f, 0f), scale = v3(0.22f, 0.25f, 0.22f)).also { it.enabled = false }
        // vertical ribs
        for (k in 0 until 4) Geo.model(l, "LRib$k", Geo.unitSphere, ink, v3(0f, 0.86f, 0f), scale = v3(0.225f, 0.252f, 0.012f), euler = EulerAngles(0f, k * 45f, 0f))
        Geo.model(l, "LCapT", Geo.cylinder(0.03f, 0.07f), ink, v3(0f, 0.985f, 0f))
        Geo.model(l, "LTassel", Geo.box(0.012f, 0.12f, 0.012f), Geo.unlit(InkWorld.VERMILION), v3(0f, 0.66f, 0f))
        // 3 soul flames = lives
        for (k in 0 until 3) {
            val f = Geo.group("Flame$k", v3((k - 1) * 0.055f, 1.04f, 0f))
            l.addChild(f)
            Geo.model(f, "FlameOuter$k", Geo.unitSphere, Geo.unlit("#F2A541"), Vector3.ZERO, scale = v3(0.045f, 0.075f, 0.045f))
            Geo.model(f, "FlameCore$k", Geo.unitSphere, Geo.unlit("#FFF1C2"), v3(0f, -0.008f, 0.004f), scale = v3(0.022f, 0.04f, 0.022f))
            flames += f
        }
    }

    // ------------------------------------------------------------------ runtime setters

    /** Cover the opening from the bottom up to [topY] (rig y). ≤ SILL → hidden. */
    fun setCover(frac: Float) {
        val c = cover ?: return
        val f = frac.coerceIn(0f, 1f)
        if (f < 0.01f) {
            c.enabled = false
            return
        }
        c.enabled = true
        Geo.tf(c)?.apply {
            position = v3(0f, SILL + OH * f / 2f, 0.008f)
            scaleVector = v3(1f, f, 1f)
        }
    }

    fun setRoller(y: Float, spinDeg: Float) {
        roller?.let { Geo.setPos(it, 0f, y, 0.035f) }
        rollerSpin?.let { Geo.setEuler(it, spinDeg, 0f, 0f) }
    }

    fun showStamp(on: Boolean) {
        stamp?.enabled = on
    }

    fun showCrack(on: Boolean) {
        crack?.enabled = on
    }

    private var lastPressure = -1

    fun setPressure(n: Int) {
        if (n == lastPressure) return
        lastPressure = n
        dotsOn.forEachIndexed { i, e -> e.enabled = i < n }
    }

    fun setFlames(n: Int) {
        flames.forEachIndexed { i, e -> e.enabled = i < n }
        lanternBody?.enabled = n > 0
        lanternDim?.enabled = n <= 0
    }

    /** Called every frame: painting trembles when it is full of 妖 (0 = still). */
    fun shake(amount: Float, time: Float) {
        val p = paper ?: return
        shakeAmt += (amount - shakeAmt) * 0.2f
        if (shakeAmt < 0.0005f) {
            if (!still) {
                Geo.setPos(p, 0f, 0f, 0f)
                Geo.setScale(p, 1f)
                still = true
            }
            return
        }
        still = false
        val a = shakeAmt
        Geo.setPos(p, (rnd.nextFloat() - 0.5f) * a, (rnd.nextFloat() - 0.5f) * a, 0f)
        // the paper "breathes" (bulge) a little
        val s = 1f + a * 1.5f * (0.5f + 0.5f * kotlin.math.sin(time * 9f))
        Geo.setScale(p, s, s, 1f)
    }

    /** Convert a delta given in the SpatialView root frame into rig-local metres. */
    fun deltaToRig(root: Entity, dx: Float, dy: Float, dz: Float): V {
        val r = rig ?: return V(dx, dy, dz)
        val a = r.convertPositionFrom(v3(dx, dy, dz), root)
        val o = r.convertPositionFrom(Vector3.ZERO, root)
        return V(a.x - o.x, a.y - o.y, a.z - o.z)
    }
}
