package com.viewer360.app

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import android.view.Surface
import com.viewer360.core.Fade
import com.viewer360.core.NumberPlate
import com.viewer360.core.Pane
import com.viewer360.core.ParkingView
import com.viewer360.core.PhotoView
import com.viewer360.core.Rgba
import com.viewer360.core.VehicleState

/**
 * Lets AirCarLauncher show the surroundings behind its photo of the car, or the car in them while parking. What the
 * messages mean is described in docs/LATAR_LAUNCHER.md; do not change it without the launcher.
 */
class BackdropService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        // The message is used again as soon as this returns.
        when (message.what) {
            START -> start(message.sendingUid, message.replyTo, message.data)
            STOP -> stop()
            WATCH -> watch(message.sendingUid, message.replyTo, message.arg1 != 0, message.arg2 != 0)
        }
        true
    })
    private var client: Messenger? = null
    private var backdrop: Backdrop? = null

    /** Wants to know about reverse gear. */
    private var watcher: Messenger? = null
    private var told = -1

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onUnbind(intent: Intent): Boolean {
        // The launcher has ended, too, if it could not say so itself.
        unwatch()
        stop()
        return false
    }

    override fun onDestroy() {
        unwatch()
        backdrop?.destroy()
        backdrop = null
        super.onDestroy()
    }

    private fun start(uid: Int, replyTo: Messenger?, data: Bundle) {
        data.classLoader = Surface::class.java.classLoader
        @Suppress("DEPRECATION") // the replacement needs API 33
        val surface = data.getParcelable<Surface>("surface")
        if (!allowed(uid)) {
            surface?.release()
            reply(replyTo, NOT_ALLOWED)
            return
        }
        val view = view(data, data)
        val width = data.getInt("width")
        val height = data.getInt("height")
        val reverse = data.getBundle("reverse")
        val parking = if (reverse != null && view != null) parking(data, view, reverse, width, height) else null
        if (surface == null || view == null || width !in SIZES || height !in SIZES || reverse != null && parking == null) {
            Log.w(TAG, "The launcher asks for a backdrop that cannot be drawn")
            surface?.release()
            reply(replyTo, INVALID)
            return
        }
        client = replyTo
        val b = backdrop ?: Backdrop(app, ::onState).also { backdrop = it }
        b.show(Backdrop.Request(surface, width, height, view, data.getInt("fps", 15).coerceIn(1, 30), parking))
    }

    private fun allowed(uid: Int) = app.prefs.backdrop && packageManager.getPackagesForUid(uid)?.contains(LAUNCHER) == true

    /** [takesReverse]: the launcher is in front and shows the way back itself, so this app stays in the background. */
    private fun watch(uid: Int, replyTo: Messenger?, on: Boolean, takesReverse: Boolean) {
        if (!on) return unwatch()
        if (!allowed(uid)) {
            unwatch()
            reply(replyTo, NOT_ALLOWED)
            return
        }
        watcher = replyTo
        told = -1
        app.display.listener = ::onVehicle
        onVehicle(app.signals.state)
        app.display.deputy = if (takesReverse) ({ backdrop?.live == true }) else null
    }

    private fun unwatch() {
        if (watcher == null) return
        watcher = null
        app.display.listener = null
        app.display.deputy = null
    }

    private fun onVehicle(s: VehicleState) {
        backdrop?.onVehicle(s)
        val now = (if (s.reversing) REVERSING else 0) or (if (app.prefs.demo) DEMO else 0)
        if (now == told) return
        told = now
        try {
            watcher?.send(Message.obtain(null, CAR, now, VERSION))
        } catch (e: RemoteException) {
            unwatch()
        }
    }

    private fun parking(data: Bundle, ahead: PhotoView, reverse: Bundle, width: Int, height: Int): ParkingView? {
        val paint = data.getFloatArray("paint")?.takeIf { it.size == 3 && it.all(Float::isFinite) } ?: return null
        // From the top left, unlike in OpenGL.
        val inset = data.getIntArray("inset")?.takeIf { it.size == 4 }?.let { (x, y, w, h) -> Pane(x, height - y - h, w, h) }
        if (inset != null && (inset.x < 0 || inset.y < 0 || inset.width < 16 || inset.height < 16 || inset.x + inset.width > width || inset.y + inset.height > height)) return null
        return ParkingView(
            ahead,
            view(reverse, data) ?: return null,
            Rgba(paint[0], paint[1], paint[2]),
            NumberPlate(NumberPlate.cleanText(data.getString("plate").orEmpty()), white = true),
            inset,
        )
    }

    /** [car] has what does not depend on where it is seen from. */
    private fun view(data: Bundle, car: Bundle): PhotoView? {
        val fade = data.getFloatArray("fade")?.takeIf { it.size == 4 && it.all(Float::isFinite) }?.map { it.toDouble() }
        return try {
            PhotoView(
                camera = data.getFloatArray("camera") ?: return null,
                middle = car.getFloat("middle").toDouble(),
                wheelbase = car.getFloat("wheelbase").takeIf { it > 0 }?.toDouble(),
                fade = if (fade == null) Fade() else Fade(fade[0]..fade[1], fade[2]..fade[3]),
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private fun stop() {
        client = null
        backdrop?.hide()
    }

    private fun onState(state: Backdrop.State) {
        tell(state)
        app.display.checkDeputy()
    }

    private fun tell(state: Backdrop.State) = reply(
        client,
        when (state) {
            Backdrop.State.LIVE -> LIVE
            Backdrop.State.STARTING -> STARTING
            Backdrop.State.PAUSED -> PAUSED
            Backdrop.State.NO_CAMERA -> NO_CAMERA
        },
    )

    private fun reply(to: Messenger?, state: Int) {
        try {
            to?.send(Message.obtain(null, STATE, state, VERSION))
        } catch (e: RemoteException) {
            stop()
        }
    }

    companion object {
        const val LAUNCHER = "com.ekatama.carlauncher"

        /** 2: [WATCH], [CAR] and the parking view. */
        private const val VERSION = 2
        private const val START = 1
        private const val STOP = 2
        private const val STATE = 3
        private const val WATCH = 4
        private const val CAR = 5

        // Bits of [CAR].
        private const val REVERSING = 1
        private const val DEMO = 2

        private const val LIVE = 1
        private const val STARTING = 2
        private const val PAUSED = 3
        private const val NO_CAMERA = 4
        private const val NOT_ALLOWED = 5
        private const val INVALID = 6
        private val SIZES = 16..4096
    }
}
