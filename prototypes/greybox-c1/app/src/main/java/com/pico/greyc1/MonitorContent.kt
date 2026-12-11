package com.pico.greyc1

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.event.SceneEvents
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter

private const val ATT_TOP = "MonTop"
private const val ATT_STAMP = "MonStamp"
private const val ATT_PVW = "MonPvw"

/** 监视器 Volume：大画面 PGM（在播）+ 小画面 PVW（另一台）。捏 PVW = 切播。 */
@Composable
fun MonitorContent() {
    val context = LocalContext.current
    val converter = LocalPhysicalLengthConverter.current
    // make 460 dp of attachment content ≈ 0.46 m wide whatever the dp→m factor is
    val attK = (0.46f / converter.dpToLength(460.dp, LengthUnit.Meters)).coerceIn(0.05f, 20f)
    DisposableEffect(Unit) {
        Hub.ui { Hub.monOpen = true }
        GLog.i("监视器 Volume 已打开（附件缩放 %.3f）".format(attK))
        onDispose { MonitorScene.dispose() }
    }
    SpatialView(
        modifier =
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectSpatialTapGesture(context, TargetEntity.any { e -> (guard("n") { e.getName() } ?: "") == "PVWHit" }) { _ ->
                    Hub.tapPvw()
                }
            },
        attachments = {
            AttachmentPanel(ATT_TOP) { TopBar() }
            AttachmentPanel(ATT_STAMP) { Stamp() }
            AttachmentPanel(ATT_PVW) { PvwLabel() }
        },
    ) { content, attachments ->
        MonitorScene.build(content)
        for ((id, pos) in listOf(ATT_TOP to Vector3(-0.105f, 0.15f, 0.005f), ATT_STAMP to Vector3(-0.105f, -0.02f, 0.012f), ATT_PVW to Vector3(0.245f, -0.055f, 0.005f))) {
            guard("attachment $id") {
                val e = attachments.entity(id)
                if (e == null) GLog.w("监视器附件 $id 不可用")
                else {
                    MonitorScene.root?.addChild(e) ?: content.addEntity(e)
                    Geo.setPos(e, pos.x, pos.y, pos.z)
                    Geo.setScale(e, attK)
                }
            }
        }
    }
}

