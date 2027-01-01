package com.viewer360.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.viewer360.core.CameraId
import com.viewer360.core.CameraRig
import com.viewer360.core.CarDimensions
import com.viewer360.core.CarPose
import com.viewer360.core.GridLayout
import com.viewer360.core.SyntheticScene
import com.viewer360.core.V3
import java.util.Random

/** Delivers the combined 2x2 picture. All methods are called on the main thread. */
interface FrameSource {
    /** When the latest picture was taken, for generated ones that do not keep up with the real time. */
    val pictureTimeMs: Long? get() = null

    fun start(): Feed

    /** The feed must not be attached to a GL context any more. */
    fun stop()
}

/** The head unit's surround camera, a single Camera2 device that delivers all four pictures in one frame. */
class CameraFrameSource(
    private val context: Context,
    /** Called on the main thread when the camera cannot be used after several attempts. */
    private val onFailure: (reason: String) -> Unit,
) : FrameSource {
    override fun start() = context.app.camera.start(this, onFailure)
    override fun stop() = context.app.camera.stop(this)

    companion object {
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

/** Pictures that are painted rather than taken. */
abstract class GeneratedSource(private val width: Int, private val height: Int) : FrameSource {
    protected val main = Handler(Looper.getMainLooper())
    private var feed: Feed? = null
    private var surface: Surface? = null

    override fun start(): Feed {
        val f = Feed(width, height, main)
        feed = f
        surface = Surface(f.texture).also(::begin)
        return f
    }

    override fun stop() {
        end()
        surface?.release()
        surface = null
        feed?.release()
        feed = null
    }

    protected abstract fun begin(s: Surface)
    protected open fun end() = Unit
}

/** A generated car park, so that everything can be tried without cameras. */
class DemoFrameSource(private val rig: CameraRig, private val grid: GridLayout, private val scene: SyntheticScene = SyntheticScene(rig)) :
    GeneratedSource(WIDTH, HEIGHT) {

    override fun begin(s: Surface) {
        Thread({
            val pixels = scene.renderGrid(WIDTH, HEIGHT, grid)
            val bitmap = Bitmap.createBitmap(pixels, WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
            main.post {
                // Still the same session? The screen may have been left while this was calculating.
                if (s.isValid) {
                    val canvas = s.lockCanvas(null)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                    s.unlockCanvasAndPost(canvas)
                }
            }
        }, "demo-picture").start()
    }

    private companion object {
        const val WIDTH = 1920
        const val HEIGHT = 1080
    }
}

/** A generated drive with a motorcycle and a car that come up from behind on [side], for trying the blind spot warning. */
class DemoTrafficSource(rig: CameraRig, private val grid: GridLayout, private val side: CameraId) : GeneratedSource(WIDTH, HEIGHT) {
    @Volatile
    override var pictureTimeMs: Long? = 0L
        private set

    private val scene = SyntheticScene(rig, open = true)
    private var thread: Thread? = null

    override fun begin(s: Surface) {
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

    override fun end() {
        thread?.interrupt()
        thread?.join(3000)
        thread = null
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
class DemoDriveSource(car: CarDimensions, private val grid: GridLayout) : GeneratedSource(WIDTH, HEIGHT) {
    /** Leaves the processor to the calibration while that is calculating. */
    @Volatile
    var paused = false

    private val scene: SyntheticScene
    private var thread: Thread? = null

    init {
        val rnd = Random(3)
        fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
        val nominal = CameraRig.nominal(car)
        scene = SyntheticScene(CameraRig(car, nominal.cameras.mapValues { (_, c) ->
            c.copy(position = c.position + V3(j(.04), j(.04), j(.04)), yawDeg = c.yawDeg + j(6.0), pitchDeg = c.pitchDeg + j(6.0), rollDeg = j(3.0))
        }))
    }

    override fun begin(s: Surface) {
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

    override fun end() {
        thread?.interrupt()
        thread?.join(3000)
        thread = null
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
