package com.viewer360.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import com.viewer360.core.SpeedFilter
import kotlin.math.roundToInt

/**
 * The speed of the car from the head unit's GPS, for cars that do not tell it. Runs only while something depends on the
 * speed. Where the car is gets neither kept nor passed on. Main thread only.
 */
class GpsSpeed(private val app: App) : LocationListener {
    private val manager: LocationManager? = app.getSystemService(LocationManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val filter = SpeedFilter()
    private var running = false

    /** Whether the receiver currently knows. */
    var known = false
        private set

    /** The diagnostics are open, which show it in any case. */
    var watched = false
        set(value) {
            field = value
            sync()
        }

    private val needed: Boolean
        get() {
            if (watched || app.prefs.navigationCard && app.navigation.carPlay.turn != null) return true
            val t = app.prefs.triggers()
            return app.prefs.autoService && (t.turnMaxSpeed > 0 || t.closeAboveSpeed > 0)
        }

    /** In a tunnel or a parking garage. Better no speed than an old one. */
    private val lost = Runnable {
        known = false
        filter.reset()
        app.signals.onGpsSpeed(0)
    }

    val report get() = when {
        missing(app) != null -> "no permission"
        !running -> "off"
        !known -> if (enabled) "waiting for satellites" else "location is turned off in Android"
        else -> "${app.signals.state.speedKmh} km/h"
    }

    private val enabled get() = runCatching { manager?.isProviderEnabled(LocationManager.GPS_PROVIDER) }.getOrNull() == true

    /** Starts or stops the receiver. Cheap if nothing has changed. */
    fun sync() {
        val wanted = needed
        if (wanted == running) return
        if (wanted) start() else stop()
    }

    @SuppressLint("MissingPermission") // caught, and asked for in the settings
    private fun start() {
        try {
            manager?.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, this, Looper.getMainLooper()) ?: return
            running = true
        } catch (e: SecurityException) {
            // Not allowed, which the settings tell.
        } catch (e: IllegalArgumentException) {
            Log.i(TAG, "No GPS", e)
        }
    }

    private fun stop() {
        running = false
        manager?.removeUpdates(this)
        handler.removeCallbacks(lost)
        lost.run()
    }

    override fun onLocationChanged(l: Location) {
        if (!running) return
        val speed = filter.next(l.elapsedRealtimeNanos / 1_000_000, l.latitude, l.longitude, if (l.hasSpeed()) l.speed.toDouble() else null, l.accuracy.toDouble())
        known = true
        app.signals.onGpsSpeed((speed * 3.6).roundToInt())
        handler.removeCallbacks(lost)
        handler.postDelayed(lost, LOST_MS)
    }

    override fun onProviderDisabled(provider: String) {
        handler.removeCallbacks(lost)
        lost.run()
    }

    override fun onProviderEnabled(provider: String) = Unit

    @Deprecated("Still called on Android 9 and older, where there is no default implementation")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    companion object {
        const val REQUEST = 361
        private const val LOST_MS = 6_000L

        /** The permission to ask for next, null if there is all that is needed. From Android 10 on the background is extra. */
        fun missing(context: Context): String? = listOfNotNull(
            Manifest.permission.ACCESS_FINE_LOCATION,
            if (Build.VERSION.SDK_INT >= 29) Manifest.permission.ACCESS_BACKGROUND_LOCATION else null,
        ).firstOrNull { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        fun ask(activity: Activity) = missing(activity)?.let { activity.requestPermissions(arrayOf(it), REQUEST) }

        /** Android does not ask again after a second refusal; then only its own settings help. */
        fun answered(activity: Activity, permission: String?, granted: Boolean) {
            activity.app.gps.sync()
            // Android wants the background asked for separately.
            if (granted) ask(activity)
            if (granted || permission == null || activity.shouldShowRequestPermissionRationale(permission)) return
            runCatching { activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}"))) }
        }
    }
}
