package com.pico.probecap

import android.app.Activity
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Plain Android activity (opens as an ordinary 2D window).
 *  - mode "request": asks for screen-capture consent, hands the token to CaptureService, then stays as the result view.
 *  - mode "show": just shows the frames captured so far.
 */
class CaptureActivity : Activity() {
    private lateinit var list: LinearLayout
    private var label = "?"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        label = intent.getStringExtra(CaptureService.EXTRA_LABEL) ?: "?"
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24); setBackgroundColor(Color.rgb(30, 30, 34)) }
        root.addView(Button(this).apply { text = "再截一次（$label）"; setOnClickListener { request() } })
        root.addView(Button(this).apply { text = "刷新结果"; setOnClickListener { render() } })
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        Probe.resultActivity = this
        if (intent.getStringExtra(MODE) == "request") request() else render()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        render()
    }

    override fun onDestroy() {
        if (Probe.resultActivity === this) Probe.resultActivity = null
        super.onDestroy()
    }

    private fun request() {
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            Probe.log("请求录屏授权（标签=$label）")
            @Suppress("DEPRECATION") startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
        } catch (t: Throwable) {
            Probe.log("createScreenCaptureIntent 失败：$t")
            render()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ) return
        Probe.log("授权结果：resultCode=$resultCode（${if (resultCode == RESULT_OK) "同意" else "拒绝/取消"}）")
        val svc =
            Intent(this, CaptureService::class.java)
                .putExtra(CaptureService.EXTRA_CODE, resultCode)
                .putExtra(CaptureService.EXTRA_DATA, data)
                .putExtra(CaptureService.EXTRA_LABEL, label)
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc) else startService(svc)
        } catch (t: Throwable) {
            Probe.log("启动录屏服务失败：$t")
        }
        render()
    }

    fun render() {
        runOnUiThread {
            list.removeAllViews()
            list.addView(TextView(this).apply { setTextColor(Color.WHITE); textSize = 13f; text = Probe.logText() })
            for ((path, desc) in Probe.frames().reversed()) {
                list.addView(TextView(this).apply { setTextColor(Color.rgb(255, 220, 120)); textSize = 14f; text = "$desc\n$path" })
                val bmp = try { BitmapFactory.decodeFile(path) } catch (_: Throwable) { null }
                if (bmp != null) list.addView(ImageView(this).apply { setImageBitmap(bmp); adjustViewBounds = true })
            }
        }
    }

    companion object {
        const val MODE = "mode"
        private const val REQ = 4242
    }
}
