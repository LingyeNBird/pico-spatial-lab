package com.pico.huabi

import android.app.Application
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class HuabiApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        Settings.load(this)
        Sfx.init(this)
        launch(::mainApp)
    }

    companion object {
        lateinit var app: HuabiApplication
            private set
    }
}

class LaunchActivity : SpatialLaunchActivity()

object Ids {
    const val HUANGLI = "Huangli" // must match AndroidManifest
    const val LOG = "HuabiLog"
    const val STAGE = "HuabiStage"
}

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        // 1) 黄历: planar window with score / lives / multiplier / controls / 开卷仪式
        DefaultWindowContainer { PicoTheme { HuangliPanel() } }

        // 2) 调试日志: a second planar window toggled from the 黄历
        WindowContainer(
            id = Ids.LOG,
            form = Form.Planar,
            defaultSize = WindowContainerSize(width = 820.dp, height = 900.dp),
            enableMaterialBackground = true,
            placement = {
                containers.firstOrNull { it.id == Ids.HUANGLI }?.let { Placement.left(it) } ?: Placement.none()
            },
        ) {
            PicoTheme { LogWindow() }
        }

        // 3) The painting: Mixed Stage, the wall-portal version (verified in spike-portal)
        Stage(id = Ids.STAGE, immersion = Immersion(default = 100, min = 0, max = 100)) {
            PicoTheme { StageContent() }
        }
    }
