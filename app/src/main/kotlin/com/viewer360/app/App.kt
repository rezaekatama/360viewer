package com.viewer360.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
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
        AvmService.sync(this)
        prefs.prepareCar()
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

    var view = MainView.FRONT
        private set
    var alternate = false
        private set
    var rotating = false
        private set

    /** The surround view while it is visible. */
    var screen: Screen? = null
        private set

    /** Settings or calibration is open. Opening a door while calibrating must not throw the driver out. */
    var toolInFront = false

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
        alternate = v == view && !alternate
        view = v
        rotating = false
        onDriverTouch()
        screen?.refresh()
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
        for (action in policy.update(state, screen != null)) when (action) {
            is TriggerAction.Show -> {
                handler.removeCallbacks(hide)
                action.view?.let(::select)
                if (!toolInFront || action.view == MainView.REAR) open()
            }
            is TriggerAction.Select -> select(action.view)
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
        alternate = false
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
