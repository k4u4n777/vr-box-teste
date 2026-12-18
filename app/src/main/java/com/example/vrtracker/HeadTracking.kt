package com.example.vrtracker

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import org.opencv.calib3d.Calib3d
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.MatOfPoint2f
import org.opencv.core.MatOfPoint3f
import org.opencv.core.Point3
import org.opencv.objdetect.ArucoDetector
import org.opencv.objdetect.DetectorParameters
import org.opencv.objdetect.Objdetect
import org.opencv.objdetect.RefineParameters
import kotlin.concurrent.thread
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Quat(val w: Double, val x: Double, val y: Double, val z: Double) {
    operator fun times(o: Quat) = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w
    )

    fun normalized(): Quat {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return Quat(w / n, x / n, y / n, z / n)
    }

    fun yaw(): Double = atan2(2 * (w * z + x * y), 1 - 2 * (y * y + z * z))

    companion object {
        val ID = Quat(1.0, 0.0, 0.0, 0.0)
        fun yawRot(a: Double) = Quat(cos(a / 2), 0.0, 0.0, sin(a / 2))
    }
}

class HeadTracker {
    @Volatile private var imu = Quat.ID
    @Volatile private var corr = Quat.ID
    private val alpha = 0.05

    fun onImu(q: Quat) { imu = q }

    fun orientation(): Quat = (corr * imu).normalized()

    fun onCameraYaw(measuredYaw: Double) {
        var err = measuredYaw - orientation().yaw()
        err = atan2(sin(err), cos(err))
        corr = (Quat.yawRot(err * alpha) * corr).normalized()
    }

    fun recenter() { corr = Quat.yawRot(-imu.yaw()) }
}

class ImuSerial(private val ctx: Context, private val onQuat: (Quat) -> Unit) {
    @Volatile private var running = false

    fun start() {
        if (running) return
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val driver = UsbSerialProber.getDefaultProber().findAllDrivers(mgr).firstOrNull() ?: return

        if (!mgr.hasPermission(driver.device)) {
            val i = Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName)
            val pi = PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE)
            mgr.requestPermission(driver.device, pi)
            return
        }

        val conn = mgr.openDevice(driver.device) ?: return
