package com.example.vrtracker

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class HandTracker(
    private val activity: ComponentActivity,
    private val onStatus: (String) -> Unit,
    private val onHand: (List<FloatArray>) -> Unit,
    private val onFrame: (String) -> Unit
) {
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var hands = false
    @Volatile private var frames = false
    @Volatile private var bound = false
    private var lastFrame = 0L

    fun start() {
        if (hands) {
            onStatus("")
            return
        }
        hands = true
        thread(isDaemon = true) {
            try {
                onStatus("Preparando o modelo da mão...")
                landmarker = create(modelFile())
                activity.runOnUiThread { ensureCamera(true) }
            } catch (e: Throwable) {
                hands = false
                onStatus("Mão indisponível: $e")
            }
        }
    }

    fun stop() {
        hands = false
        try {
            landmarker?.close()
        } catch (e: Throwable) {
        }
        landmarker = null
        if (!frames) unbind()
    }

    fun setFrames(on: Boolean) {
        frames = on
        if (on) {
            activity.runOnUiThread { ensureCamera(false) }
        } else if (!hands) {
            unbind()
        }
    }

    private fun modelFile(): File {
        val f = File(activity.filesDir, "hand_landmarker.task")
        if (f.exists() && f.length() > 1_000_000) return f
        onStatus("Baixando o modelo da mão (só na primeira vez)...")
        val tmp = File(activity.filesDir, "hand.tmp")
        URL(MODEL_URL).openStream().use { i ->
            tmp.outputStream().use { o -> i.copyTo(o) }
        }
        tmp.renameTo(f)
        return f
    }

    private fun create(f: File): HandLandmarker {
        val bytes = f.readBytes()
        val buf = ByteBuffer.allocateDirect(bytes.size)
        buf.put(bytes)
        buf.rewind()

        fun build(d: Delegate): HandLandmarker {
            val base = BaseOptions.builder()
                .setModelAssetBuffer(buf)
                .setDelegate(d)
                .build()
            val opts = HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(base)
                .setRunningMode(RunningMode.VIDEO)
                .setNumHands(2)
                .build()
            return HandLandmarker.createFromOptions(activity, opts)
        }

        return try {
            build(Delegate.GPU)
        } catch (e: Throwable) {
            buf.rewind()
            build(Delegate.CPU)
        }
    }

    private fun ensureCamera(report: Boolean) {
        if (bound) {
            if (report) onStatus("")
            return
        }
        val fut = ProcessCameraProvider.getInstance(activity)
        fut.addListener({
            try {
                val p = fut.get()
                provider = p
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analysis.setAnalyzer(exec) { img -> analyze(img) }
                p.unbindAll()
                p.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                bound = true
                if (report) onStatus("")
            } catch (e: Throwable) {
                hands = false
                onStatus("Mão indisponível: $e")
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    private fun unbind() {
        activity.runOnUiThread {
            try {
                provider?.unbindAll()
            } catch (e: Throwable) {
            }
            bound = false
        }
    }

    private fun analyze(img: ImageProxy) {
        try {
            val doHands = hands
            val lm = landmarker
            val sendFrame = frames && SystemClock.uptimeMillis() - lastFrame > 70
            if (!sendFrame && (!doHands || lm == null)) return

            var bmp = img.toBitmap()
            val rot = img.imageInfo.rotationDegrees
            if (rot != 0) {
                val m = Matrix()
                m.postRotate(rot.toFloat())
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }

            if (sendFrame) {
                lastFrame = SystemClock.uptimeMillis()
                val small = Bitmap.createScaledBitmap(bmp, 320, 240, true)
                val out = ByteArrayOutputStream()
                small.compress(Bitmap.CompressFormat.JPEG, 55, out)
                onFrame(Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
            }

            if (doHands && lm != null) {
                val res = lm.detectForVideo(BitmapImageBuilder(bmp).build(), SystemClock.uptimeMillis())
                val list = res.landmarks().map { hand ->
                    val a = FloatArray(63)
                    for (i in 0 until 21) {
                        a[i * 3] = hand[i].x()
                        a[i * 3 + 1] = hand[i].y()
                        a[i * 3 + 2] = hand[i].z()
                    }
                    a
                }
                onHand(list)
            }
        } catch (e: Throwable) {
        } finally {
            img.close()
        }
    }

    companion object {
        const val MODEL_URL =
            "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
    }
}
