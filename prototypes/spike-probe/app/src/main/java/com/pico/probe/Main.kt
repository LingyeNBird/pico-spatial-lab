package com.pico.probe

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

/**
 * Platform probe: answers three questions on the emulator before we pick a game.
 *  1. Can one container read where another container is (and does it update when the user drags it)?
 *  2. Does head pose arrive in Shared Space / in a Mixed Stage?
 *  3. Do dynamic lights + shadows and a SceneCapture camera (render-to-texture "monitor") work?
 */
class ProbeApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        launch(::mainApp)
    }
}

class LaunchActivity : SpatialLaunchActivity()

object Ids {
    const val PANEL = "Probe" // must match AndroidManifest
    const val VOL_A = "ProbeVolA"
    const val VOL_B = "ProbeVolB"
    const val STAGE = "ProbeStage"
}

val VOLUME_DP = 500.dp

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer { PicoTheme { ProbePanel() } }

        WindowContainer(
            id = Ids.VOL_A,
            defaultSize = WindowContainerSize(width = VOLUME_DP, height = VOLUME_DP, depth = VOLUME_DP),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
        ) {
            PicoTheme { VolumeContent(Ids.VOL_A) }
        }

        WindowContainer(
            id = Ids.VOL_B,
            defaultSize = WindowContainerSize(width = VOLUME_DP, height = VOLUME_DP, depth = VOLUME_DP),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
        ) {
            PicoTheme { VolumeContent(Ids.VOL_B) }
        }

        Stage(id = Ids.STAGE, immersion = Immersion(default = 100, min = 0, max = 100)) {
            PicoTheme { StageContent() }
        }
    }
