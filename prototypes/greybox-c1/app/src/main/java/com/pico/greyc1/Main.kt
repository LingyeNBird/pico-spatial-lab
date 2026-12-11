package com.pico.greyc1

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
 * 《借位片场》灰盒：共享空间里三个窗口。
 *  - 面板（2D，默认窗口）：场记板、镜头 1–4、重置、实验开关、帧率、日志
 *  - 片场 Volume：桌面小片场、纸人、机位（场景相机 → RenderTexture）
 *  - 监视器 Volume：PGM + PVW，显示片场 Volume 里相机的画面（跨窗口）
 */
class GreyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Sfx.init(this)
        Thread {
            val r = guard("自检") { Rules.selfTest(step = 0.002) }
            if (r != null) {
                r.lines.forEach { GLog.cat("自检 $it") }
                val summary = r.lines.filter { "可接通" in it || "两缺口之间" in it || "✗" in it }.joinToString("\n") { it.trim() }
                if (r.ok) GLog.ok("启动自检通过：4 个镜头默认必 NG、存在解、全部在 Volume 内（详情在 logcat [DETAIL]）") else GLog.w("启动自检未通过，见 logcat [DETAIL]")
                Hub.ui {
                    Hub.selfTest = if (r.ok) "启动自检：通过（每个镜头默认必 NG、存在解、全部在 Volume 内）" else "启动自检：有问题，见 logcat"
                    Hub.selfTestDetail = summary
                }
            }
        }.start()
        launch(::mainApp)
    }
}

class LaunchActivity : SpatialLaunchActivity()

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer { PicoTheme { Panel() } }

        WindowContainer(
            id = Hub.SET,
            defaultSize = WindowContainerSize(0.66f, 0.40f, 0.48f, LengthUnit.Meters),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
        ) {
            PicoTheme { SetContent() }
        }

        WindowContainer(
            id = Hub.MONITOR,
            defaultSize = WindowContainerSize(0.74f, 0.36f, 0.08f, LengthUnit.Meters),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
            placement = { containers.firstOrNull { it.id == Hub.SET }?.let { Placement.top(it) } ?: Placement.none() },
        ) {
            PicoTheme { MonitorContent() }
        }
    }
