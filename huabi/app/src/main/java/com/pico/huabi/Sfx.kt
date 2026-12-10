package com.pico.huabi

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
 * Procedural sound effects (no audio assets): WAVs are synthesised at startup into filesDir/sfx.
 * Preferred playback = PICO spatial audio (AudioResource FROM_STORAGE + ObjectAudioComponent on an emitter
 * entity in the Stage). Fallback = Android SoundPool (not spatial).
 */
object Sfx {
    private const val SR = 22050
    val NAMES = listOf("roll", "seal", "cut", "splash", "throw", "fall", "peek", "eat", "burst", "gong", "spawn", "stamp", "grab")

    private val files = HashMap<String, File>()
    private var pool: SoundPool? = null
    private val poolIds = HashMap<String, Int>()

    private val spatialRes = HashMap<String, AudioResource>()
    private val controllers = HashMap<String, AudioPlayerController>()
    private val emitters = HashSet<Long>()

    /** true → try spatial audio first. Toggle in 黄历 debug section. */
    @Volatile var spatial = true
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
                HLog.i("音效：已合成 ${NAMES.size} 个程序音效（SoundPool 备用通道就绪）")
            }
        }.start()
    }

    /** Call off the main thread after the Stage exists. */
    fun loadSpatial() {
        if (spatialReady) return
        var okCount = 0
        for (n in NAMES) {
            val f = files[n] ?: continue
            val r = guard("AudioResource.load($n, FROM_STORAGE)") { AudioResource.load(n, f.absolutePath, LoadType.FROM_STORAGE) }
            if (r != null) {
                spatialRes[n] = r
                okCount++
            }
        }
        spatialReady = okCount > 0
        if (spatialReady) HLog.ok("空间音效：$okCount/${NAMES.size} 个 AudioResource 已加载（FROM_STORAGE）")
        else HLog.w("空间音效加载失败 → 用 SoundPool（非空间）")
    }

    fun makeEmitter(e: Entity) {
        guard("ObjectAudioComponent") {
            e.components.set(ObjectAudioComponent())
            emitters += e.id
        }
    }

    /** Play [name] at [emitter] (spatial) or through SoundPool. Safe to call every frame. */
    fun play(name: String, emitter: Entity? = null, vol: Float = 1f) {
        if (!Settings.soundOn) return
        if (spatial && spatialReady && emitter != null && emitter.id in emitters) {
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
                } ?: false
            if (ok) return
        }
        val p = pool ?: return
        val id = poolIds[name] ?: return
        p.play(id, vol, vol, 1, 0, 1f)
    }

    /** Stage is going away: close controllers (resources are kept). */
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
        return when (n) {
            "roll" -> { // paper / silk rustle sweeping up
                val b = buf(0.42f)
                var lp = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    val a = 0.1f + 0.9f * lp(t, 0.15f) * (1f - t)
                    lp += (noise() - lp) * (0.08f + 0.5f * t)
                    b[i] = lp * a * (0.6f + 0.4f * sin(t * 90f))
                }
                b
            }
            "seal" -> { // low drum + wood block "笃"
                val b = buf(0.6f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val f = 70f + 60f * exp(-s * 18f)
                    val drum = sin(2f * PI.toFloat() * f * s) * exp(-s * 7f)
                    val wood = sin(2f * PI.toFloat() * 820f * s) * exp(-s * 45f) * 0.6f
                    b[i] = drum * 0.9f + wood
                }
                b
            }
            "stamp" -> { // bright two-note pluck (朱印)
                val a = pluck(buf(1.2f), 392f, rnd, 0.996f)
                val c = pluck(buf(1.2f), 587f, rnd, 0.995f)
                FloatArray(a.size) { (a[it] + c[it] * 0.8f) * 0.7f }
            }
            "cut" -> { // swish + metallic ring
                val b = buf(0.35f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * 0.6f
                    b[i] = lp * exp(-s * 25f) * 0.8f + sin(2f * PI.toFloat() * 2300f * s) * exp(-s * 14f) * 0.35f
                }
                b
            }
            "splash" -> {
                val b = buf(0.4f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * (0.25f * exp(-s * 6f) + 0.03f)
                    b[i] = lp * exp(-s * 9f) * 2.2f
                }
                b
            }
            "grab" -> {
                val b = buf(0.18f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    b[i] = sin(2f * PI.toFloat() * (300f + 900f * s) * s) * exp(-s * 20f) * 0.6f
                }
                b
            }
            "throw" -> { // whoosh
                val b = buf(0.4f)
                var lp = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    lp += (noise() - lp) * (0.05f + 0.3f * t)
                    b[i] = lp * sin(PI.toFloat() * t) * 2.0f
                }
                b
            }
            "fall" -> { // descending eerie whistle into the painting
                val b = buf(1.1f)
                var ph = 0f
                for (i in b.indices) {
                    val t = i.toFloat() / b.size
                    val f = 950f * (1f - t) + 180f * t + 12f * sin(t * 60f)
                    ph += 2f * PI.toFloat() * f / SR
                    b[i] = sin(ph) * (1f - t) * 0.45f
                }
                b
            }
            "peek" -> pluck(buf(1.4f), 147f, rnd, 0.997f) // low guqin-like pluck: a yao is at the frame
            "spawn" -> pluck(buf(0.8f), 294f, rnd, 0.993f).also { a -> for (i in a.indices) a[i] *= 0.5f }
            "eat" -> { // low growl
                val b = buf(0.6f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    val saw = ((s * 68f) % 1f) * 2f - 1f
                    b[i] = (saw * 0.5f + noise() * 0.25f) * sin(PI.toFloat() * s / 0.6f) * (0.7f + 0.3f * sin(s * 40f))
                }
                b
            }
            "burst" -> {
                val b = buf(1.1f)
                var lp = 0f
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    lp += (noise() - lp) * 0.2f
                    b[i] = lp * exp(-s * 3.5f) * 1.6f + sin(2f * PI.toFloat() * (55f + 40f * exp(-s * 8f)) * s) * exp(-s * 3f)
                }
                b
            }
            "gong" -> {
                val b = buf(2.6f)
                val partials = floatArrayOf(1f, 1.48f, 2.03f, 2.74f, 3.1f)
                for (i in b.indices) {
                    val s = i.toFloat() / SR
                    var v = 0f
                    partials.forEachIndexed { k, p -> v += sin(2f * PI.toFloat() * 110f * p * s) * exp(-s * (1.2f + k * 0.8f)) / (k + 1) }
                    b[i] = v * 0.7f
                }
                b
            }
            else -> buf(0.05f)
        }
    }

    private fun lp(t: Float, attack: Float) = (t / attack).coerceAtMost(1f)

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
        // short fade-in/out against clicks
        for (i in data.indices) {
            val edge = minOf(1f, i / 64f, (data.size - 1 - i) / 256f)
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
