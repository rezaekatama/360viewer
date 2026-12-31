package com.viewer360.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.viewer360.core.CameraId
import com.viewer360.core.CameraRig
import com.viewer360.core.CarDimensions
import com.viewer360.core.CarPose
import com.viewer360.core.GridLayout
import com.viewer360.core.SyntheticScene
import com.viewer360.core.V3
import java.util.Random

/** Fills a [SurfaceTexture] with the combined 2x2 picture. All methods are called on the main thread. */
interface FrameSource {
    /** When the latest picture was taken, for generated ones that do not keep up with the real time. */
    val pictureTimeMs: Long? get() = null

    fun start(target: SurfaceTexture)
    fun stop()
}

/** The head unit's surround camera, a single Camera2 device that delivers all four pictures in one frame. */
class CameraFrameSource(
    private val context: Context,
    private val cameraId: String,
    private val size: Pair<Int, Int>,
    /** Called on the main thread when the camera cannot be used after several attempts. */
    private val onFailure: (reason: String) -> Unit,
) : FrameSource {
    private val main = Handler(Looper.getMainLooper())
    private val manager = context.getSystemService(CameraManager::class.java)
    private var thread: HandlerThread? = null
    private var worker: Handler? = null

    // Touched on the worker thread only.
    private var device: CameraDevice? = null
    private var surface: Surface? = null
    private var attempts = 0

    override fun start(target: SurfaceTexture) {
        target.setDefaultBufferSize(size.first, size.second)
        val t = HandlerThread("camera").also { it.start() }
        thread = t
        worker = Handler(t.looper).also {
            it.post {
                surface = Surface(target)
                attempts = 0
                open()
            }
        }
    }

    override fun stop() {
        val t = thread ?: return
        worker?.removeCallbacksAndMessages(null)
        worker?.post {
            closeDevice()
            surface?.release()
            surface = null
        }
        t.quitSafely()
        // The texture is released right after this returns, so the camera has to be done with it.
        t.join(2000)
        thread = null
        worker = null
    }

    private fun closeDevice() {
        device?.close()
        device = null
    }

    @SuppressLint("MissingPermission") // checked in [unavailability] before this source is created
    private fun open() {
        attempts++
        try {
            manager.openCamera(cameraId, deviceCallback, worker)
        } catch (e: CameraAccessException) {
            retry("access ${e.reason}")
        } catch (e: IllegalArgumentException) {
            retry("unknown id")
        } catch (e: SecurityException) {
            retry("not permitted")
        }
    }

    /** The camera is often still busy right after boot or while another app lets go of it. */
    private fun retry(reason: String) {
        Log.w(TAG, "Camera $cameraId: $reason (attempt $attempts)")
        closeDevice()
        if (attempts < MAX_ATTEMPTS) worker?.postDelayed(::open, RETRY_MS)
        else main.post { if (thread != null) onFailure(reason) }
    }

    private val deviceCallback = object : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            val s = surface
            if (s == null) {
                camera.close()
                return
            }
            device = camera
            try {
                @Suppress("DEPRECATION") // the replacement needs API 28
                camera.createCaptureSession(listOf(s), sessionCallback, worker)
            } catch (e: CameraAccessException) {
                retry("session ${e.reason}")
            } catch (e: IllegalStateException) {
                retry("closed during setup")
            }
        }

        override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            retry("disconnected")
        }

        override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            retry("error $error")
        }
    }

    private val sessionCallback = object : CameraCaptureSession.StateCallback() {
        override fun onConfigured(session: CameraCaptureSession) {
            val s = surface ?: return
            try {
                val request = session.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                request.addTarget(s)
                session.setRepeatingRequest(request.build(), null, worker)
                attempts = 0
            } catch (e: CameraAccessException) {
                retry("request ${e.reason}")
            } catch (e: IllegalStateException) {
                retry("closed during setup")
            }
        }

        override fun onConfigureFailed(session: CameraCaptureSession) = retry("${size.first}x${size.second} not supported")
    }

    companion object {
        private const val MAX_ATTEMPTS = 5
        private const val RETRY_MS = 1000L

        /** Why the camera cannot be used at all, or null if it is worth trying. */
        fun unavailability(context: Context, cameraId: String): String? {
            if (context.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
                return context.getString(R.string.camera_no_permission)
            }
            // Vendor cameras may be missing from cameraIdList although they can be opened, so ask for this one directly.
            return try {
                context.getSystemService(CameraManager::class.java).getCameraCharacteristics(cameraId)
                null
            } catch (e: IllegalArgumentException) {
                context.getString(R.string.camera_missing, cameraId)
            } catch (e: CameraAccessException) {
                // Disabled or temporarily gone: let the source retry and report.
                null
            }
        }
    }
}

/** A generated car park, so that everything can be tried without cameras. */
class DemoFrameSource(private val rig: CameraRig, private val grid: GridLayout, private val scene: SyntheticScene = SyntheticScene(rig)) : FrameSource {
    private val main = Handler(Looper.getMainLooper())
    private var surface: Surface? = null

    override fun start(target: SurfaceTexture) {
        target.setDefaultBufferSize(WIDTH, HEIGHT)
        val s = Surface(target)
        surface = s
        Thread({
            val pixels = scene.renderGrid(WIDTH, HEIGHT, grid)
            val bitmap = Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            main.post {
                // Still the same session? The screen may have been left while this was calculating.
                if (surface === s && s.isValid) {
                    val canvas = s.lockCanvas(null)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                    s.unlockCanvasAndPost(canvas)
                }
            }
        }, "demo-picture").start()
    }

