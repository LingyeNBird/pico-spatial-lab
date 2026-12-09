package com.pico.spike.splat

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Immersion
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.foundation.dsl.launch
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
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

        // 2) Volume: splat fitted into ~75% of the cube
        WindowContainer(
            id = Spike.VOLUME_ID,
            defaultSize = WindowContainerSize(width = VOLUME_DP, height = VOLUME_DP, depth = VOLUME_DP),
            form = Form.Volumetric,
            worldScale = WorldScale.Fixed,
            enableMaterialBackground = false,
        ) {
            PicoTheme { VolumeContent() }
        }

        // 3) Stage (Full Space): 1:1 splat, descent, viewpoint puzzle, HMD pose
        Stage(id = Spike.STAGE_ID, immersion = Immersion(default = 100, min = 0, max = 100)) {
            PicoTheme { StageContent() }
        }
    }

@Composable
fun VolumeContent() {
    val converter = LocalPhysicalLengthConverter.current
    val sizeM = converter.dpToLength(VOLUME_DP, LengthUnit.Meters)
    DisposableEffect(Unit) {
        SpikeLog.i("Volume composed: $VOLUME_DP ≈ %.3f m".format(sizeM))
        onDispose { Spike.onVolumeDisposed() }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ -> Spike.buildVolume(content, sizeM) }
}
