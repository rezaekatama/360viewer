package com.viewer360.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Owns the surround camera for the whole app. Opening it takes a second or two, far too long after reverse gear has
 * been engaged, so it stays open in the background:
 *
 * - normally without taking pictures, which costs next to nothing;
 * - where pictures are slow to come even then, they keep coming and are thrown away.
 *
 * Which one is needed is measured. Another app that wants the camera gets it: Android takes it from the background.
 * Public methods are called on the main thread.
 */
class CameraHub(private val app: App) {
    /** Shows the surroundings as a decoration. Every view that opens takes the camera from it. */
    interface Guest {
        /** Returns when its feed is free for another context. */
        fun leave()

        /** The camera may be free again. */
        fun comeBack()
    }

    enum class Visit { WELCOME, BUSY, REFUSED }

    private data class Setup(val id: String, val width: Int, val height: Int)

    private val main = Handler(Looper.getMainLooper())
    private val worker = Handler(HandlerThread("camera").also { it.start() }.looper)
    private val manager = app.getSystemService(CameraManager::class.java)
    private val idle = IdleReader()

    // Main thread.
    private var feed: Feed? = null
    private var setup: Setup? = null
    private var user: Any? = null
    private var onFailure: (String) -> Unit = {}
    private var asleep = false
    private var guest: Guest? = null

    /** What the guest is to show. */
    val visited: Feed? get() = if (guest != null && user === guest) feed else null

    /** Another app that wants the camera gets it, since only a guest is looking. */
    @Volatile
    private var polite = false

    /** Whether the camera may stay open while nobody is looking. */
    @Volatile
    private var standby = false

    /** Whether the pictures are free to be thrown away, that is, no view needs them. */
    @Volatile
    private var unused = true

    @Volatile
    private var streaming = false

    /** For the diagnostics. */
    @Volatile
    var report = "closed"
        private set

    // Worker thread.
    private var source: Feed? = null
    private var sourceSetup: Setup? = null
    private var surface: Surface? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var opening = false
    private var wanted = false
    private var attempts = 0
    private var askedAt = 0L

    /** Outdates the callbacks of a camera that has been given up. */
    private var generation = 0

    /** What the pictures are being waited for from: a camera that was standing by, or a closed one. */
    private var fromStandby = false

    /** Keeping the pictures coming did not work out on this device. */
    private var flowFailed = false

    private val flows get() = app.prefs.cameraFlow && !flowFailed

