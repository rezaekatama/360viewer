package com.viewer360.app

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.util.Log
import com.hzbhd.midware.jni.BodaGpio
import com.hzbhd.proxy.share.aidl.IShareDataService
import com.hzbhd.proxy.share.aidl.IShareIntCallback
import com.hzbhd.proxy.share.aidl.IShareStringCallback
import com.viewer360.core.VehicleProtocol
import com.viewer360.core.VehicleState
import org.json.JSONObject
import java.io.File

/**
 * Collects what the head unit tells about the car. Three interfaces exist, any of which may be
 * absent: broadcasts, HZBHD's share-data service and raw input lines.
 *
 * Everything here runs on the main thread except where noted. Used by whoever calls [acquire].
 */
class VehicleSignals(private val context: Context, private val prefs: Prefs) {
    private val main = Handler(Looper.getMainLooper())
    private var users = 0
    private val broadcasts = Broadcasts()
    private val shareData = ShareData()
    private val gpio = Gpio()

    var state = VehicleState()
        private set

    var onChange: ((VehicleState) -> Unit)? = null
    var onVoiceCommand: ((Int) -> Unit)? = null

    /** The car itself has told a speed, which then goes before that of the GPS. Many head units only ever say 0. */
    private var carTellsSpeed = false
    val speedKnown get() = carTellsSpeed || context.app.gps.known

    fun onGpsSpeed(kmh: Int) {
        if (!carTellsSpeed) update { it.copy(speedKmh = kmh) }
    }

    /** Shown on the diagnostics screen. */
    var lastBroadcast: String? = null
        private set
    val shareDataStatus get() = shareData.status
    val gpioStatus get() = gpio.status

    /** Whether turn signals can be read without the original app. */
    val readsInputLines get() = gpio.working

    fun acquire() {
        if (users++ > 0) return
        broadcasts.start()
        shareData.start()
        gpio.start()
    }

    fun release() {
        if (--users > 0) return
        broadcasts.stop()
        shareData.stop()
        gpio.stop()
    }

    /** The way to the input lines depends on the settings and on whether the original app is turned off. */
    fun reopenInputLines() {
        if (users == 0) return
        gpio.stop()
        gpio.start()
    }

    fun update(change: (VehicleState) -> VehicleState) {
        val next = change(state)
        if (next == state) return
        state = next
        onChange?.invoke(next)
    }

    /** For background threads. */
    private fun postUpdate(change: (VehicleState) -> VehicleState) {
        main.post { update(change) }
    }