    override fun stop() {
        surface?.release()
        surface = null
    }

    private companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080
    }
}

/** A generated drive with a motorcycle and a car that come up from behind on [side], for trying the blind spot warning. */
class DemoTrafficSource(rig: CameraRig, private val grid: GridLayout, private val side: CameraId) : FrameSource {
    @Volatile
    override var pictureTimeMs: Long? = 0L
        private set

    private val scene = SyntheticScene(rig, open = true)
    private var surface: Surface? = null
    private var thread: Thread? = null

    override fun start(target: SurfaceTexture) {
        target.setDefaultBufferSize(WIDTH, HEIGHT)
        val s = Surface(target)
        surface = s
        thread = Thread({
            val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            var time = 0.0
            var last = SystemClock.uptimeMillis()
            while (!Thread.currentThread().isInterrupted && s.isValid) {
                val y = SPEED * time
                val pixels = scene.renderGrid(WIDTH, HEIGHT, grid, CarPose(0.0, y), listOf(vehicle(time, y)))
                try {
                    val canvas = s.lockCanvas(null)
                    bitmap.setPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                    pictureTimeMs = (time * 1000).toLong()
                    s.unlockCanvasAndPost(canvas)
                    Thread.sleep(20)
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (e: IllegalArgumentException) {
                    return@Thread // stopped meanwhile
                } catch (e: IllegalStateException) {
                    return@Thread
                }
                val now = SystemClock.uptimeMillis()
                // Slow devices see slow motion instead of jumps.
                time += minOf((now - last) / 1000.0, LONGEST_STEP)
                last = now
            }
        }, "demo-traffic").also { it.start() }
    }

    /** Comes closer, stays beside the car for a while and overtakes. Then it is the other one's turn. */
    private fun vehicle(time: Double, y: Double): SyntheticScene.Traffic {
        val t = time % ROUND
        val bike = (time / ROUND).toInt() % 2 == 0
        val ahead = when {
            t < 2.5 -> -9.8 + t * 2.8
            t < 5.5 -> -2.8
            else -> -2.8 + (t - 5.5) * 3.5
        }
        val beside = if (bike) 2.0 else 2.8
        return SyntheticScene.Traffic(if (side == CameraId.LEFT) -beside else beside, y + ahead, bike, if (bike) 0xb02a2a else 0x8c9299)
    }

    override fun stop() {
        thread?.interrupt()
        thread?.join(3000)
        thread = null
        surface?.release()
        surface = null
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720

        /** Metres per second. */
        const val SPEED = 8.0
        const val ROUND = 9.0
        const val LONGEST_STEP = 0.1
    }
}

/** A generated drive with crookedly mounted cameras, to try the calibration without mats. */
class DemoDriveSource(car: CarDimensions, private val grid: GridLayout) : FrameSource {
    /** Leaves the processor to the calibration while that is calculating. */
    @Volatile
    var paused = false

    private val scene: SyntheticScene
    private var surface: Surface? = null
    private var thread: Thread? = null

    init {
        val rnd = Random(3)
        fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
        val nominal = CameraRig.nominal(car)
        scene = SyntheticScene(CameraRig(car, nominal.cameras.mapValues { (_, c) ->
            c.copy(position = c.position + V3(j(.04), j(.04), j(.04)), yawDeg = c.yawDeg + j(6.0), pitchDeg = c.pitchDeg + j(6.0), rollDeg = j(3.0))
        }))
    }

    override fun start(target: SurfaceTexture) {
        target.setDefaultBufferSize(WIDTH, HEIGHT)
        val s = Surface(target)
        surface = s
        thread = Thread({
            val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            var travelled = 0.0
            var last = SystemClock.uptimeMillis()
            while (!Thread.currentThread().isInterrupted && s.isValid) {
                val pixels = scene.renderGrid(WIDTH, HEIGHT, grid, CarPose(0.0, travelled - TRACK / 2))
                try {
                    val canvas = s.lockCanvas(null)
                    bitmap.setPixels(pixels, 0, WIDTH, 0, 0, WIDTH, HEIGHT)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                    s.unlockCanvasAndPost(canvas)
                    do Thread.sleep(30) while (paused)
                } catch (e: InterruptedException) {
                    return@Thread
                } catch (e: IllegalArgumentException) {
                    return@Thread // stopped meanwhile
                } catch (e: IllegalStateException) {
                    return@Thread
                }
                val now = SystemClock.uptimeMillis()
                // Slow devices see the car crawl instead of jump.
                travelled = (travelled + minOf(SPEED * (now - last) / 1000, LONGEST_STEP)) % TRACK
                last = now
            }
        }, "demo-drive").also { it.start() }
    }

    override fun stop() {
        thread?.interrupt()
        thread?.join(3000)
        thread = null
        surface?.release()
        surface = null
    }

    private companion object {
        const val WIDTH = 1280
        const val HEIGHT = 720

        /** Free road in the generated car park, in metres. */
        const val TRACK = 4.6

        /** Metres per second. */
        const val SPEED = 0.8
        const val LONGEST_STEP = 0.18
    }
}
