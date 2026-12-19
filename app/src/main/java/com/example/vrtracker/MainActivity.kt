package com.example.vrtracker

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.Locale
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private lateinit var web: WebView
    private lateinit var serial: ImuSerial
    private val tracker = HeadTracker()
    private lateinit var hand: HandTracker
    private val framePending = java.util.concurrent.atomic.AtomicBoolean(false)
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var lastSend = 0L

    private val camPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    private val picker = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        fileCb?.onReceiveValue(if (uri != null) arrayOf(uri) else null)
        fileCb = null
    }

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

        @JavascriptInterface
        fun startHand() {
            runOnUiThread { hand.start() }
        }

        @JavascriptInterface
        fun stopHand() {
            runOnUiThread { hand.stop() }
        }

        @JavascriptInterface
        fun setPass(on: Boolean) {
            runOnUiThread { hand.setFrames(on) }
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
        web.settings.domStorageEnabled = true
        web.addJavascriptInterface(Bridge(), "Android")
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) {
                runOnUiThread { request.grant(request.resources) }
            }

            override fun onShowFileChooser(
                w: WebView,
                cb: ValueCallback<Array<Uri>>,
                p: FileChooserParams
            ): Boolean {
                fileCb?.onReceiveValue(null)
                fileCb = cb
                picker.launch("video/*")
                return true
            }
        }
        camPerm.launch(Manifest.permission.CAMERA)
        web.loadUrl("file:///android_asset/vr.html")
        setContentView(web)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.goBack&&goBack())") { r ->
                    if (r != "true") finish()
                }
            }
        })

        serial = ImuSerial(this) { q ->
            tracker.onImu(q)
            push(tracker.orientation())
        }

        hand = HandTracker(
            this,
            { m -> js("setHandStatus(" + JSONObject.quote(m) + ")") },
            { l -> pushHands(l) },
            { b -> pushFrame(b) }
        )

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

    private fun js(code: String) {
        web.post { web.evaluateJavascript(code, null) }
    }

    private fun pushFrame(b64: String) {
        if (!framePending.compareAndSet(false, true)) return
        web.post { web.evaluateJavascript("setFrame('$b64')") { framePending.set(false) } }
    }

    private fun pushHands(l: List<FloatArray>) {
        val sb = StringBuilder("setHands([")
        for ((h, a) in l.withIndex()) {
            if (h > 0) sb.append(',')
            sb.append('[')
            for (i in a.indices) {
                if (i > 0) sb.append(',')
                sb.append(String.format(Locale.US, "%.4f", a[i]))
            }
            sb.append(']')
        }
        js(sb.append("])").toString())
    }

    override fun onDestroy() {
        super.onDestroy()
        hand.stop()
        serial.stop()
        unregisterReceiver(usbReceiver)
        web.destroy()
    }
}
