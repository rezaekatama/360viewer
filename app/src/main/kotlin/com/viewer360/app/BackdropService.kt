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
import com.viewer360.core.PhotoView

/**
 * Lets AirCarLauncher show the surroundings behind its photo of the car. What the messages mean is described in
 * docs/LATAR_LAUNCHER.md; do not change it without the launcher.
 */
class BackdropService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        // The message is used again as soon as this returns.
        when (message.what) {
            START -> start(message.sendingUid, message.replyTo, message.data)
            STOP -> stop()
        }
        true
    })
    private var client: Messenger? = null
    private var backdrop: Backdrop? = null

    override fun onBind(intent: Intent): IBinder = messenger.binder

    override fun onUnbind(intent: Intent): Boolean {
        // The launcher has ended, too, if it could not say so itself.
        stop()
        return false
    }

    override fun onDestroy() {
        backdrop?.destroy()
        backdrop = null
        super.onDestroy()
    }

    private fun start(uid: Int, replyTo: Messenger?, data: Bundle) {
        data.classLoader = Surface::class.java.classLoader
        @Suppress("DEPRECATION") // the replacement needs API 33
        val surface = data.getParcelable<Surface>("surface")
        if (!app.prefs.backdrop || packageManager.getPackagesForUid(uid)?.contains(LAUNCHER) != true) {
            surface?.release()
            reply(replyTo, NOT_ALLOWED)
            return
        }
        val view = view(data)
        val width = data.getInt("width")
        val height = data.getInt("height")
        if (surface == null || view == null || width !in SIZES || height !in SIZES) {
            Log.w(TAG, "The launcher asks for a backdrop that cannot be drawn")
            surface?.release()
            reply(replyTo, INVALID)
            return
        }
        client = replyTo
        val b = backdrop ?: Backdrop(app, ::onState).also { backdrop = it }
        b.show(Backdrop.Request(surface, width, height, view, data.getInt("fps", 15).coerceIn(1, 30)))
    }

    private fun view(data: Bundle): PhotoView? {
        val fade = data.getFloatArray("fade")?.takeIf { it.size == 4 && it.all(Float::isFinite) }?.map { it.toDouble() }
        return try {
            PhotoView(
                camera = data.getFloatArray("camera") ?: return null,
                middle = data.getFloat("middle").toDouble(),
                wheelbase = data.getFloat("wheelbase").takeIf { it > 0 }?.toDouble(),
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

    private fun onState(state: Backdrop.State) = reply(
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

        private const val VERSION = 1
        private const val START = 1
        private const val STOP = 2
        private const val STATE = 3

        private const val LIVE = 1
        private const val STARTING = 2
        private const val PAUSED = 3
        private const val NO_CAMERA = 4
        private const val NOT_ALLOWED = 5
        private const val INVALID = 6
        private val SIZES = 16..4096
    }
}