@Composable
private fun TopBar() {
    Box(modifier = Modifier.width(460.dp), contentAlignment = Alignment.CenterStart) {
        Text(
            Hub.onAirText,
            color = Color(0xFFFF3B30),
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.background(Color(0xCC000000), RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun Stamp() {
    Column(modifier = Modifier.width(460.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        val s = Hub.stamp
        if (s.isNotEmpty()) {
            val c = when {
                s.startsWith("NG") -> Color(0xFFE53935)
                s.startsWith("吻") -> Color(0xFFFF6FA0)
                else -> Color(0xFF43A047)
            }
            Text(s, color = c, fontSize = 64.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(Color(0xD9FFFFFF), RoundedCornerShape(14.dp)).padding(horizontal = 24.dp, vertical = 4.dp))
        }
        if (Hub.lookHint) {
            Text("▼ 看片场：它正沿着黄线飞过去", color = Color(0xFFFFE14D), fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.background(Color(0xCC000000), RoundedCornerShape(10.dp)).padding(horizontal = 14.dp, vertical = 6.dp))
        }
    }
}

@Composable
private fun PvwLabel() {
    Box(modifier = Modifier.width(200.dp), contentAlignment = Alignment.Center) {
        if (Hub.pvwText.isNotEmpty()) {
            Text(Hub.pvwText, color = Color(0xFFE6E6E6), fontSize = 13.sp, modifier = Modifier.background(Color(0xCC000000), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
        }
    }
}

object MonitorScene {
    private val subs = ArrayList<Cancellable>()
    var root: Entity? = null
    private val feeds = arrayOfNulls<Entity>(3)
    private var shownPgm = -9
    private var shownPvw = -9
    private var shownFlip = -1
    private var darkPlane: Entity? = null
    private var pvwFrame: Entity? = null
    private var pvwFrameMat: UnlitMaterial? = null
    private var pvwHit: Entity? = null
    private var placeholder: Entity? = null
    private var fps = 0.0

    private val PGM = Vector3(-0.105f, -0.02f, 0f)
    private val PVW = Vector3(0.245f, 0.03f, 0f)
    private const val PVW_SCALE = 0.4f

    fun build(content: SpatialViewContent) {
        guard("build monitor") {
            val r = Geo.group("MonRoot")
            content.addEntity(r)
            root = r
            Geo.model(r, "MonBack", Geo.box(0.72f, 0.33f, 0.02f), Geo.unlit("#1C1C20"), Vector3(0f, 0f, -0.02f))
            Geo.model(r, "PgmFrame", Geo.box(0.494f, 0.284f, 0.006f), Geo.unlit("#C62828"), Vector3(PGM.x, PGM.y, -0.006f))
            val fm = Geo.unlitOwn(Geo.hex("#3DBE6A")).also { it.toGlobal() }
            pvwFrameMat = fm
            pvwFrame = Geo.model(r, "PvwFrame", Geo.box(0.202f, 0.118f, 0.006f), fm, Vector3(PVW.x, PVW.y, -0.006f))
            placeholder = Geo.model(r, "NoSignal", Geo.plane(0.48f, 0.27f), Geo.unlit("#3A3A40"), Vector3(PGM.x, PGM.y, 0.0005f))
            val dark = Geo.model(r, "Darken", Geo.plane(0.48f, 0.27f), Geo.mist(Geo.hex("#000000"), 0.6f).also { it.toGlobal() }, Vector3(PGM.x, PGM.y, 0.004f))
            dark.enabled = false
            darkPlane = dark
            val hit = Geo.group("PVWHit", Vector3(PVW.x, PVW.y, 0.004f))
            r.addChild(hit)
            Geo.hittable(hit, Vector3(0.20f, 0.115f, 0.02f))
            pvwHit = hit
            subs +=
                content.subscribe(SceneEvents.Update::class.java) { ev ->
                    try {
                        tick(ev.deltaTime)
                    } catch (t: Throwable) {
                        GLog.e("monitor tick", t)
                    }
                }
            GLog.ok("监视器场景就绪")
        }
    }

    private fun tick(dt: Float) {
        if (dt > 0f) fps = if (fps == 0.0) 1.0 / dt else fps * 0.95 + (1.0 / dt) * 0.05
        Hub.monFps = fps.toFloat()
        val r = root ?: return
        // create feed planes when the set Volume has made its camera materials
        val mats = Hub.camMat
        var created = false
        for (i in 0..2) {
            val m = mats[i] ?: continue
            if (feeds[i] == null) {
                feeds[i] = Geo.model(r, "Feed$i", Geo.plane(0.48f, 0.27f), m, Vector3(PGM.x, PGM.y, 0.001f))
                created = true
                GLog.ok("监视器：机位 ${"ABC"[i]} 的实时画面已接入")
            }
        }
        val pgm = Hub.pgm
        val pvw = Hub.pvw
        val flip = Exp.flipMode
        if (created || pgm != shownPgm || pvw != shownPvw || flip != shownFlip) {
            shownPgm = pgm
            shownPvw = pvw
            shownFlip = flip
            val fx = if (flip == 2) -1f else 1f
            val fy = if (flip == 1) -1f else 1f
            for (i in 0..2) {
                val e = feeds[i] ?: continue
                when (i) {
                    pgm -> {
                        e.enabled = true
                        Geo.setPos(e, PGM.x, PGM.y, 0.001f)
                        Geo.setScale(e, fx, fy, 1f)
                    }
                    pvw -> {
                        e.enabled = true
                        Geo.setPos(e, PVW.x, PVW.y, 0.001f)
                        Geo.setScale(e, PVW_SCALE * fx, PVW_SCALE * fy, 1f)
                    }
                    else -> e.enabled = false
                }
            }
            placeholder?.enabled = feeds.getOrNull(pgm) == null
            pvwFrame?.enabled = pvw >= 0
            pvwHit?.enabled = pvw >= 0
            if (pvw >= 0) pvwFrameMat?.let { guard("pvw frame") { it.setBaseColor(Geo.hex(SetScene.CAM_COLOR[pvw])) } }
        }
        darkPlane?.let { if (it.enabled != Hub.darken) it.enabled = Hub.darken }
    }

    fun dispose() {
        subs.forEach { guard("cancel") { it.cancel() } }
        subs.clear()
        for (i in 0..2) feeds[i] = null
        root = null
        shownPgm = -9
        Hub.ui { Hub.monOpen = false }
        GLog.i("监视器 Volume 已关闭")
    }

    @Suppress("unused")
    private fun model(e: Entity) = e.components.get<ModelComponent>()
}
