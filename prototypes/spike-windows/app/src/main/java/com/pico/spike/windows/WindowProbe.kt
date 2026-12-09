package com.pico.spike.windows

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.core.container.SpatialContainerStateEvent
import com.pico.spatial.core.container.SpatialContainerStateObserver
import com.pico.spatial.core.container.SpatialContainerStateOwner
import com.pico.spatial.ui.platform.LocalSpatialContainerStateManager
import com.pico.spatial.ui.platform.LocalSpatialContainerStateOwner
import com.pico.spatial.ui.platform.LocalVolumeViewPointManager
import com.pico.spatial.ui.platform.ViewPoint
import com.pico.spatial.ui.platform.VolumeViewPointListener
import com.pico.spatial.ui.platform.containers.LocalSpatialContainerInfo
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce

/**
 * Wraps a window's content and records every observable window signal into [Hub]:
 * - androidx Lifecycle events (ON_CREATE ... ON_DESTROY)
 * - SpatialContainerStateEvent (ON_FOCUSED / ON_UNFOCUSED / ON_SIGHTED / ON_UNSIGHTED / ON_STAGED / ON_UNSTAGED)
 * - SpatialContainerStateManager State<Boolean> values isFocused / isOnstage / isSighted
 * - VolumeViewPointManager viewpoint (listener + State)
 * - root composable size (onSizeChanged, px + dp) and Configuration screenWidthDp/HeightDp
 * - composition enter / dispose
 */
@OptIn(FlowPreview::class)
@Composable
fun ProbedWindow(label: String, content: @Composable BoxScope.() -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val stateOwner = LocalSpatialContainerStateOwner.current
    val stateMgr = LocalSpatialContainerStateManager.current
    val vpMgr = LocalVolumeViewPointManager.current
    val info = LocalSpatialContainerInfo.current
    val config = LocalConfiguration.current
    val density = LocalDensity.current

    // --- composition enter / leave
    DisposableEffect(Unit) {
        val form =
            when {
                info.isVolume -> "Volume"
                info.isPlane -> "Plane"
                info.isStage -> "Stage"
                else -> "?"
            }
        Hub.update(label) { it.copy(alive = true, form = form) }
        Hub.log(label, "COMPOSE enter (containerInfo: $form, stateOwner=${stateOwner.name})")
        onDispose {
            Hub.update(label) { it.copy(alive = false) }
            Hub.log(label, "COMPOSE dispose")
        }
    }

    // --- androidx lifecycle
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e: Lifecycle.Event ->
            Hub.update(label) { it.copy(lifecycle = e.name) }
            Hub.log(label, "LIFECYCLE $e")
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // --- SpatialContainerStateEvent observer
    DisposableEffect(stateOwner) {
        val obs =
            object : SpatialContainerStateObserver {
                override fun onStateChanged(
                    source: SpatialContainerStateOwner,
                    event: SpatialContainerStateEvent,
                ) {
                    Hub.update(label) { it.copy(lastStateEvent = event.name) }
                    Hub.log(label, "STATE_EVENT $event")
                }
            }
        stateOwner.stateObservable.addObserver(obs)
        onDispose { stateOwner.stateObservable.removeObserver(obs) }
    }

    // --- SpatialContainerStateManager states
    val focused by stateMgr.isFocused
    val onstage by stateMgr.isOnstage
    val sighted by stateMgr.isSighted
    LaunchedEffect(focused, onstage, sighted) {
        Hub.update(label) { it.copy(focused = focused, onstage = onstage, sighted = sighted) }
        Hub.log(label, "STATE_VALUES isFocused=$focused isOnstage=$onstage isSighted=$sighted")
    }

    // --- Volume viewpoint
    DisposableEffect(vpMgr) {
        val l =
            object : VolumeViewPointListener {
                override fun onViewpointChanged(viewpoint: ViewPoint) {
                    Hub.update(label) { it.copy(viewpoint = viewpoint.name) }
                    Hub.log(label, "VIEWPOINT listener -> $viewpoint (value=${viewpoint.value})")
                }
            }
        vpMgr.addViewPointListener(l)
        onDispose { vpMgr.removeViewPointListener(l) }
    }
    val vp by vpMgr.viewpoint
    LaunchedEffect(vp) {
        Hub.update(label) { it.copy(viewpoint = vp.name) }
        Hub.log(label, "VIEWPOINT state = $vp")
    }

    // --- Configuration (window size as seen by Android config)
    LaunchedEffect(config.screenWidthDp, config.screenHeightDp) {
        val s = "${config.screenWidthDp}x${config.screenHeightDp}dp"
        Hub.update(label) { it.copy(configDp = s) }
        Hub.log(label, "CONFIG screen=$s densityDpi=${config.densityDpi}")
    }

    // --- root size (debounced so user drag-resize does not flood the log)
    var size by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(Unit) {
        snapshotFlow { size }
            .debounce(250)
            .collect { s ->
                if (s == IntSize.Zero) return@collect
                val dp =
                    with(density) {
                        "${s.width.toDp().value.toInt()}x${s.height.toDp().value.toInt()}dp"
                    }
                Hub.update(label) { it.copy(sizePx = "${s.width}x${s.height}px", sizeDp = dp) }
                Hub.log(label, "SIZE root=${s.width}x${s.height}px ($dp)")
            }
    }

    Box(modifier = Modifier.fillMaxSize().onSizeChanged { size = it }, content = content)
}
