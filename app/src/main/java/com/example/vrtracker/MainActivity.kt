package com.example.vrtracker

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import kotlin.math.PI

class MainActivity : ComponentActivity() {

    private val tracker = HeadTracker()
    private lateinit var info: TextView
    private lateinit var serial: ImuSerial
    private var lastUi = 0L

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            serial.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        info = TextView(this).apply {
            textSize = 20f
            text = "Aguardando o Arduino..."
        }
        val connect = Button(this).apply {
            text = "Conectar"
            setOnClickListener { serial.start() }
        }
        val recenter = Button(this).apply {
            text = "Recentralizar"
            setOnClickListener { tracker.recenter() }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 48, 48, 48)
            addView(info)
            addView(connect)
            addView(recenter)
        })

        serial = ImuSerial(this) { q ->
            tracker.onImu(q)
            val now = System.currentTimeMillis()
            if (now - lastUi > 100) {
                lastUi = now
                runOnUiThread { showOrientation() }
            }
        }

        val filter = IntentFilter(ImuSerial.ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }
        serial.start()
    }

    private fun showOrientation() {
        val q = tracker.orientation()
        val yawDeg = q.yaw() * 180.0 / PI
        info.text = "w=%.3f  x=%.3f  y=%.3f  z=%.3f\nyaw = %.1f°".format(q.w, q.x, q.y, q.z, yawDeg)
    }

    override fun onDestroy() {
        super.onDestroy()
        serial.stop()
        unregisterReceiver(usbReceiver)
    }
}
