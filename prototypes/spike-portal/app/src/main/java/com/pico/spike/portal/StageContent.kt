package com.pico.spike.portal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage
import kotlinx.coroutines.delay

@Composable
fun StageContent() {
    DisposableEffect(Unit) {
        SpikeLog.i("Stage composed")
        onDispose { Spike.onStageDisposed() }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ -> Spike.buildStage(content) }
}

object StageLauncher {
    suspend fun open(nav: SpatialNavigator, style: StageStyle) {
        if (Spike.stageOpen) {
            SpikeLog.i("Stage already open → closing first to switch style")
            close()
            delay(800)
        }
        guard("openStage(${style.name})") {
            Spike.stageOpenRequestNanos = System.nanoTime()
            val r = nav.openStage(Spike.STAGE_ID, style)
            SpikeLog.i("SpatialNavigator.openStage(${style.name}) → $r")
            Spike.stageMode = style.name
        }
    }

    suspend fun close() {
        guard("closeStage") { closeStage() }
        SpikeLog.i("closeStage() called")
    }
}