    init {
        val screen = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // An open camera could keep a head unit from sleeping, and may not survive that.
                asleep = intent.action == Intent.ACTION_SCREEN_OFF
                main.removeCallbacks(prepare)
                if (asleep) {
                    dismissGuest()
                    prepare()
                } else main.postDelayed(prepare, WAKE_MS)
            }
        }
        app.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) })
        // Right after boot others are busy enough.
        main.postDelayed({ prepare() }, BOOT_MS)
    }

    private val prepare = Runnable {
        prepare()
        invite()
    }

    /** Brings the camera into the state it should have while nobody is looking, also after a change of settings. */
    fun prepare() {
        if (user != null) return
        standby = mayStandBy()
        if (!standby) {
            worker.post { if (!wanted) rest() }
            return
        }
        val (f, s) = current()
        worker.post {
            if (wanted) return@post
            adopt(f, s)
            attempts = 0
            rest()
        }
    }

    private fun mayStandBy(): Boolean {
        val p = app.prefs
        return p.cameraStandby && p.autoService && !p.demo && !asleep &&
            CameraFrameSource.unavailability(app, p.cameraId) == null &&
            // The original app would find its camera taken.
            OriginalApp.state(app) != OriginalApp.State.ON
    }

    /** The view is about to open: no need to wait for it before asking for pictures. */
    fun expect() {
        dismissGuest()
        if (user != null || app.prefs.demo || CameraFrameSource.unavailability(app, app.prefs.cameraId) != null) return
        user = EXPECTED
        onFailure = {}
        val (f, s) = current()
        worker.post { begin(f, s) }
        main.postDelayed(giveUp, EXPECT_MS)
    }

    private val giveUp = Runnable { stop(EXPECTED) }

    /** [onFailure] is called on the main thread when the camera cannot be used after several attempts. */
    fun start(user: Any, onFailure: (String) -> Unit): Feed {
        dismissGuest()
        return begin(user, onFailure)
    }

    /** For a [Guest], who is called back whenever it is worth trying again. If it is welcome, it gets [visited]. */
    fun visit(guest: Guest, onFailure: (String) -> Unit): Visit {
        this.guest = guest
        if (user != null && user !== guest || asleep) return Visit.BUSY
        if (app.prefs.demo || CameraFrameSource.unavailability(app, app.prefs.cameraId) != null || OriginalApp.state(app) == OriginalApp.State.ON) return Visit.REFUSED
        polite = true
        begin(guest, onFailure)
        return Visit.WELCOME
    }

    private fun dismissGuest() {
        val g = guest ?: return
        if (user !== g) return
        g.leave()
        polite = false
        user = null
        unused = true
        // Whoever comes next waits for the pictures from now on.
        worker.post { wanted = false }
    }

    private fun invite() {
        if (user == null) guest?.comeBack()
    }

    private fun begin(user: Any, onFailure: (String) -> Unit): Feed {
        this.user = user
        this.onFailure = onFailure
        main.removeCallbacks(giveUp)
        unused = false
        idle.release()
        val (f, s) = current()
        if (!streaming) f.restart()
        worker.post { begin(f, s) }
        return f
    }

    /** The feed has to be detached by now. Does nothing if somebody else has taken over from [user]. */
    fun stop(user: Any) {
        if (this.user !== user) {
            if (user === guest) guest = null
            return
        }
        this.user = null
        if (user === guest) {
            guest = null
            polite = false
        } else main.post(::invite)
        unused = true
        worker.post { wanted = false }
        // Also replaces a feed that did not survive, so that the next opening does not have to.
        prepare()
    }

    private fun current(): Pair<Feed, Setup> {
        val (w, h) = app.prefs.pictureSize
        val s = Setup(app.prefs.cameraId, w, h)
        val present = feed
        if (present != null && !present.broken && s == setup) return present to s
        idle.release()
        val new = Feed(w, h, worker)
        feed = new
        setup = s
        return new to s
    }

    private fun adopt(f: Feed, s: Setup) {
        if (f === source) return
        close()
        surface?.release()
        source?.release()
        source = f
        sourceSetup = s
        surface = Surface(f.texture)
        f.onFirst = ::arrived
    }

    private fun begin(f: Feed, s: Setup) {
        // The view comes up after it has been expected; the waiting began back then.
        val already = wanted
        wanted = true
        attempts = 0
        adopt(f, s)
        worker.removeCallbacks(reopen)
        if (!already) {
            askedAt = SystemClock.uptimeMillis()
            if (streaming && askedAt - maxOf(f.lastArrival, startedAt) > STALLED_MS) {
                Log.w(TAG, "Camera has stalled")
                close()
            }
            fromStandby = session != null
        }
        proceed()
    }

    /** Nobody is looking any more. */
    private fun rest() {
        worker.removeCallbacks(reopen)
        worker.removeCallbacks(missing)
        if (!standby) {
            close()
            return
        }
        proceed()
    }

    /** One step closer to the state that is called for. The callbacks take the next ones. */
    private fun proceed() {
        val s = session
        when {
            s == null -> if (device == null && !opening) open()
            wanted || flows -> {
                if (!streaming) stream(s)
                if (!wanted) source?.let { f -> idle.attach(f) { unused } }
            }
            streaming -> try {
                s.stopRepeating()
                streaming = false
                report("ready")
            } catch (e: CameraAccessException) {
                close()
            } catch (e: IllegalStateException) {
                close()
            }
            else -> report("ready")
        }
    }

    private var startedAt = 0L

    private fun stream(s: CameraCaptureSession) {
        try {
            val request = s.device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            request.addTarget(surface ?: return)
            source?.restart()
            startedAt = SystemClock.uptimeMillis()
            s.setRepeatingRequest(request.build(), null, worker)
            streaming = true
            report("streaming")
            worker.removeCallbacks(missing)
            if (fromStandby && wanted) worker.postDelayed(missing, MISSING_MS)
        } catch (e: CameraAccessException) {
            failed("request ${e.reason}")
        } catch (e: IllegalStateException) {
            failed("closed during setup")
        }
    }

    /** A camera that does not wake up from standing by is opened anew. */
    private val missing = Runnable {
        Log.w(TAG, "No pictures after standing by")
        fromStandby = false
        close()
        proceed()
    }

    private fun arrived(at: Long) {
        worker.removeCallbacks(missing)
        attempts = 0
        if (!wanted) return
        val ms = at - askedAt
        last = "$ms ms from ${if (fromStandby) "standby" else "closed"}"
        Log.i(TAG, "First picture after $last")
        report("streaming")
        if (!fromStandby || flowFailed || app.prefs.cameraFlow) return
        slow = if (ms > SLOW_MS) slow + 1 else 0
        // Once may be a coincidence, such as a busy processor.
        if (slow >= 2) {
            Log.i(TAG, "Too slow, keeping the pictures coming from now on")
            app.prefs.cameraFlow = true
        }
    }

    private var last = "–"

    /** How many times in a row it took too long to wake up. */
    private var slow = 0

    private fun report(state: String) {
        report = "$state${if (wanted) "" else " in background"}, last start: $last${if (flows) ", always on" else ""}"
    }

    private fun close() {
        if (device != null) Log.i(TAG, "Camera closed")
        generation++
        opening = false
        streaming = false
        session = null
        device?.close()
        device = null
        worker.removeCallbacks(missing)
        report("closed")
    }

    private val reopen = Runnable { proceed() }

    /** The camera is often still busy right after boot or while another app lets go of it. */
    private fun failed(reason: String) {
        Log.w(TAG, "Camera ${sourceSetup?.id}: $reason (attempt $attempts)")
        if (!wanted && streaming) flowFailed = true
        close()
        fromStandby = false
        if (attempts < MAX_ATTEMPTS) {
            worker.postDelayed(reopen, if (wanted) minOf(RETRY_MS shl (attempts - 1).coerceIn(0, 4), 1500L) else CALM_RETRY_MS)
        } else if (wanted) main.post { if (user != null) onFailure(reason) }
    }

    @SuppressLint("MissingPermission") // checked in [CameraFrameSource.unavailability] before
    private fun open() {
        attempts++
        val id = sourceSetup?.id ?: return
        opening = true
        try {
            manager.openCamera(id, DeviceCallback(generation), worker)
        } catch (e: CameraAccessException) {
            failed("access ${e.reason}")
        } catch (e: IllegalArgumentException) {
            failed("unknown id")
        } catch (e: SecurityException) {
            failed("not permitted")
        }
    }

    private inner class DeviceCallback(private val mine: Int) : CameraDevice.StateCallback() {
        override fun onOpened(camera: CameraDevice) {
            val s = surface
            if (mine != generation || s == null) {
                camera.close()
                return
            }
            opening = false
            device = camera
            try {
                @Suppress("DEPRECATION") // the replacement needs API 28
                camera.createCaptureSession(listOf(s), SessionCallback(mine), worker)
            } catch (e: CameraAccessException) {
                failed("session ${e.reason}")
            } catch (e: IllegalStateException) {
                failed("closed during setup")
            }
        }

        override fun onDisconnected(camera: CameraDevice) {
            camera.close()
            if (mine != generation) return
            if (wanted && polite) {
                close()
                main.post { if (user != null && user === guest) onFailure("another app needs it") }
            } else if (wanted) failed("disconnected")
            else {
                // Another app needs it. The next use of the view gets it back.
                Log.i(TAG, "Camera handed over")
                close()
            }
        }

        override fun onError(camera: CameraDevice, error: Int) {
            camera.close()
            if (mine == generation) failed("error $error")
        }
    }

    private inner class SessionCallback(private val mine: Int) : CameraCaptureSession.StateCallback() {
        override fun onConfigured(s: CameraCaptureSession) {
            if (mine != generation) return
            session = s
            // Settings may have changed meanwhile.
            if (wanted || standby) proceed() else close()
        }

        override fun onConfigureFailed(s: CameraCaptureSession) {
            if (mine == generation) failed("${sourceSetup?.width}x${sourceSetup?.height} not supported")
        }
    }

    private companion object {
        val EXPECTED = Any()
        const val EXPECT_MS = 4000L
        const val MAX_ATTEMPTS = 8
        const val RETRY_MS = 150L
        const val CALM_RETRY_MS = 4000L
        const val BOOT_MS = 5000L
        const val WAKE_MS = 1500L

        /** Waking up from standby should take no longer than this. */
        const val SLOW_MS = 400L
        const val MISSING_MS = 1500L
        const val STALLED_MS = 700L
    }
}

