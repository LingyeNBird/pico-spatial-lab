package com.pico.huabi

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val PAPER = Color(0xFFEFE6D2)
private val PAPER_DARK = Color(0xFFDCCFB2)
private val INK = Color(0xFF1E1B18)
private val INK_SOFT = Color(0xFF5B544A)
private val VERMILION = Color(0xFFC8341E)

object UiFlags {
    var logOpen by mutableStateOf(false)
    var debugOpen by mutableStateOf(false)
}

/** 黄历: the 2D companion window (score, 魂灯, 连封 multiplier, 朱印, controls, 开卷仪式, debug). */
@Composable
fun HuangliPanel() {
    val nav = LocalSpatialNavigator.current
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        HLog.i("黄历窗口已打开。SDK BOM 6.3.4。logcat 标签：${HLog.TAG}")
        delay(900)
        if (!StageHost.stageOpen) StageHost.open(nav)
    }

    Column(
        modifier = Modifier.fillMaxSize().background(PAPER, RoundedCornerShape(28.dp)).padding(22.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Header()
        when (Game.phase) {
            Phase.NO_STAGE -> NoStage { scope.launch { StageHost.open(nav) } }
            Phase.RITUAL -> Ritual()
            Phase.PLAYING, Phase.PAUSED -> Playing()
            Phase.OVER -> Over()
        }
        if (Game.banner.isNotEmpty()) {
            Text(
                Game.banner,
                color = VERMILION,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.fillMaxWidth().background(Color(0x22C8341E), RoundedCornerShape(12.dp)).padding(10.dp),
                textAlign = TextAlign.Center,
            )
        }
        Divider()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(if (StageHost.stageOpen) "收卷（关闭画）" else "开卷（打开画）") {
                scope.launch { if (StageHost.stageOpen) StageHost.close() else StageHost.open(nav) }
            }
            Btn("开卷仪式", Game.phase != Phase.NO_STAGE) { Game.ritualRestart() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(if (UiFlags.logOpen) "关闭日志窗" else "调试日志窗") {
                if (UiFlags.logOpen) nav.closeWindowContainer(Ids.LOG, "log") else nav.openWindowContainer(Ids.LOG, "log", null)
            }
            Btn(if (Settings.soundOn) "音效：开" else "音效：关") {
                Settings.soundOn = !Settings.soundOn
                Settings.save()
            }
            Btn(if (UiFlags.debugOpen) "收起调试" else "调试…") { UiFlags.debugOpen = !UiFlags.debugOpen }
        }
        if (UiFlags.debugOpen) DebugSection()
        Text("最高分 ${Settings.bestScore}", color = INK_SOFT, fontSize = 15.sp)
    }
}

