package com.pico.spike.stage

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
        Spike.volumeOpen = true
        SpikeLog.i("Volume composed: $VOLUME_DP ≈ %.3f m (PhysicalLengthConverter)".format(sizeM))
        onDispose { Spike.onVolumeDisposed() }
    }
    SpatialView(modifier = Modifier.fillMaxSize()) { content, _ -> Spike.buildVolume(content, sizeM) }
}
