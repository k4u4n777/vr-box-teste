package com.example.vrtracker

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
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
import java.io.File
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class HandTracker(
    private val activity: ComponentActivity,
    private val onStatus: (String) -> Unit,
    private val onHand: (FloatArray?) -> Unit
) {
    private var landmarker: HandLandmarker? = null
    private var provider: ProcessCameraProvider? = null
    private val exec = Executors.newSingleThreadExecutor()
    @Volatile private var active = false

    fun start() {
        if (active) {
            onStatus("")
            return
        }
        active = true
        thread(isDaemon = true) {
            try {
                onStatus("Preparando o modelo da mão...")
                landmarker = create(modelFile())
                activity.runOnUiThread { bindCamera() }
            } catch (e: Throwable) {
                active = false
                onStatus("Mão indisponível: $e")
            }
        }
    }

    fun stop() {
        active = false
        try {
            provider?.unbindAll()
            landmarker?.close()
        } catch (e: Throwable) {
        }
        landmarker = null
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
                .setNumHands(1)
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

    private fun bindCamera() {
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
                onStatus("")
            } catch (e: Throwable) {
                active = false
                onStatus("Mão indisponível: $e")
            }
        }, ContextCompat.getMainExecutor(activity))
    }

    private fun analyze(img: ImageProxy) {
        try {
            val lm = landmarker ?: return
            var bmp = img.toBitmap()
            val rot = img.imageInfo.rotationDegrees
            if (rot != 0) {
                val m = Matrix()
                m.postRotate(rot.toFloat())
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            val res = lm.detectForVideo(BitmapImageBuilder(bmp).build(), SystemClock.uptimeMillis())
            val hand = res.landmarks().firstOrNull()
            if (hand == null) {
                onHand(null)
            } else {
                val a = FloatArray(63)
                for (i in 0 until 21) {
                    a[i * 3] = hand[i].x()
                    a[i * 3 + 1] = hand[i].y()
                    a[i * 3 + 2] = hand[i].z()
                }
                onHand(a)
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