@Composable
private fun Header() {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(
            modifier = Modifier.background(VERMILION, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text("黄\n历", color = PAPER, fontSize = 30.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        }
        Column {
            Text("画壁捉妖", color = INK, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text("宜：探身即铡　忌：贪多", color = INK_SOFT, fontSize = 17.sp)
        }
    }
}

@Composable
private fun Divider() {
    Box(Modifier.fillMaxWidth().height(2.dp).background(PAPER_DARK))
}

@Composable
private fun NoStage(open: () -> Unit) {
    Text("画还没挂出来。点下面的按钮打开画（Mixed Stage）。", color = INK, fontSize = 20.sp)
    Btn("开卷入画", onClick = open)
}

@Composable
private fun Playing() {
    // score + lives
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Column {
            Text("得分", color = INK_SOFT, fontSize = 16.sp)
            Text("${Game.score}", color = INK, fontSize = 52.sp, fontWeight = FontWeight.Bold)
        }
        Column {
            Text("魂灯", color = INK_SOFT, fontSize = 16.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (i in 0 until 3) {
                    Box(Modifier.size(30.dp).background(if (i < Game.lives) VERMILION else PAPER_DARK, CircleShape))
                }
            }
        }
        Column {
            Text("第", color = INK_SOFT, fontSize = 16.sp)
            Text("${Game.wave} 波", color = INK, fontSize = 30.sp)
        }
    }
    // greed gauge
    val n = Game.insideUi
    Column(
        modifier = Modifier.fillMaxWidth().background(Color(0x18000000), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("画中有妖", color = INK, fontSize = 20.sp)
            for (i in 0 until 5) Box(Modifier.size(24.dp).background(if (i < n) VERMILION else PAPER_DARK, CircleShape).border(1.dp, INK_SOFT, CircleShape))
            Text("$n / 5", color = if (n >= 4) VERMILION else INK, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        val f = Game.atFrameUi
        val pts = 10 * f * f
        Text(
            if (f == 0) "画框边：没有妖（现在卷 = 空卷）" else "画框边：$f 只 → 现在卷 ${if (f == 1) "铡" else "${f}连铡"} +$pts",
            color = if (f >= 2) VERMILION else INK,
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
        )
        Text("只有探出画框的妖会被铡；等几只同时探出再卷更值钱，但等太久它们会爬进房间。画里满 5 只会撑破（魂灯 -1）。", color = INK_SOFT, fontSize = 15.sp)
    }
    // stamps
    if (Game.stamps.isNotEmpty()) {
        Text("朱印（${Game.stamps.size}）", color = INK_SOFT, fontSize = 16.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Game.stamps.take(6).forEach { s ->
                Box(Modifier.border(3.dp, VERMILION, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                    Text(s, color = VERMILION, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    Text("铡妖 ${Game.sealedTotal} · 打回 ${Game.flungTotal} · 最高连铡 ${Game.bestCombo}", color = INK_SOFT, fontSize = 15.sp)
    Text(
        "玩法：妖从画深处一路走到画框边，半身探出、停留一两秒后会爬进房间。趁它探出时点画框下方的「画轴」卷下来——只铡探出的那几只，深处的不受影响。几条道同时有妖探出时一卷连铡，分数按平方算。卷空了画轴会卡住一会儿。爬进房间的妖会去吃魂灯：捏住它，朝画里甩回去。",
        color = INK_SOFT,
        fontSize = 15.sp,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn("卷轴（备用）") { Game.debugRoll() }
        Btn(if (Game.phase == Phase.PAUSED) "继续" else "暂停") { Game.togglePause() }
        Btn("重新开始") { Game.restart() }
    }
}

@Composable
private fun Over() {
    Text("魂灯尽灭", color = VERMILION, fontSize = 40.sp, fontWeight = FontWeight.Bold)
    Text("得分 ${Game.score}　（最高 ${Settings.bestScore}）", color = INK, fontSize = 26.sp)
    Text("铡妖 ${Game.sealedTotal} · 打回 ${Game.flungTotal} · 最高连铡 ${Game.bestCombo} · 朱印 ${Game.stamps.size}", color = INK_SOFT, fontSize = 17.sp)
    Btn("再来一局") { Game.restart() }
}

@Composable
private fun Ritual() {
    val step = Game.ritualStep
    Text("开卷仪式 · ${listOf("", "一 挂画", "二 观深", "三 试手").getOrElse(step) { "" }}", color = VERMILION, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Text(Game.ritualMsg, color = INK, fontSize = 19.sp)
    when (step) {
        1 -> {
            Text("位置 (%.2f, %.2f, %.2f)　朝向 %.0f°　大小 ×%.2f".format(Settings.rigX, Settings.rigY, Settings.rigZ, Settings.rigYaw, Settings.rigScale), color = INK_SOFT, fontSize = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn("← 左") { Game.nudge(dx = -0.15f) }
                Btn("右 →") { Game.nudge(dx = 0.15f) }
                Btn("↑ 高") { Game.nudge(dy = 0.08f) }
                Btn("↓ 低") { Game.nudge(dy = -0.08f) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn("推远") { Game.nudge(dz = -0.25f) }
                Btn("拉近") { Game.nudge(dz = 0.25f) }
                Btn("左转") { Game.nudge(dYaw = 10f) }
                Btn("右转") { Game.nudge(dYaw = -10f) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Btn("放大") { Game.nudge(dScale = 0.1f) }
                Btn("缩小") { Game.nudge(dScale = -0.1f) }
                Btn("复位") { Game.resetPlacement() }
                Btn("挂好了 ✓") { Game.ritualNext() }
            }
        }
        2 -> {
            Text("能看到远处的月亮吗？", color = INK, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("（当前画中世界深 %.0f m）".format(Settings.depth), color = INK_SOFT, fontSize = 15.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("能看到") { Game.ritualSeeMoon(true) }
                Btn("看不到") { Game.ritualSeeMoon(false) }
            }
        }
        3 -> {
            Text("手劲系数 ×%.1f　瞄准辅助 %.0f%%".format(Settings.flingGain, Settings.aimAssist * 100), color = INK_SOFT, fontSize = 16.sp)
            Btn("完成仪式，开始捉妖") { Game.finishRitual() }
        }
    }
    Btn("跳过仪式") { Game.finishRitual() }
}

@Composable
private fun DebugSection() {
    Column(
        modifier = Modifier.fillMaxWidth().background(Color(0x14000000), RoundedCornerShape(12.dp)).padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(Game.stats, color = INK, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn("近处生成一只妖") { Game.debugSpawn() }
            Btn("清空妖") { Game.debugClear() }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            var spatial by remember { mutableStateOf(Sfx.spatial) }
            Btn(if (spatial) "空间音效" else "普通音效") {
                Sfx.spatial = !Sfx.spatial
                spatial = Sfx.spatial
                HLog.i("音效通道 → ${if (spatial) "空间（ObjectAudioComponent）" else "SoundPool"}")
            }
            var dg by remember { mutableStateOf(StageHost.dragGain) }
            Btn("拖拽倍率 ×%.1f".format(dg)) {
                StageHost.dragGain = when {
                    dg < 0.9f -> 1f
                    dg < 1.4f -> 1.5f
                    dg < 2.4f -> 2.5f
                    else -> 0.6f
                }
                dg = StageHost.dragGain
                HLog.i("拖拽倍率 → ×${StageHost.dragGain}")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn("手劲 ×%.1f".format(Settings.flingGain)) {
                Settings.flingGain = if (Settings.flingGain >= 5f) 1f else Settings.flingGain + 1f
                Settings.save()
            }
            Btn("瞄准辅助 %.0f%%".format(Settings.aimAssist * 100)) {
                Settings.aimAssist = if (Settings.aimAssist >= 0.95f) 0f else minOf(1f, Settings.aimAssist + 0.25f)
                Settings.save()
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Btn("深度 %.0f m".format(Settings.depth)) {
                val nd = when {
                    Settings.depth < 15f -> 20f
                    Settings.depth < 25f -> 32f
                    Settings.depth < 40f -> 45f
                    else -> 10f
                }
                Settings.depth = nd
                Settings.save()
                Game.rebuildDepth(nd)
            }
            Btn("清空设置") {
                Settings.resetPlacement()
                Settings.depth = 32f
                Settings.flingGain = 2.2f
                Settings.aimAssist = 0.85f
                Settings.ritualDone = false
                Settings.save()
                HLog.i("设置已清空（下次开卷会重新走仪式）")
            }
        }
        Spacer(Modifier.width(1.dp))
    }
}

@Composable
private fun Btn(label: String, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick = { guard(label) { onClick() } }, enabled = enabled) { Text(label, fontSize = 16.sp) }
}
