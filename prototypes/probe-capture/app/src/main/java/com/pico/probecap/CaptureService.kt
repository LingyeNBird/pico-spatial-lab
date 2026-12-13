package com.pico.probecap

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service (type mediaProjection, required on Android 14+). Mirrors the default display into an
 * ImageReader, grabs frames at 1.5 s / 4 s / 7 s, saves them as PNG with pixel statistics, then stops.
 */
class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var saved = 0
    private var stamp = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
        val label = intent?.getStringExtra(EXTRA_LABEL) ?: "?"
        try {
            goForeground()
        } catch (t: Throwable) {
            Probe.log("startForeground 失败：$t")
            stopSelf()
            return START_NOT_STICKY
        }
        if (code != Activity.RESULT_OK || data == null) {
            Probe.log("没有拿到录屏授权（resultCode=$code, data=${data != null}）")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            start(code, data, label)
        } catch (t: Throwable) {
            Probe.log("开始录屏失败：$t")
            cleanup()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, "录屏探针", NotificationManager.IMPORTANCE_LOW))
        val n =
            (if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CH) else @Suppress("DEPRECATION") Notification.Builder(this))
                .setContentTitle("录屏探针")
                .setContentText("正在截取画面")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION) else startForeground(1, n)
    }

    private fun start(code: Int, data: Intent, label: String) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data) ?: throw IllegalStateException("getMediaProjection 返回 null")
        projection = mp
        val t = HandlerThread("probe-cap").also { it.start() }
        thread = t
        val h = Handler(t.looper)
        handler = h
        mp.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    Probe.log("系统停止了录屏（MediaProjection.onStop）")
                }
            },
            h,
        )

        val (w, hgt, dpi) = displaySize()
        describeDisplays()
        Probe.log("开始录屏：标签=$label，虚拟显示 ${w}x$hgt @${dpi}dpi")
        stamp = SimpleDateFormat("HHmmss", Locale.US).format(Date()) + "_" + label
        val r = ImageReader.newInstance(w, hgt, PixelFormat.RGBA_8888, 3)
        reader = r
        display = mp.createVirtualDisplay("probe-cap", w, hgt, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, h)
        Probe.log("createVirtualDisplay → ${display != null}")

        for ((i, delay) in listOf(1500L, 4000L, 7000L).withIndex()) h.postDelayed({ grab(i) }, delay)
        h.postDelayed({
            Probe.log("截取结束，共保存 $saved 张")
            cleanup()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            Probe.showResults(this)
        }, 8000L)
    }

    private fun grab(i: Int) {
        val r = reader ?: return
        val img =
            try {
                r.acquireLatestImage()
            } catch (t: Throwable) {
                Probe.log("第 ${i + 1} 帧：acquireLatestImage 出错 $t")
                null
            }
        if (img == null) {
            Probe.log("第 ${i + 1} 帧：没有新画面（acquireLatestImage=null）")
            return
        }
        try {
            val plane = img.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val padW = rowStride / pixelStride
            val full = Bitmap.createBitmap(padW, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val bmp = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
            val stats = Stats.of(bmp)
            val dir = File(getExternalFilesDir(null), "cap").also { it.mkdirs() }
            val f = File(dir, "cap_${stamp}_${i + 1}.png")
            FileOutputStream(f).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            saved++
            Probe.addFrame(f.absolutePath, "第 ${i + 1} 帧 ${img.width}x${img.height}：$stats")
            Probe.log("第 ${i + 1} 帧已保存：${f.absolutePath}\n    $stats")
        } catch (t: Throwable) {
            Probe.log("第 ${i + 1} 帧：保存失败 $t")
        } finally {
            img.close()
        }
    }

    private fun displaySize(): Triple<Int, Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val dm = resources.displayMetrics
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            Probe.log("maximumWindowMetrics=${b.width()}x${b.height()}，displayMetrics=${dm.widthPixels}x${dm.heightPixels} @${dm.densityDpi}")
            Triple(b.width().coerceAtLeast(16), b.height().coerceAtLeast(16), dm.densityDpi)
        } else {
            val m = DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            Triple(m.widthPixels, m.heightPixels, m.densityDpi)
        }
    }

    private fun describeDisplays() {
        try {
            val dmgr = getSystemService(DisplayManager::class.java)
            for (d in dmgr.displays) {
                val m = DisplayMetrics()
                @Suppress("DEPRECATION") d.getRealMetrics(m)
                Probe.log("显示器 #${d.displayId}「${d.name}」${m.widthPixels}x${m.heightPixels} @${m.densityDpi}dpi flags=${d.flags}")
            }
        } catch (t: Throwable) {
            Probe.log("列显示器失败：$t")
        }
    }

    private fun cleanup() {
        try { display?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        try { thread?.quitSafely() } catch (_: Throwable) {}
        display = null; reader = null; projection = null; thread = null
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        const val EXTRA_LABEL = "label"
        private const val CH = "probe"
    }
}

/** Pixel statistics that tell "real room captured" from "only virtual content / black". */
object Stats {
    fun of(b: Bitmap): String {
        val step = maxOf(1, minOf(b.width, b.height) / 200)
        var n = 0; var black = 0; var transparent = 0; var sr = 0L; var sg = 0L; var sb = 0L
        val buckets = HashSet<Int>()
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                val a = p ushr 24 and 0xff; val r = p shr 16 and 0xff; val g = p shr 8 and 0xff; val bl = p and 0xff
                n++
                if (a < 8) transparent++
                if (r < 8 && g < 8 && bl < 8) black++
                sr += r; sg += g; sb += bl
                buckets.add((r shr 4 shl 8) or (g shr 4 shl 4) or (bl shr 4))
                x += step
            }
            y += step
        }
        if (n == 0) return "空图"
        return "均色 RGB(${sr / n},${sg / n},${sb / n})，纯黑 ${black * 100 / n}%，透明 ${transparent * 100 / n}%，颜色种类约 ${buckets.size}（采样 $n 点）"
    }
}
