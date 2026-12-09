package com.pico.spike.stage

import android.content.Context
import android.os.Bundle
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.SurroundingsEffect

/**
 * Reflection bridges to Kotlin-`internal` (but JVM-public) SDK 6.3.4 symbols. SPIKE ONLY: these
 * are not public API and may break on any SDK/OS update. Every call is logged.
 */
object HiddenApi {
    private const val MGR = "com.pico.spatial.core.container.SpatialContainerManager"

    /**
     * Mirrors what SUISpatialContainerManager.openStage does internally:
     * SpatialContainerManager.openStageForResult(context, id, null, bundle, coreStyle,
     *   upperLimbPackType, dimming, colorMultiply, callback)
     */
    fun openStageWithSurroundings(
        context: Context,
        id: String,
        style: StageStyle,
        effect: SurroundingsEffect,
    ) {
        val mgr = Class.forName(MGR)
        val coreStyleCls = Class.forName("com.pico.spatial.core.container.StageStyle")
        val colorCls = Class.forName("com.pico.spatial.core.container.ColorScale")
        val coreStyle =
            coreStyleCls.getMethod("valueOf", String::class.java).invoke(null, style.name.uppercase())
        val dimming: Float? = (effect as? SurroundingsEffect.Dimming)?.dimming
        val color: Any? =
            (effect as? SurroundingsEffect.ColorMultiply)?.color?.let {
                colorCls
                    .getConstructor(Float::class.javaPrimitiveType, Float::class.javaPrimitiveType, Float::class.javaPrimitiveType)
                    .newInstance(it.r, it.g, it.b)
            }
        val upperLimb: Int? =
            try {
                Class.forName("com.pico.spatial.ui.platform.ability.UpperLimbRenderModeKt")
                    .getMethod("convertToPackType", UpperLimbRenderMode::class.java)
                    .invoke(null, UpperLimbRenderMode.Default) as Int
            } catch (t: Throwable) {
                SpikeLog.w("convertToPackType reflection failed, passing null: ${t.message}")
                null
            }
        val callback: (Any?) -> Unit = { r -> SpikeLog.i("openStageForResult callback → $r") }
        val m =
            mgr.getMethod(
                "openStageForResult",
                Context::class.java,
                String::class.java,
                java.lang.Float::class.java,
                Bundle::class.java,
                coreStyleCls,
                java.lang.Integer::class.java,
                java.lang.Float::class.java,
                colorCls,
                Function1::class.java,
            )
        SpikeLog.i("REFLECTION openStageForResult(style=$coreStyle, dimming=$dimming, colorMultiply=$color, upperLimb=$upperLimb)")
        m.invoke(null, context, id, null, null, coreStyle, upperLimb, dimming, color, callback)
    }

    /** SpatialContainerManager.INSTANCE.(un)registerStageImmersionListener(listener). */
    fun immersionListener(listener: Any, register: Boolean) {
        val mgr = Class.forName(MGR)
        val inst = mgr.getField("INSTANCE").get(null)
        val lc = Class.forName("com.pico.spatial.core.container.SpatialImmersionListener")
        val name = if (register) "registerStageImmersionListener" else "unregisterStageImmersionListener"
        mgr.getMethod(name, lc).invoke(inst, listener)
        SpikeLog.i("$name OK (reflection)")
    }
}
