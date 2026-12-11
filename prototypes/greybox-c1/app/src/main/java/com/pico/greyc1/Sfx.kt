package com.pico.greyc1

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.LoadType
import com.pico.spatial.core.ecs.ObjectAudioComponent
import com.pico.spatial.core.ecs.audio.AudioPlayerController
import com.pico.spatial.core.ecs.resource.AudioResource
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * Procedural sound effects (same approach as huabi): WAVs are synthesised at startup into filesDir/sfx.
 * Spatial playback = AudioResource FROM_STORAGE + ObjectAudioComponent on an emitter entity in the set Volume
 * (so "叮" comes from the set). Fallback = SoundPool (not spatial).
 */
object Sfx {
    private const val SR = 22050
    val NAMES = listOf("ka", "ding", "pa", "dong", "pass", "kiss", "slate", "fall", "swat", "deny")

    private val files = HashMap<String, File>()
    private var pool: SoundPool? = null
    private val poolIds = HashMap<String, Int>()
    private val spatialRes = HashMap<String, AudioResource>()
    private val controllers = HashMap<String, AudioPlayerController>()
    private val emitters = HashSet<Long>()

    @Volatile var spatialReady = false
        private set

    fun init(ctx: Context) {
        Thread {
            guard("Sfx.synth") {
                val dir = File(ctx.filesDir, "sfx").apply { mkdirs() }
                for (n in NAMES) {
                    val f = File(dir, "$n.wav")
                    writeWav(f, synth(n))
                    files[n] = f
                }
                val p =
                    SoundPool.Builder()
                        .setMaxStreams(8)
                        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                        .build()
                for (n in NAMES) poolIds[n] = p.load(files[n]!!.absolutePath, 1)
                pool = p
                GLog.i("音效：已合成 ${NAMES.size} 个程序音效（SoundPool 就绪）")
            }
        }.start()
    }

    /** Call off the main thread once the set Volume exists. */
    fun loadSpatial() {
        if (spatialReady) return
        var okCount = 0
        for (n in NAMES) {
            val f = files[n] ?: continue
            val r = guard("AudioResource.load($n)") { AudioResource.load(n, f.absolutePath, LoadType.FROM_STORAGE) }
            if (r != null) {
                guard("toGlobal $n") { r.toGlobal() }
                spatialRes[n] = r
                okCount++
            }
        }
        spatialReady = okCount > 0
        if (spatialReady) GLog.ok("空间音效：$okCount/${NAMES.size} 个已加载（从片场方向发声）") else GLog.w("空间音效加载失败 → 用 SoundPool")
    }

    fun makeEmitter(e: Entity) {
        guard("ObjectAudioComponent") {
            e.components.set(ObjectAudioComponent())
            emitters += e.id
        }
    }

    /** Play [name] at [emitter] (spatial) or through SoundPool. */
    fun play(name: String, emitter: Entity? = null, vol: Float = 1f) {
        if (spatialReady && emitter != null && emitter.id in emitters) {
            val ok =
                guard("spatial play $name") {
                    val key = "${emitter.id}/$name"
                    var c = controllers[key]
                    if (c == null || !c.valid) {
                        val res = spatialRes[name] ?: return@guard false
                        c = emitter.prepareAudio(res)
                        controllers[key] = c
                    }
                    c.stop()
                    c.setVolume(vol)
                    c.play()
                    true
                } ?: false
            if (ok) return
        }
        val p = pool ?: return
        val id = poolIds[name] ?: return
        p.play(id, vol, vol, 1, 0, 1f)
    }

    fun releaseEmitters() {
        controllers.values.forEach { c -> guard("close audio controller") { c.stop(); c.close() } }
        controllers.clear()
        emitters.clear()
    }

    // ------------------------------------------------------------------ synthesis

    private fun synth(n: String): FloatArray {
        val rnd = Random(n.hashCode())
        fun buf(sec: Float) = FloatArray((sec * SR).toInt())
        fun noise() = rnd.nextFloat() * 2f - 1f
        val tau = 2f * PI.toFloat()
        return when (n) {
            "ka" -> { // 吸附：短促的木质"咔"
                val b = buf(0.09f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    b[i] = (sin(tau * 2400f * s) * 0.6f + noise() * 0.5f) * exp(-s * 90f)
                }
                b
            }
            "ding" -> { // 借位：清亮的"叮"
                val b = buf(0.9f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    b[i] = (sin(tau * 1568f * s) + 0.5f * sin(tau * 3136f * s) + 0.25f * sin(tau * 4700f * s)) * exp(-s * 5f)
                }
                b
            }
            "pa" -> { // 切播："啪"
                val b = buf(0.14f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * 0.7f
                    b[i] = lp * exp(-s * 45f) + sin(tau * 180f * s) * exp(-s * 60f) * 0.6f
                }
                b
            }
            "dong" -> { // NG："咚"
                val b = buf(0.6f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val f = 60f + 70f * exp(-s * 14f)
                    b[i] = sin(tau * f * s) * exp(-s * 6f)
                }
                b
            }
            "pass" -> { // 过：两个上行音
                val a = pluck(buf(0.9f), 523f, rnd, 0.996f)
                val c = pluck(buf(0.9f), 784f, rnd, 0.996f)
                val off = (0.12f * SR).toInt()
                FloatArray(a.size) { i -> a[i] * 0.7f + (if (i >= off) c[i - off] else 0f) * 0.7f }
            }
            "kiss" -> { // 吻上：三音和弦慢起
                val b = buf(1.6f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val env = (s / 0.15f).coerceAtMost(1f) * exp(-s * 1.6f)
                    b[i] = (sin(tau * 523f * s) + sin(tau * 659f * s) + sin(tau * 784f * s)) * env * 0.4f
                }
                b
            }
            "slate" -> { // 场记板："啪嗒"
                val b = buf(0.25f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * 0.9f
                    b[i] = lp * exp(-s * 35f) + sin(tau * 950f * s) * exp(-s * 50f) * 0.5f
                }
                b
            }
            "fall" -> { // 飘落：下滑哨音
                val b = buf(1.1f)
                var ph = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    val f = 900f * (1f - t) + 220f * t + 15f * sin(t * 50f)
                    ph += tau * f / SR
                    b[i] = sin(ph) * (1f - t) * 0.4f
                }
                b
            }
            "swat" -> { // 猫爪：呼——
                val b = buf(0.35f)
                var lp = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    lp += (noise() - lp) * (0.05f + 0.4f * t)
                    b[i] = lp * sin(PI.toFloat() * t) * 2f
                }
                b
            }
            "deny" -> { // 拒绝：低沉嗡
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

    private fun writeWav(f: File, data: FloatArray) {
        var peak = 0.0001f
        for (v in data) peak = maxOf(peak, kotlin.math.abs(v))
        val norm = 0.85f / peak
        val pcm = ByteBuffer.allocate(data.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in data.indices) {
            val edge = minOf(1f, i / 32f, (data.size - 1 - i) / 256f)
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
