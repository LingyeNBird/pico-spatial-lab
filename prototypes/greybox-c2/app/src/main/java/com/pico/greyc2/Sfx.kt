package com.pico.greyc2

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Procedural sound effects: WAVs synthesised at startup into filesDir/sfx, played through SoundPool
 * (not spatial: three Volumes + cross-thread audio controllers were not worth the risk in a greybox).
 * "hum" is a seamless loop whose volume / pitch follow the sun drag speed.
 */
object Sfx {
    private const val SR = 22050
    val NAMES =
        listOf(
            "hum", "night", "dusk", "day", "noon", "sunrise", "grow", "ripe", "pepper", "fade", "broken", "rewind",
            "bridge", "meet", "sunset", "start", "deny",
        )

    private var pool: SoundPool? = null
    private val ids = HashMap<String, Int>()
    private var humStream = 0

    fun init(ctx: Context) {
        Thread {
            guard("Sfx.synth") {
                val dir = File(ctx.filesDir, "sfx").apply { mkdirs() }
                val p =
                    SoundPool.Builder()
                        .setMaxStreams(10)
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                        .build()
                for (n in NAMES) {
                    val f = File(dir, "$n.wav")
                    writeWav(f, synth(n), loop = n == "hum")
                    ids[n] = p.load(f.absolutePath, 1)
                }
                pool = p
                GLog.i("音效：已合成 ${NAMES.size} 个程序音效（SoundPool，非空间）")
            }
        }.start()
    }

    fun play(name: String, vol: Float = 1f, rate: Float = 1f) {
        val p = pool ?: return
        val id = ids[name] ?: return
        p.play(id, vol, vol, 1, 0, rate)
    }

    /** Drag hum: [level] 0..1 from drag speed; 0 stops it. */
    fun hum(level: Float) {
        val p = pool ?: return
        if (level <= 0.001f) {
            if (humStream != 0) {
                p.stop(humStream)
                humStream = 0
            }
            return
        }
        if (humStream == 0) humStream = p.play(ids["hum"] ?: return, 0f, 0f, 2, -1, 1f)
        val v = (0.08f + 0.35f * level).coerceAtMost(0.45f)
        p.setVolume(humStream, v, v)
        p.setRate(humStream, 0.85f + 0.5f * level)
    }

    // ------------------------------------------------------------------ synthesis