    private inner class Broadcasts : BroadcastReceiver() {
        // Has to be exported: the senders are other apps of the head unit.
        @SuppressLint("UnspecifiedRegisterReceiverFlag")
        fun start() {
            val filter = IntentFilter().apply {
                addAction(VehicleProtocol.ACTION_CAN)
                addAction(VehicleProtocol.ACTION_CAN_EVENT)
                addAction(VehicleProtocol.ACTION_SPEECH)
            }
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(this, filter, Context.RECEIVER_EXPORTED)
            else context.registerReceiver(this, filter)
        }

        fun stop() = context.unregisterReceiver(this)

        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == VehicleProtocol.ACTION_SPEECH) {
                val command = intent.getIntExtra(VehicleProtocol.EXTRA_SPEECH_COMMAND, -1)
                lastBroadcast = "speech $command"
                onVoiceCommand?.invoke(command)
                return
            }
            for (key in VehicleProtocol.BROADCAST_KEYS) {
                val value = intent.getStringExtra(key) ?: continue
                lastBroadcast = "$key $value"
                update { s ->
                    val next = VehicleProtocol.applyBroadcast(s, key, value)
                    if (key == "speed" && next.speedKmh > 0) carTellsSpeed = true
                    // A 0 that is all the car ever says must not replace what the GPS knows.
                    if (key == "speed" && !carTellsSpeed) s else next
                }
            }
        }
    }

    private inner class ShareData {
        private var thread: HandlerThread? = null
        private var worker: Handler? = null
        private var service: IShareDataService? = null

        @Volatile
        var status = "–"
            private set

        // Kept for the lifetime of the object: the service only holds them through the binder.
        private val ints = mapOf(
            "canbus.Angle" to intCallback { s, v -> VehicleProtocol.applyShareSteering(s, v) },
            "canbus.SpeedInfo" to intCallback { s, v ->
                if (v > 0) carTellsSpeed = true
                if (carTellsSpeed) VehicleProtocol.applyShareSpeed(s, v) else s
            },
        )
        private val strings = mapOf(
            "canbus.RadarFront" to stringCallback { s, v -> VehicleProtocol.applyShareRadar(s, true, v) },
            "canbus.RadarRear" to stringCallback { s, v -> VehicleProtocol.applyShareRadar(s, false, v) },
            "canbus.DoorInfo" to stringCallback { s, v -> VehicleProtocol.applyShareDoors(s, v) },
        )

        private fun intCallback(apply: (VehicleState, Int) -> VehicleState) = object : IShareIntCallback.Stub() {
            override fun onInt(value: Int) = postUpdate { apply(it, value) }
        }

        private fun stringCallback(apply: (VehicleState, String) -> VehicleState) = object : IShareStringCallback.Stub() {
            override fun onString(value: String?) {
                if (value != null) postUpdate { apply(it, value) }
            }
        }

        fun start() {
            val t = HandlerThread("share-data").also { it.start() }
            thread = t
            worker = Handler(t.looper).also { it.post(::connect) }
        }

        fun stop() {
            worker?.removeCallbacksAndMessages(null)
            worker?.post {
                service?.let { s ->
                    try {
                        for ((key, cb) in ints) s.unregisterShareIntCallback(key, cb)
                        for ((key, cb) in strings) s.unregisterShareStringCallback(key, cb)
                    } catch (e: RemoteException) {
                        Log.i(TAG, "Share-data service already gone")
                    }
                }
                service = null
            }
            thread?.quitSafely()
            thread = null
            worker = null
        }

        /** Runs on the worker thread, again and again, because the service can start late or restart. */
        private fun connect() {
            if (service?.asBinder()?.isBinderAlive != true) {
                service = null
                try {
                    val s = IShareDataService.Stub.asInterface(systemService("share_CANBUS"))
                    if (s != null) {
                        for ((key, cb) in ints) cb.onInt(s.registerShareIntCallback(key, cb))
                        for ((key, cb) in strings) cb.onString(s.registerShareStringCallback(key, cb))
                        service = s
                    }
                    status = if (s != null) "connected" else "not found"
                } catch (e: RemoteException) {
                    status = "failed: $e"
                } catch (e: SecurityException) {
                    status = "refused: ${e.message}"
                }
            }
            worker?.postDelayed(::connect, 5000)
        }

        /** The firmware registers a plain binder that has no public lookup. */
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        private fun systemService(name: String): IBinder? = try {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as IBinder?
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "No access to system services", e)
            null
        }
    }

    private inner class Gpio {
        private var thread: HandlerThread? = null
        private var worker: Handler? = null
        @Volatile
        private var lines: InputLines? = null
        private var readReverse = false
        private var reversing: Boolean? = null
        private val left = Lamp(BodaGpio.TURN_LEFT)
        private val right = Lamp(BodaGpio.TURN_RIGHT)

        @Volatile
        var status = "–"
            private set
        val working get() = lines != null

        /** The line follows the blinking bulb; bridge the dark half of each blink. */
        private inner class Lamp(private val index: Int) {
            private var lastOn = 0L

            // An input that never goes inactive is not connected to anything.
            private var seenOff = false
            var on = false
                private set

            fun poll(lines: InputLines, now: Long) {
                val active = lines.input(index) == 0
                if (!active) seenOff = true
                if (active && seenOff) lastOn = now
                on = lastOn != 0L && now - lastOn < BLINK_BRIDGE_MS
            }
        }

        fun start() {
            val mode = prefs.gpioMode
            if (mode == GpioMode.NEVER) {
                status = "off"
                return
            }
            lines = InputLines.open(context)
            if (lines == null) {
                status = "not available on this device"
                return
            }
            readReverse = mode == GpioMode.ALWAYS || reverseIsWiredToGpio()
            status = if (readReverse) "turn signals and reverse" else "turn signals"
            val t = HandlerThread("gpio").also { it.start() }
            thread = t
            worker = Handler(t.looper).also { it.post(::poll) }
        }

        fun stop() {
            worker?.removeCallbacksAndMessages(null)
            thread?.quitSafely()
            thread = null
            worker = null
            lines = null
        }

        private fun poll() {
            val lines = lines ?: return
            val now = System.nanoTime() / 1_000_000
            val before = left.on to right.on
            left.poll(lines, now)
            right.poll(lines, now)
            val l = left.on
            val r = right.on
            if (before != (l to r)) postUpdate { it.copy(leftIndicator = l, rightIndicator = r, hazard = l && r) }
            if (readReverse) {
                val active = lines.reverse() == 0
                if (active != (reversing ?: false)) postUpdate { it.copy(reversing = active) }
                reversing = active
            }
            worker?.postDelayed(::poll, 100)
        }

        /** Same switch the vendor app looks at: 1 = reverse gear is an input line, otherwise it comes over CAN. */
        private fun reverseIsWiredToGpio(): Boolean = try {
            JSONObject(File(CAMERA_CONFIG).readText()).optInt("backcamera_type") == 1
        } catch (e: Exception) {
            Log.i(TAG, "No readable $CAMERA_CONFIG: ${e.message}")
            false
        }
    }

    private companion object {
        const val CAMERA_CONFIG = "/bhd/appconfig/CameraService/CameraAc8257.json"
        const val BLINK_BRIDGE_MS = 900L
    }
}
