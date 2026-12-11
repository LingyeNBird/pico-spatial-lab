package com.pico.greyc2

import android.app.Application
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

/**
 * 《方位天时》灰盒：共享空间里最多四个窗口。
 *  - 面板（2D，默认窗口）：关卡、开关、统计、日志
 *  - 太阳窗口（Volume 0.40 × 0.70 × 0.16，放在面板下方）：可拖动的太阳
 *  - 牛郎岛 / 织女岛（Volume 0.30 m 立方，放在太阳窗口左 / 右）：各自的天
 */
class GreyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Sfx.init(this)
        Thread {
            val r = guard("自检") { Robot.selfTest(full = false) }
            if (r != null) {
                r.lines.forEach { GLog.cat("自检 $it") }
                if (r.ok) GLog.ok("启动自检通过（详情 logcat：自检）") else GLog.w("启动自检未通过，见 logcat")
                Hub.ui {
                    Hub.selfTest = if (r.ok) "启动自检：通过（1-1 搓 3 次得 3 天；1-2 默认布局机器人 0 过关、抬高后可解；4-2 桥几何在窗口内）" else "启动自检：有问题，见 logcat"
                    Hub.selfTestDetail = r.headline.joinToString("\n")
                }
            }
        }.start()
        launch(::mainApp)
    }
}

class LaunchActivity : SpatialLaunchActivity()

private fun volume(w: Double, h: Double, d: Double) = WindowContainerSize(w.toFloat(), h.toFloat(), d.toFloat(), LengthUnit.Meters)

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer { PicoTheme { Panel() } }

        WindowContainer(
            id = Hub.SUN,
            defaultSize = volume(C.SUN_W, C.SUN_H, C.SUN_D),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
            placement = { containers.firstOrNull { it.id == Hub.PANEL }?.let { Placement.bottom(it) } ?: Placement.none() },
        ) {
            PicoTheme { SunContent() }
        }

        WindowContainer(
            id = Hub.ISL[0],
            defaultSize = volume(C.ISLAND_SIZE, C.ISLAND_SIZE, C.ISLAND_SIZE),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
            placement = { containers.firstOrNull { it.id == Hub.SUN }?.let { Placement.left(it) } ?: Placement.none() },
        ) {
            PicoTheme { IslandContent(0) }
        }

        WindowContainer(
            id = Hub.ISL[1],
            defaultSize = volume(C.ISLAND_SIZE, C.ISLAND_SIZE, C.ISLAND_SIZE),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
            placement = { containers.firstOrNull { it.id == Hub.SUN }?.let { Placement.right(it) } ?: Placement.none() },
        ) {
            PicoTheme { IslandContent(1) }
        }
    }
