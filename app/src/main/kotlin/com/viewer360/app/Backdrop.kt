package com.viewer360.app

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.viewer360.core.CameraRig
import com.viewer360.core.CarMesh
import com.viewer360.core.CarModel
import com.viewer360.core.GridLayout
import com.viewer360.core.ParkingView
import com.viewer360.core.PhotoView
import com.viewer360.core.SceneBuilder
import com.viewer360.core.SceneOptions
import com.viewer360.core.VehicleState
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Draws the surroundings of the car onto a surface of another app. This app's own views go before it: it gives the
 * camera up for them and takes it again afterwards.
 *
 * Public methods are called on the main thread, [onState] as well.
 */
class Backdrop(private val app: App, private val onState: (State) -> Unit) : CameraHub.Guest {
    enum class State { STARTING, LIVE, PAUSED, NO_CAMERA }

    /** With [parking] this app draws the car, too; otherwise there is only what surrounds the launcher's photo of it, for [view]. */
    class Request(val surface: Surface, val width: Int, val height: Int, val view: PhotoView, val fps: Int, val parking: ParkingView? = null)

    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("backdrop").also { it.start() }
    private val gl = Handler(thread.looper)
    private val canvas = Canvas()

    private var request: Request? = null
    private var feed: Feed? = null
    private var demo: FrameSource? = null

    /** Given up until asked again, so as not to fight with another app for the camera. */
    private var failed = false
    private var state: State? = null
    val live get() = request != null && state == State.LIVE

    /** For a [ParkingView], read on the thread of [gl]. */
    @Volatile
    private var vehicle = VehicleState()

    @Volatile
    private var options = SceneOptions()

    fun show(r: Request) {
        request = r
        failed = false
        val rig = app.prefs.calibration.rig
        val grid = app.prefs.grid
        vehicle = app.signals.state
        options = app.prefs.sceneOptions(false)
        r.parking?.let { CarMesh.prepare(rig.car, CarModel.AYLA, it.paint, 1f) }
        gl.post { canvas.prepare(r, rig, grid) }
        state = null
        if (feed == null) begin() else tell(if (canvas.live) State.LIVE else State.STARTING)
    }

    /** Lamps, steering and reverse gear show on the car in a [ParkingView]. */
    fun onVehicle(s: VehicleState) {
        vehicle = s
        if (request?.parking != null) canvas.requestFrame()
    }

    /** Afterwards the surface is not touched any more. */
    fun hide() {
        request = null
        release()
        await { canvas.closeWindow() }
    }

    fun destroy() {
        hide()
        gl.post { canvas.destroy() }
        thread.quitSafely()
    }

    private fun begin() {
        if (request == null || feed != null || failed) return
        val f = if (app.prefs.demo) DemoFrameSource(app.prefs.calibration.rig, app.prefs.grid).also { demo = it }.start()
        else when (app.camera.visit(this, ::onFailure)) {
            CameraHub.Visit.BUSY -> return tell(State.PAUSED)
            CameraHub.Visit.REFUSED -> return tell(State.NO_CAMERA)
            CameraHub.Visit.WELCOME -> app.camera.visited ?: return
        }
        feed = f
        tell(State.STARTING)
        f.onPicture = canvas::requestFrame
        val still = demo != null
        gl.post { canvas.attach(f, still) }
    }

    private fun release() {
        if (feed != null) letGo()
        // Also if it was only waiting for its turn.
        demo?.stop() ?: app.camera.stop(this)
        demo = null
    }

    /** Returns when the pictures are free for somebody else. */
    private fun letGo() {
        feed?.onPicture = null
        feed = null
        await { canvas.detach() }
    }

    override fun leave() {
        letGo()
        tell(State.PAUSED)
    }

    override fun comeBack() = begin()

    private fun onFailure(reason: String) {
        Log.i(TAG, "Backdrop without camera: $reason")
        failed = true
        release()
        tell(State.NO_CAMERA)
    }

    private fun tell(s: State) {
        if (s == state) return
        state = s
        onState(s)
    }

    /** Runs on the main thread some time after the first picture has been drawn. */
    private fun onLive(f: Feed) {
        if (f === feed) tell(State.LIVE)
    }

    private fun onBroken(f: Feed) {
        if (f !== feed) return
        release()
        main.postDelayed(::begin, RETRY_MS)
    }

    private fun await(work: () -> Unit) {
        val done = CountDownLatch(1)
        gl.post {
            work()
            done.countDown()
        }
        if (!done.await(1, TimeUnit.SECONDS)) Log.w(TAG, "Backdrop is stuck")
    }

