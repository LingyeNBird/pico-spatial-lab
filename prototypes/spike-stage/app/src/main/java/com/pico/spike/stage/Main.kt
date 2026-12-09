package com.pico.spike.stage

import android.app.Application
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity

class SpikeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

class LaunchActivity : SpatialLaunchActivity()

val VOLUME_DP = 1000.dp

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        // 1) planar control + log window (declared in AndroidManifest as "Main")
        DefaultWindowContainer { PicoTheme { MainPanel() } }

        // 2) the miniature town Volume
        WindowContainer(
            id = Spike.VOLUME_ID,
            defaultSize = WindowContainerSize(width = VOLUME_DP, height = VOLUME_DP, depth = VOLUME_DP),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
        ) {
            PicoTheme { VolumeContent() }
        }

        // 3) the Stage (Full Space). Style (Mixed/Full) + surroundings effect chosen at open time.
        Stage(id = Spike.STAGE_ID, immersion = Immersion(default = 100, min = 0, max = 100)) {
            PicoTheme { StageContent() }
        }
    }
