package com.pico.spike.windows

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * AudioRecord level meter + simple clap / burst detector.
 *
 * Frame = 20 ms @ 16 kHz mono PCM16. Per frame we compute RMS -> dBFS.
 * Noise floor = slow EMA of dB while no burst is in progress.
 * Burst onset: dB crosses above max(noise + 15 dB, -45 dBFS).
 * Burst classified as "CLAP" if it falls back below threshold within 200 ms,
 * otherwise "SUSTAINED" (speech / continuous noise, not counted).
 * Refractory 200 ms after a clap.
 */
object Mic {
    private const val SR = 16000
    private const val FRAME = 320 // 20 ms

    var running by mutableStateOf(false)
    var levelDb by mutableFloatStateOf(-90f)
    var level01 by mutableFloatStateOf(0f)
    var peak01 by mutableFloatStateOf(0f)
    var noiseDb by mutableFloatStateOf(-90f)
    var thresholdDb by mutableFloatStateOf(-45f)
    var claps by mutableIntStateOf(0)
    var sustained by mutableIntStateOf(0)
    var lastClapDb by mutableFloatStateOf(0f)
    var fps by mutableIntStateOf(0)
    var silenced by mutableStateOf("n/a")
    var info by mutableStateOf("-")

    @Volatile private var stopFlag = false
    private var thread: Thread? = null

    fun hasPermission(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(ctx: Context) {
        if (running) return
        if (!hasPermission(ctx)) {
            Hub.log("MIC", "start refused: RECORD_AUDIO not granted")
            return
        }
        val minBuf =
            AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) {
            Hub.log("MIC", "getMinBufferSize error $minBuf")
            return
        }
        val rec =
            try {
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    SR,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    max(minBuf, FRAME * 2 * 8),
                )
            } catch (t: Throwable) {
                Hub.log("MIC", "AudioRecord ctor threw $t")
                return
            }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            Hub.log("MIC", "AudioRecord not initialized (state=${rec.state})")
            rec.release()
            return
        }
        stopFlag = false
        running = true
        info = "SR=$SR minBuf=$minBuf"
        thread = Thread({ loop(rec) }, "spike-mic").also { it.start() }
    }

    fun stop() {
        stopFlag = true
    }

    fun resetCounters() {
        claps = 0
        sustained = 0
        Hub.log("MIC", "counters reset")
    }

    private fun loop(rec: AudioRecord) {
        val buf = ShortArray(FRAME)
        try {
            rec.startRecording()
            Hub.log("MIC", "startRecording -> recordingState=${rec.recordingState} (3=RECORDING)")
            var noise = Float.NaN
            var inBurst = false
            var burstStart = 0L
            var burstPeak = -90f
            var lastClapAt = 0L
            var frames = 0
            var secStart = SystemClock.elapsedRealtime()
            var readErrLogged = false
            var lastSilenced: Boolean? = null
            while (!stopFlag) {
                val n = rec.read(buf, 0, FRAME)
                if (n <= 0) {
                    if (!readErrLogged) {
                        Hub.log("MIC", "read error $n")
                        readErrLogged = true
                    }
                    Thread.sleep(10)
                    continue
                }
                var sum = 0.0
                for (i in 0 until n) {
                    val v = buf[i].toDouble()
                    sum += v * v
                }
                val rms = sqrt(sum / n)
                val db = (20.0 * log10(max(rms, 1.0) / 32768.0)).toFloat()
                val now = SystemClock.elapsedRealtime()

                if (noise.isNaN()) noise = db
                val thr = max(noise + 15f, -45f)

                if (!inBurst) {
                    noise = noise * 0.97f + db * 0.03f
                    if (db > thr && now - lastClapAt > 200) {
                        inBurst = true
                        burstStart = now
                        burstPeak = db
                    }
                } else {
                    burstPeak = max(burstPeak, db)
                    val dur = now - burstStart
                    if (db < thr) {
                        inBurst = false
                        if (dur <= 200) {
                            claps++
                            lastClapDb = burstPeak
                            lastClapAt = now
                            Hub.log("MIC", "CLAP #$claps peak=%.1f dBFS dur=${dur}ms noise=%.1f".format(burstPeak, noise))
                        } else {
                            sustained++
                            Hub.log("MIC", "SUSTAINED sound dur=${dur}ms peak=%.1f dBFS (not a clap)".format(burstPeak))
                        }
                    } else if (dur > 3000) {
                        // very long sound: let the noise floor adapt
                        inBurst = false
                        sustained++
                        noise = db
                        Hub.log("MIC", "SUSTAINED >3s, noise floor re-based to %.1f".format(db))
                    }
                }

                val l = ((db + 60f) / 60f).coerceIn(0f, 1f)
                levelDb = db
                level01 = l
                peak01 = max(l, peak01 - 0.01f)
                noiseDb = noise
                thresholdDb = thr

                frames++
                if (now - secStart >= 1000) {
                    fps = frames
                    frames = 0
                    secStart = now
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val s = rec.activeRecordingConfiguration?.isClientSilenced
                        silenced = s?.toString() ?: "null"
                        if (s != lastSilenced) {
                            Hub.log("MIC", "isClientSilenced=$s")
                            lastSilenced = s
                        }
                    } else {
                        silenced = "API<29"
                    }
                }
            }
        } catch (t: Throwable) {
            Hub.log("MIC", "loop error $t")
        } finally {
            try {
                rec.stop()
            } catch (_: Throwable) {}
            rec.release()
            running = false
            level01 = 0f
            Hub.log("MIC", "stopped")
        }
    }
}