    /** Everything in here but [requestFrame] and [live] belongs to the thread of [gl]. */
    private inner class Canvas {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var config: EGLConfig? = null
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT

        /** Something to be current with while there is no window. */
        private var nowhere: EGLSurface = EGL14.EGL_NO_SURFACE
        private var window: EGLSurface = EGL14.EGL_NO_SURFACE
        private var request: Request? = null
        private var attached: Feed? = null
        private val painter = Painter()
        private var grid = GridLayout()
        private var drawnAt = 0L
        private var repeats = false
        private val draw = Runnable { draw() }

        @Volatile
        private var waiting = false

        @Volatile
        var live = false
            private set

        fun prepare(r: Request, rig: CameraRig, g: GridLayout) {
            val b = builder ?: SceneBuilder(rig).also { builder = it }
            b.rig = rig
            grid = g
            // The first time this takes a while, and the camera needs one to open, too.
            val p = r.parking
            if (p == null) b.around(r.width, r.height, r.view)
            else for (back in listOf(false, true)) b.parking(r.width, r.height, p, VehicleState(reversing = back), options)
            if (r.surface !== request?.surface) {
                closeWindow()
                if (!createContext()) return r.surface.release()
                window = try {
                    EGL14.eglCreateWindowSurface(display, config, r.surface, intArrayOf(EGL14.EGL_NONE), 0)
                } catch (e: IllegalArgumentException) {
                    // The other app has closed it already.
                    EGL14.EGL_NO_SURFACE
                }
                if (window == EGL14.EGL_NO_SURFACE) {
                    Log.w(TAG, "No window for the backdrop: ${EGL14.eglGetError()}")
                    r.surface.release()
                    return
                }
                EGL14.eglMakeCurrent(display, window, window, context)
                // Never wait for the other app to take a picture.
                EGL14.eglSwapInterval(display, 0)
            }
            request = r
            drawnAt = 0
            requestFrame()
        }

        fun closeWindow() {
            gl.removeCallbacks(draw)
            waiting = false
            if (window != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, nowhere, nowhere, context)
                EGL14.eglDestroySurface(display, window)
                window = EGL14.EGL_NO_SURFACE
            }
            request?.surface?.release()
            request = null
        }

        /** [still]: there will only be one picture, which is shown again and again for the other app to see that all is well. */
        fun attach(f: Feed, still: Boolean) {
            detach()
            repeats = still
            if (createContext() && f.attach()) {
                attached = f
                requestFrame()
            } else main.post { onBroken(f) }
        }

        fun detach() {
            attached?.detach()
            attached = null
            live = false
            gl.removeCallbacks(draw)
            waiting = false
        }

        fun destroy() {
            detach()
            closeWindow()
            if (context == EGL14.EGL_NO_CONTEXT) return
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            EGL14.eglDestroySurface(display, nowhere)
            EGL14.eglDestroyContext(display, context)
            context = EGL14.EGL_NO_CONTEXT
        }

        /** From any thread: a new picture is there. Draws it when it is due. */
        fun requestFrame() {
            if (waiting) return
            waiting = true
            gl.post(draw)
        }

        private fun draw() {
            waiting = false
            val r = request ?: return
            val f = attached ?: return
            val now = SystemClock.uptimeMillis()
            val due = drawnAt + 1000 / r.fps - TOLERANCE_MS
            if (now < due) {
                waiting = true
                gl.postAtTime(draw, due)
                return
            }
            drawnAt = now
            // An old picture is never shown as the present surroundings.
            if (!f.update()) return
            f.texture.getTransformMatrix(painter.texMatrix)
            val b = builder ?: return
            val p = r.parking
            val scenes = if (p == null) listOf(b.around(r.width, r.height, r.view))
            else b.parking(r.width, r.height, p, vehicle, options, blinkOn = now / BLINK_MS % 2 == 0L)
            painter.studio = p != null
            GLES20.glClearColor(0f, 0f, 0f, 0f)
            GLES20.glDepthMask(true)
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            for (s in scenes) painter.draw(s, grid, live = true)
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            painter.endFrame()
            if (!EGL14.eglSwapBuffers(display, window)) {
                Log.i(TAG, "The backdrop's window is gone: ${EGL14.eglGetError()}")
                closeWindow()
                return
            }
            if (repeats && !waiting) {
                waiting = true
                gl.postDelayed(draw, REPEAT_MS)
            }
            if (!live) {
                live = true
                main.post { onLive(f) }
            }
        }

        /** Smooth edges and depth are for the car in a [ParkingView]. */
        private fun chooseConfig(): EGLConfig? {
            for ((samples, depth) in listOf(4 to 24, 4 to 16, 2 to 16, 0 to 24, 0 to 16)) {
                val configs = arrayOfNulls<EGLConfig>(1)
                val count = IntArray(1)
                val wish = intArrayOf(
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                    EGL14.EGL_DEPTH_SIZE, depth, EGL14.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0, EGL14.EGL_SAMPLES, samples,
                    EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
                )
                if (EGL14.eglChooseConfig(display, wish, 0, configs, 0, 1, count, 0) && count[0] > 0) return configs[0]
            }
            return null
        }

        private fun createContext(): Boolean {
            if (context != EGL14.EGL_NO_CONTEXT) return true
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
            config = chooseConfig() ?: return false
            val c = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (c == null || c == EGL14.EGL_NO_CONTEXT) return false
            nowhere = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            if (!EGL14.eglMakeCurrent(display, nowhere, nowhere, c)) return false
            context = c
            painter.onContext()
            return true
        }
    }

    private companion object {
        const val RETRY_MS = 300L
        const val REPEAT_MS = 500L
        const val BLINK_MS = 400L

        /**
         * Stays when the launcher leaves the screen, as it takes a while to make. Only one backdrop at a time uses it:
         * the one before has been hidden by then.
         */
        @Volatile
        var builder: SceneBuilder? = null

        /** The camera's pictures do not come quite regularly. */
        const val TOLERANCE_MS = 8L
    }
}