    private fun synth(n: String): FloatArray {
        val rnd = Random(n.hashCode())
        fun buf(sec: Float) = FloatArray((sec * SR).toInt())
        fun noise() = rnd.nextFloat() * 2f - 1f
        val tau = 2f * PI.toFloat()
        fun bell(sec: Float, f0: Float, ratios: FloatArray, amps: FloatArray, decay: Float): FloatArray {
            val b = buf(sec)
            for (i in b.indices) {
                val s = i.toFloat() / SR
                var v = 0f
                for (k in ratios.indices) v += amps[k] * sin(tau * f0 * ratios[k] * s) * exp(-s * decay * (1f + k * 0.6f))
                b[i] = v * (s / 0.004f).coerceAtMost(1f)
            }
            return b
        }
        return when (n) {
            // 1 s seamless loop: 110 Hz + 165 Hz + soft 220 Hz (integer cycles)
            "hum" -> {
                val b = buf(1f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    b[i] = 0.6f * sin(tau * 110f * s) + 0.25f * sin(tau * 165f * s) + 0.15f * sin(tau * 220f * s) * (0.6f + 0.4f * sin(tau * 3f * s))
                }
                b
            }
            // 时辰切换：四种音色
            "night" -> bell(1.2f, 196f, floatArrayOf(1f, 2.0f, 3.0f), floatArrayOf(1f, 0.2f, 0.08f), 2.5f) // 低沉木鱼似的长音
            "dusk" -> bell(1.0f, 330f, floatArrayOf(1f, 1.5f, 2.0f), floatArrayOf(1f, 0.5f, 0.2f), 3f) // 五度，橙
            "day" -> bell(0.9f, 523f, floatArrayOf(1f, 2f, 3f), floatArrayOf(1f, 0.35f, 0.15f), 4f) // 清亮
            "noon" -> bell(1.3f, 784f, floatArrayOf(1f, 2.76f, 5.4f, 8.9f), floatArrayOf(1f, 0.6f, 0.3f, 0.15f), 2.5f) // 金属铃
            "sunrise" -> bell(1.8f, 392f, floatArrayOf(1f, 2.32f, 4.25f, 6.63f), floatArrayOf(1f, 0.55f, 0.3f, 0.15f), 1.6f) // 编钟
            "grow" -> pluck(buf(0.6f), 659f, rnd, 0.994f)
            "ripe" -> {
                val notes = floatArrayOf(523f, 659f, 784f, 1047f)
                val b = buf(1.6f)
                for ((k, f) in notes.withIndex()) {
                    val p = pluck(buf(1.2f), f, rnd, 0.996f)
                    val off = (k * 0.11f * SR).toInt()
                    for (i in p.indices) if (i + off < b.size) b[i + off] += p[i] * 0.6f
                }
                b
            }
            "pepper" -> {
                val b = buf(1.2f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val env = (s / 0.02f).coerceAtMost(1f) * exp(-s * 2.5f)
                    b[i] = (sin(tau * 440f * s) + sin(tau * 554f * s) + sin(tau * 659f * s)) * env * 0.35f
                }
                b
            }
            "fade" -> { // 不和谐的下滑
                val b = buf(0.5f)
                var ph1 = 0f
                var ph2 = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    ph1 += tau * (700f - 250f * t) / SR
                    ph2 += tau * (742f - 265f * t) / SR
                    b[i] = (sin(ph1) + sin(ph2)) * (1f - t) * 0.4f
                }
                b
            }
            "broken" -> { // 裂帛 + 低闷
                val b = buf(0.8f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * 0.5f
                    val f = 70f + 60f * exp(-s * 12f)
                    b[i] = lp * exp(-s * 18f) * 0.9f + sin(tau * f * s) * exp(-s * 5f) * 0.7f
                }
                b
            }
            "rewind" -> { // 倒放般的上扬
                val b = buf(0.9f)
                var ph = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    ph += tau * (200f + 900f * t * t) / SR
                    b[i] = sin(ph) * t * t * 0.6f + noise() * 0.08f * t
                }
                b
            }
            "bridge" -> { // 上行琶音 + 鸟鸣
                val b = buf(1.6f)
                val notes = floatArrayOf(392f, 494f, 587f, 784f)
                for ((k, f) in notes.withIndex()) {
                    val p = pluck(buf(1.0f), f, rnd, 0.995f)
                    val off = (k * 0.09f * SR).toInt()
                    for (i in p.indices) if (i + off < b.size) b[i + off] += p[i] * 0.5f
                }
                for (c in 0..2) {
                    val off = ((0.5f + c * 0.25f) * SR).toInt()
                    var ph = 0f
                    for (i in 0 until (0.12f * SR).toInt()) {
                        val t = i / (0.12f * SR)
                        ph += tau * (2600f + 1400f * sin(PI.toFloat() * t)) / SR
                        if (i + off < b.size) b[i + off] += sin(ph) * sin(PI.toFloat() * t) * 0.3f
                    }
                }
                b
            }
            "meet" -> { // 慢起的三和弦
                val b = buf(2.2f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val env = (s / 0.25f).coerceAtMost(1f) * exp(-s * 1.2f)
                    b[i] = (sin(tau * 523f * s) + sin(tau * 659f * s) + sin(tau * 784f * s) + 0.5f * sin(tau * 1047f * s)) * env * 0.3f
                }
                b
            }
            "sunset" -> { // 下沉哨音
                val b = buf(1.4f)
                var ph = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    ph += tau * (660f * (1f - t) + 160f * t) / SR
                    b[i] = sin(ph) * (1f - t) * 0.45f
                }
                b
            }
            "start" -> bell(0.5f, 880f, floatArrayOf(1f, 2f), floatArrayOf(1f, 0.3f), 8f)
            "deny" -> {
                val b = buf(0.2f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val saw = ((s * 140f) % 1f) * 2f - 1f
                    b[i] = saw * 0.5f * exp(-s * 10f)
                }
                b
            }
            else -> buf(0.05f)
        }
    }

    /** Karplus–Strong plucked string. */
    private fun pluck(b: FloatArray, freq: Float, rnd: Random, decay: Float): FloatArray {
        val n = (SR / freq).toInt().coerceAtLeast(2)
        val ring = FloatArray(n) { rnd.nextFloat() * 2f - 1f }
        var idx = 0
        for (i in b.indices) {
            val nxt = (idx + 1) % n
            val v = ring[idx]
            ring[idx] = (ring[idx] + ring[nxt]) * 0.5f * decay
            b[i] = v * 0.8f
            idx = nxt
        }
        return b
    }

    private fun writeWav(f: File, data: FloatArray, loop: Boolean) {
        var peak = 0.0001f
        for (v in data) peak = maxOf(peak, abs(v))
        val norm = 0.85f / peak
        val pcm = ByteBuffer.allocate(data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in data.indices) {
            val edge = if (loop) 1f else minOf(1f, i / 32f, (data.size - 1 - i) / 256f)
            pcm.putShort((data[i] * norm * edge * 32767f).toInt().coerceIn(-32768, 32767).toShort())
        }
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray()).putInt(36 + data.size * 2).put("WAVE".toByteArray())
        h.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(SR).putInt(SR * 2).putShort(2).putShort(16)
        h.put("data".toByteArray()).putInt(data.size * 2)
        FileOutputStream(f).use {
            it.write(h.array())
            it.write(pcm.array())
        }
    }
}
