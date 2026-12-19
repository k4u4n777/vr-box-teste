package com.example.vrtracker

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private lateinit var serial: ImuSerial
    private var lastSend = 0L

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            serial.start()
        }
    }

    inner class Bridge {
        @JavascriptInterface
        fun connect() {
            runOnUiThread { serial.start() }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        val ctl = WindowInsetsControllerCompat(window, window.decorView)
        ctl.hide(WindowInsetsCompat.Type.systemBars())
        ctl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("file:///android_asset/vr.html")
        setContentView(web)

        serial = ImuSerial(this) { q -> push(q) }

        val filter = IntentFilter(ImuSerial.ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
        serial.start()
    }

    private fun push(q: Quat) {
        val now = System.currentTimeMillis()
        if (now - lastSend < 16) return
        lastSend = now
        val js = String.format(Locale.US, "setQuat(%.5f,%.5f,%.5f,%.5f)", q.w, q.x, q.y, q.z)
        web.post { web.evaluateJavascript(js, null) }
    }

    override fun onDestroy() {
        super.onDestroy()
        serial.stop()
        unregisterReceiver(usbReceiver)
        web.destroy()
    }
}
