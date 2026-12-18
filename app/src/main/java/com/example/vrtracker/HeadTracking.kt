package com.example.vrtracker

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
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

    fun onImu(q: Quat) {
        imu = q
    }

    fun orientation(): Quat = (corr * imu).normalized()

    fun onCameraYaw(measuredYaw: Double) {
        var err = measuredYaw - orientation().yaw()
        err = atan2(sin(err), cos(err))
        corr = (Quat.yawRot(err * alpha) * corr).normalized()
    }

    fun recenter() {
        corr = Quat.yawRot(-imu.yaw())
    }
}

class ImuSerial(private val ctx: Context, private val onQuat: (Quat) -> Unit) {
    @Volatile private var running = false

    fun start() {
        if (running) return
        val mgr = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val drivers = UsbSerialProber.getDefaultProber().findAllDrivers(mgr)
        if (drivers.isEmpty()) return
        val driver = drivers[0]

        if (!mgr.hasPermission(driver.device)) {
            askPermission(mgr, driver.device)
            return
        }

        val conn = mgr.openDevice(driver.device)
        if (conn == null) return

        val port = driver.ports[0]
        port.open(conn)
        port.setParameters(115200, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
        port.setDTR(true)

        running = true
        startReader(port)
    }

    private fun askPermission(mgr: UsbManager, device: UsbDevice) {
        val i = Intent(ACTION_USB_PERMISSION)
        i.setPackage(ctx.packageName)
        val pi = PendingIntent.getBroadcast(ctx, 0, i, PendingIntent.FLAG_MUTABLE)
        mgr.requestPermission(device, pi)
    }

    private fun startReader(port: UsbSerialPort) {
        thread(isDaemon = true) {
            val buf = ByteArray(256)
            val line = StringBuilder()
            while (running) {
                val n = try {
                    port.read(buf, 100)
                } catch (e: Exception) {
                    -1
                }
                if (n < 0) break
                for (k in 0 until n) {
                    val c = buf[k].toInt().toChar()
                    if (c == '\n') {
                        parse(line.toString())
                        line.setLength(0)
                    } else {
                        line.append(c)
                    }
                }
            }
            running = false
        }
    }

    fun stop() {
        running = false
    }

    private fun parse(s: String) {
        val p = s.trim().split(',')
        if (p.size != 4) return
        val v = p.mapNotNull { it.toDoubleOrNull() }
        if (v.size == 4) {
            onQuat(Quat(v[0], v[1], v[2], v[3]).normalized())
        }
    }

    companion object {
        const val ACTION_USB_PERMISSION = "com.example.vrtracker.USB_PERMISSION"
    }
}

class ArucoAnalyzer(private val onYaw: (Double) -> Unit) : ImageAnalysis.Analyzer {
    private val detector = ArucoDetector(
        Objdetect.getPredefinedDictionary(Objdetect.DICT_4X4_50),
        DetectorParameters(),
        RefineParameters()
    )
    private val h = MARKER_LEN / 2.0
    private val objPts = MatOfPoint3f(
        Point3(-h, h, 0.0),
        Point3(h, h, 0.0),
        Point3(h, -h, 0.0),
        Point3(-h, -h, 0.0)
    )

    override fun analyze(img: ImageProxy) {
        try {
            val plane = img.planes[0]
            val bytes = ByteArray(plane.buffer.remaining())
            plane.buffer.get(bytes)
            val full = Mat(img.height, plane.rowStride, CvType.CV_8UC1)
            full.put(0, 0, bytes)
            val gray = full.submat(0, img.height, 0, img.width)

            val corners = ArrayList<Mat>()
            val ids = Mat()
            detector.detectMarkers(gray, corners, ids)
            if (ids.empty()) return

            val f = img.width.toDouble()
            val cam = Mat.eye(3, 3, CvType.CV_64F)
            cam.put(0, 0, f)
            cam.put(1, 1, f)
            cam.put(0, 2, img.width / 2.0)
            cam.put(1, 2, img.height / 2.0)

            val rvec = Mat()
            val tvec = Mat()
            val ok = Calib3d.solvePnP(
                objPts,
                MatOfPoint2f(corners[0]),
                cam,
                MatOfDouble(0.0, 0.0, 0.0, 0.0),
                rvec,
                tvec,
                false,
                Calib3d.SOLVEPNP_IPPE_SQUARE
            )
            if (!ok) return

            val r = Mat()
            Calib3d.Rodrigues(rvec, r)
            val dx = r.get(2, 0)[0]
            val dz = r.get(2, 2)[0]
            onYaw(atan2(dx, -dz))
        } finally {
            img.close()
        }
    }

    companion object {
        const val MARKER_LEN = 0.15
    }
}
