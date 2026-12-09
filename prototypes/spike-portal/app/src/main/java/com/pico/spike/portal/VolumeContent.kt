package com.pico.spike.portal

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter

@Composable
fun VolumeContent() {
    val converter = LocalPhysicalLengthConverter.current
    val sizeM = converter.dpToLength(VOLUME_DP, LengthUnit.Meters)
    DisposableEffect(Unit) {
        SpikeLog.i("Volume composed: $VOLUME_DP ≈ %.3f m".format(sizeM))
        onDispose { Spike.onVolumeDisposed() }
    }
    SpatialView(
        modifier = Modifier.fillMaxSize(),
        attachments = { AttachmentPanel(HoverScene.PANEL_ID) { HoverScene.VolumePanelContent() } },
    ) { content, attachments ->
        Spike.buildVolume(content, sizeM)
        guard("[6] park hover attachment") {
            val panel = attachments.entity(HoverScene.PANEL_ID)
            if (panel == null) {
                SpikeLog.w("[6] attachments.entity(${HoverScene.PANEL_ID}) = null")
            } else {
                Spike.volume?.root?.addChild(panel) ?: content.addEntity(panel)
                panel.enabled = false
                HoverScene.volumePanel = panel
                SpikeLog.i("[6] Volume 附件面板就绪（隐藏，场景 6 时显示）")
            }
        }
    }
}
