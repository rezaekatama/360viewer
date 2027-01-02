package com.viewer360.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.viewer360.core.CameraId
import com.viewer360.core.MainView
import com.viewer360.core.ScreenLayout
import com.viewer360.core.TriggerAction
import com.viewer360.core.TriggerPolicy
import com.viewer360.core.VehicleState

class App : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var signals: VehicleSignals
        private set
    lateinit var display: DisplayController
        private set
    lateinit var camera: CameraHub
        private set
    lateinit var navigation: Navigation
        private set
    lateinit var gps: GpsSpeed
        private set

    override fun onCreate() {
        super.onCreate()
        // Left behind if Android ended the app while they were waiting to be saved.
        Thread { AutoCalibrationActivity.packageDir(this).deleteRecursively() }.start()
        prefs = Prefs(this)
        prefs.adoptAylaSize()
        camera = CameraHub(this)
        signals = VehicleSignals(this, prefs)
        display = DisplayController(this)
        signals.onChange = display::onVehicle
        signals.onVoiceCommand = display::onVoice
        navigation = Navigation(this)
        gps = GpsSpeed(this)
        AvmService.sync(this)
        OriginalApp.keepReplaced(this)
        prefs.prepareCar()
        // Nobody is waiting for it, unlike for the view that may be about to open.
        Handler(Looper.getMainLooper()).postDelayed({
            navigation.sync()
            gps.sync()
        }, 2_000)
    }
}

val Context.app get() = applicationContext as App

/** What is on screen, shared between the activity, the vehicle signals and voice commands. Main thread only. */
class DisplayController(private val app: App) {
    interface Screen {
        fun refresh()
        fun close()
    }

    private val handler = Handler(Looper.getMainLooper())
    private val hide = Runnable { screen?.close() }
    val policy = TriggerPolicy(app.prefs.triggers())

    var view = app.prefs.lastView
        private set

    /** Every view keeps the flavour it was last seen in. */
    private var alternates = app.prefs.alternates
    val alternate get() = flavour in alternates

    /** Null for views with just one flavour. Looking back while signalling is a choice of its own. */
    private val flavour: String?
        get() {
            val side = when (view) {
                MainView.FRONT, MainView.REAR -> return view.name
                MainView.LEFT -> CameraId.LEFT
                MainView.RIGHT -> CameraId.RIGHT
                else -> return null
            }
            return if (app.signals.state.signalledSide == side && app.prefs.blindSpotView) "${view.name}_SIGNAL" else view.name
        }

    /** Nothing on the car asks for a particular view, so what is chosen now is meant to last. */
    private val calm get() = app.signals.state.let { !it.reversing && !it.leftIndicator && !it.rightIndicator && !it.hazard }

    var rotating = false
        private set

    /** The surround view while it is visible. */
    var screen: Screen? = null
        private set

    /** Settings or calibration is open. Opening a door while calibrating must not throw the driver out. */
    var toolInFront = false

    /** Learns of every change on the car, before this app acts on it. */
    var listener: ((VehicleState) -> Unit)? = null

    /**
     * Set while another app shows what is behind the car in reverse gear, so that this one need not open. Tells whether
     * the picture is really there. Whenever it is not, this app opens after all.
     */
    var deputy: (() -> Boolean)? = null
        set(value) {
            field = value
            checkDeputy()
        }
    private val takeOver = Runnable(::checkDeputy)

    /** Reverse gear was left to [deputy] and it is to have the picture by then; 0 if nothing was left to it. */
    private var deputyUntil = 0L

    fun checkDeputy() {
        if (deputyUntil == 0L || screen != null) return
        if (!app.signals.state.reversing) {
            deputyUntil = 0
            return
        }
        val there = deputy?.invoke()
        if (there == true || there == false && SystemClock.uptimeMillis() < deputyUntil) return
        deputyUntil = 0
        open()
    }

    fun attach(s: Screen) {
        screen = s
        policy.settings = app.prefs.triggers()
    }

    fun detach(s: Screen) {
        if (screen !== s) return
        screen = null
        handler.removeCallbacks(hide)
        policy.onClosed()
    }

    /** Selection on the touch screen. Choosing the current view again switches to its second flavour. */
    fun choose(v: MainView) {
        if (v == view) flavour?.let {
            alternates = if (it in alternates) alternates - it else alternates + it
            app.prefs.alternates = alternates
        }
        select(v)
        if (calm) app.prefs.lastView = v
        onDriverTouch()
        screen?.refresh()
    }

    /** The driver opens the view and finds it the way it was left, whatever signals have shown meanwhile. */
    fun onOpenedByDriver() {
        onDriverTouch()
        if (calm) select(app.prefs.lastView)
    }

    fun rotate() {
        rotating = !(rotating && view == MainView.THREE_D)
        view = MainView.THREE_D
        onDriverTouch()
        screen?.refresh()
    }

    fun stopRotating() {
        rotating = false
    }

    /** The driver is using the view, so it is theirs to close from now on. */
    fun onDriverTouch() {
        policy.onOpenedByDriver()
        handler.removeCallbacks(hide)
    }

    fun onVehicle(state: VehicleState) {
        listener?.invoke(state)
        for (action in policy.update(state, screen != null)) when (action) {
            is TriggerAction.Show -> {
                handler.removeCallbacks(hide)
                action.view?.let(::select)
                if (state.reversing && screen == null && deputy != null) {
                    deputyUntil = SystemClock.uptimeMillis() + DEPUTY_MS
                    handler.removeCallbacks(takeOver)
                    handler.postDelayed(takeOver, DEPUTY_MS + 20)
                } else if (!toolInFront || action.view == MainView.REAR) open()
            }
            // Afterwards the driver gets back what they were looking at.
            is TriggerAction.Select -> select(if (action.view == MainView.FRONT && !policy.openedByTrigger) app.prefs.lastView else action.view)
            is TriggerAction.HideAfter -> {
                handler.removeCallbacks(hide)
                handler.postDelayed(hide, action.delayMs)
            }
        }
        screen?.refresh()
    }

    /** Command numbers of the vendor app's voice interface. */
    fun onVoice(command: Int) {
        when (command) {
            50 -> Unit
            51, 58, 63 -> select(MainView.FRONT)
            52, 64 -> select(MainView.REAR)
            53, 56 -> select(MainView.LEFT)
            54, 57 -> select(MainView.RIGHT)
            55 -> select(MainView.WIDTH)
            59 -> select(MainView.THREE_D)
            62 -> {
                select(MainView.THREE_D)
                rotating = true
            }
            66 -> {
                screen?.close()
                return
            }
            67 -> app.prefs.layout = ScreenLayout.BIRD_LEFT
            68 -> app.prefs.layout = ScreenLayout.FULL
            else -> return
        }
        onDriverTouch()
        open()
        screen?.refresh()
    }

    private fun select(v: MainView) {
        view = v
        rotating = false
    }

    private fun open() {
        if (screen != null) return
        app.camera.expect()
        app.startActivity(
            Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_AUTOMATIC, true),
        )
    }

    private companion object {
        /** A camera that stands by has a picture much sooner. */
        const val DEPUTY_MS = 1200L
    }
}

/** Marks an activity as one that signals other than reverse gear must not interrupt. */
abstract class ToolActivity : Activity() {
    override fun onResume() {
        super.onResume()
        app.display.toolInFront = true
    }

    override fun onPause() {
        app.display.toolInFront = false
        super.onPause()
    }
}