/** Takes the pictures nobody is looking at, so that the camera does not have to wait with the next one. */
private class IdleReader {
    private var handler: Handler? = null
    private var feed: Feed? = null
    private var ready = false
    private val drain = Runnable { feed?.update() }
    private val arrived: () -> Unit = {
        handler?.let {
            it.removeCallbacks(drain)
            it.post(drain)
        }
    }

    @Synchronized
    private fun handler() = handler ?: Handler(HandlerThread("camera-idle").also { it.start() }.looper).also { handler = it }

    /** [allowed] is asked at the last moment: a view may have come up meanwhile. */
    fun attach(f: Feed, allowed: () -> Boolean) {
        handler().post {
            if (!allowed() || feed === f) return@post
            if (!ready) ready = createContext()
            if (ready && f.attach()) {
                feed = f
                f.onPicture = arrived
                f.update()
            }
        }
    }

    /** Returns when the feed is free for another context. */
    @Synchronized
    fun release() {
        val h = handler ?: return
        val done = CountDownLatch(1)
        h.post {
            feed?.let {
                if (it.onPicture === arrived) it.onPicture = null
                it.detach()
            }
            feed = null
            done.countDown()
        }
        if (!done.await(1, TimeUnit.SECONDS)) Log.w(TAG, "Pictures are not released")
    }

    private fun createContext(): Boolean {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        val wish = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
        if (!EGL14.eglChooseConfig(display, wish, 0, configs, 0, 1, count, 0) || count[0] == 0) return false
        val context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        val surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        return EGL14.eglMakeCurrent(display, surface, surface, context)
    }
}
