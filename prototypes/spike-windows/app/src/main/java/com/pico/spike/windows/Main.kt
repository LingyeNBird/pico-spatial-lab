package com.pico.spike.windows

import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.platform.resize.ContainerResizeType

/** Window container ids. The console id must match AndroidManifest meta-data. */
const val WIN_CONSOLE = "Console"
const val WIN_A = "PaneA"
const val WIN_B = "PaneB"
const val WIN_C = "VolumeC"

/** Short labels used in the log / entity map. */
const val L_CONSOLE = "M"
const val L_A = "A"
const val L_B = "B"
const val L_C = "C"

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        DefaultWindowContainer { PicoTheme { ConsoleWindow() } }

        WindowContainer(
            id = WIN_A,
            form = Form.Planar,
            defaultSize = WindowContainerSize(width = 820.dp, height = 640.dp),
            resizeType = ContainerResizeType.ContentMinSize,
            enableMaterialBackground = true,
            placement = {
                containers.firstOrNull { it.id == WIN_CONSOLE }?.let { Placement.left(it) }
                    ?: Placement.none()
            },
        ) {
            PicoTheme { PaneWindow(label = L_A, isVolume = false) }
        }

        WindowContainer(
            id = WIN_B,
            form = Form.Planar,
            defaultSize = WindowContainerSize(width = 820.dp, height = 640.dp),
            resizeType = ContainerResizeType.ContentMinSize,
            enableMaterialBackground = true,
            placement = {
                containers.firstOrNull { it.id == WIN_CONSOLE }?.let { Placement.right(it) }
                    ?: Placement.none()
            },
        ) {
            PicoTheme { PaneWindow(label = L_B, isVolume = false) }
        }

        WindowContainer(
            id = WIN_C,
            form = Form.Volumetric,
            defaultSize = WindowContainerSize(width = 700.dp, height = 700.dp, depth = 700.dp),
            resizeType = ContainerResizeType.ContentMinSize,
            enableMaterialBackground = false,
            placement = {
                containers.firstOrNull { it.id == WIN_CONSOLE }?.let { Placement.bottom(it) }
                    ?: Placement.none()
            },
        ) {
            PicoTheme { PaneWindow(label = L_C, isVolume = true) }
        }
    }

fun idOf(label: String): String =
    when (label) {
        L_A -> WIN_A
        L_B -> WIN_B
        L_C -> WIN_C
        else -> WIN_CONSOLE
    }
