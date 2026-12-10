package com.pico.huabi

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Persisted calibration (开卷仪式) + preferences. */
object Settings {
    private var prefs: SharedPreferences? = null

    // painting placement (Stage coords, metres): position of the floor point under the painting centre
    var rigX by mutableFloatStateOf(0f)
    var rigZ by mutableFloatStateOf(-2.0f)
    var rigY by mutableFloatStateOf(0f) // vertical lift of the whole painting (sill height offset)
    var rigYaw by mutableFloatStateOf(0f) // degrees
    var rigScale by mutableFloatStateOf(1f)

    /** Depth of the ink world behind the frame (m). 观深 reduces it. */
    var depth by mutableFloatStateOf(32f)

    /** Fling multiplier (试手 calibrates it). Emulator mouse drags are slow → default > 1. */
    var flingGain by mutableFloatStateOf(2.2f)

    /** 0 = pure user velocity, 1 = always fly to the painting centre when aimed roughly at it. */
    var aimAssist by mutableFloatStateOf(0.85f)

    var ritualDone by mutableStateOf(false)
    var bestScore by mutableStateOf(0)
    var soundOn by mutableStateOf(true)

    fun load(ctx: Context) {
        val p = ctx.getSharedPreferences("huabi", Context.MODE_PRIVATE)
        prefs = p
        rigX = p.getFloat("rigX", rigX)
        rigY = p.getFloat("rigY", rigY)
        rigZ = p.getFloat("rigZ", rigZ)
        rigYaw = p.getFloat("rigYaw", rigYaw)
        rigScale = p.getFloat("rigScale", rigScale)
        depth = p.getFloat("depth", depth)
        flingGain = p.getFloat("flingGain", flingGain)
        aimAssist = p.getFloat("aimAssist", aimAssist)
        ritualDone = p.getBoolean("ritualDone", false)
        bestScore = p.getInt("bestScore", 0)
        soundOn = p.getBoolean("soundOn", true)
    }

    fun save() {
        val p = prefs ?: return
        p.edit()
            .putFloat("rigX", rigX)
            .putFloat("rigY", rigY)
            .putFloat("rigZ", rigZ)
            .putFloat("rigYaw", rigYaw)
            .putFloat("rigScale", rigScale)
            .putFloat("depth", depth)
            .putFloat("flingGain", flingGain)
            .putFloat("aimAssist", aimAssist)
            .putBoolean("ritualDone", ritualDone)
            .putInt("bestScore", bestScore)
            .putBoolean("soundOn", soundOn)
            .apply()
    }

    fun resetPlacement() {
        rigX = 0f
        rigY = 0f
        rigZ = -2.0f
        rigYaw = 0f
        rigScale = 1f
    }
}
