package com.viewer360.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.viewer360.core.BlindSpotAlert
import com.viewer360.core.CalibrationData
import com.viewer360.core.CameraId
import com.viewer360.core.MainView
import com.viewer360.core.Orbit
import com.viewer360.core.SceneBuilder
import com.viewer360.core.SceneOptions
import com.viewer360.core.ScreenLayout
import com.viewer360.core.VehicleState

/** The surround view itself. */
class MainActivity : Activity(), DisplayController.Screen, SharedPreferences.OnSharedPreferenceChangeListener {
    /** Everything the GL thread needs for one frame. */
    private class Frame(
        val view: MainView,
        val orbit: Orbit,
        val vehicle: VehicleState,
        val options: SceneOptions,
        val calibration: CalibrationData,
        val blinkOn: Boolean,
        val alert: BlindSpotAlert,
    )

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var surround: SurroundView
    private lateinit var banner: TextView

    /** Knows what is where on screen; the other builder belongs to the GL thread. */
    private lateinit var picker: SceneBuilder

    /** What the blind spot detection has to say. */
    private lateinit var spot: TextView
    private lateinit var monitor: BlindSpotMonitor
    private lateinit var nav: LinearLayout
    private val navButtons = HashMap<MainView, Button>()
    private lateinit var rotateButton: Button
    private lateinit var calibration: CalibrationData
    private var orbit = Orbit()
    private var blinkOn = true

    /** Whether the turn signal lamps are flashing on screen. */
    private var blinking = false
    private var resumed = false

    /** Whether the pictures are generated. */
    private var demo = false

    /** From becoming visible until being covered completely; the pause that comes with a new intent does not count. */
    private var inFront = false
    private var shownAt = 0L

    /** On the way to the background, so there is no point in starting the camera again. */
    private var leaving = false

    @Volatile
    private var frame: Frame? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
        surround = SurroundView(this)
        val builder = SceneBuilder(CalibrationData().rig)
        picker = SceneBuilder(CalibrationData().rig)
        surround.scene = { w, h ->
            val f = frame
            if (f == null) emptyList()
            else {
                builder.rig = f.calibration.rig
                builder.build(w, h, f.view, f.orbit, f.vehicle, f.options, f.blinkOn, f.alert)
            }
        }
        root.addView(surround, MATCH_PARENT, MATCH_PARENT)
        addTouch()

        banner = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0xB0802020.toInt())
            textSize = 14f
            setPadding(dp(12), dp(4), dp(12), dp(4))
            visibility = View.GONE
            setOnClickListener {
                if (!calibration.calibrated) startActivity(Intent(this@MainActivity, AutoCalibrationActivity::class.java))
            }
        }
        spot = TextView(this).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(5), dp(14), dp(5))
            visibility = View.GONE
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(banner, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(spot, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        }
        root.addView(top, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        monitor = BlindSpotMonitor(surround) { refresh() }

        nav = LinearLayout(this).apply { setPadding(dp(4), dp(4), dp(4), dp(4)) }
        for ((view, label) in listOf(
            MainView.FRONT to R.string.nav_front, MainView.REAR to R.string.nav_rear, MainView.LEFT to R.string.nav_left,
            MainView.RIGHT to R.string.nav_right, MainView.WIDTH to R.string.nav_width, MainView.THREE_D to R.string.nav_3d,
        )) navButtons[view] = navButton(label) { app.display.choose(view) }
        rotateButton = navButton(R.string.nav_rotate) { app.display.rotate() }
        navButton(R.string.nav_layout) {
            app.prefs.layout = ScreenLayout.entries[(app.prefs.layout.ordinal + 1) % ScreenLayout.entries.size]
            app.display.onDriverTouch()
        }
        navButton(R.string.settings) { startActivity(Intent(this, SettingsActivity::class.java)) }
        root.addView(nav, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.BOTTOM))
        setContentView(root)

        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), 1)
        }
        if (savedInstanceState == null) noteOrigin(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val byDriver = !intent.getBooleanExtra(EXTRA_AUTOMATIC, false)
        if (byDriver && inFront && SystemClock.uptimeMillis() - shownAt >= REOPEN_MS) {
            // A steering wheel or panel button that opens this app also puts it away again.
            leaving = moveTaskToBack(true)
            if (leaving) return
        }
        noteOrigin(intent)
    }

    private fun noteOrigin(intent: Intent) {
        if (!intent.getBooleanExtra(EXTRA_AUTOMATIC, false)) app.display.onOpenedByDriver()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun navButton(label: Int, action: () -> Unit): Button {
        val b = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            setText(label)
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.nav_button)
            setPadding(dp(2), 0, dp(2), 0)
            minWidth = 0
            minimumWidth = 0
            isSingleLine = true
            setOnClickListener { action() }
        }
        // Large targets: this is operated from the driver's seat.
        nav.addView(b, LinearLayout.LayoutParams(0, dp(52), 1f).apply { setMargins(dp(2), 0, dp(2), 0) })
        return b
    }

    @SuppressLint("ClickableViewAccessibility") // the buttons offer the same functions
    private fun addTouch() {
        val zoom = ScaleGestureDetector(
            this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(detector: ScaleGestureDetector): Boolean {
                    orbit = orbit.zoomed(detector.scaleFactor.toDouble())
                    refresh()
                    return true
                }
            },
        )
        val gestures = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent) = true

                override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
                    if (app.display.view != MainView.THREE_D || zoom.isInProgress) return false
                    app.display.stopRotating()
                    orbit = orbit.dragged(dx * 180.0 / surround.height, -dy * 90.0 / surround.height)
                    refresh()
                    return true
                }

                /** Around the car every tap counts at once, quick ones too: again means the second flavour. */
                override fun onSingleTapUp(e: MotionEvent) = chooseAt(e)

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    if (viewAt(e) != null) return true
                    nav.visibility = if (nav.visibility == View.VISIBLE) View.GONE else View.VISIBLE
                    return true
                }

                override fun onDoubleTap(e: MotionEvent): Boolean {
                    if (chooseAt(e)) return true
                    app.prefs.layout = if (app.prefs.layout == ScreenLayout.FULL) ScreenLayout.BIRD_LEFT else ScreenLayout.FULL
                    return true
                }
            },
        )
        surround.setOnTouchListener { _, e ->
            app.display.onDriverTouch()
            zoom.onTouchEvent(e)
            gestures.onTouchEvent(e)
            true
        }
    }

    private fun viewAt(e: MotionEvent): MainView? {
        picker.rig = calibration.rig
        return picker.viewAt(e.x.toDouble(), e.y.toDouble(), surround.width, surround.height, app.prefs.layout)
    }

    private fun chooseAt(e: MotionEvent): Boolean {
        app.display.choose(viewAt(e) ?: return false)
        return true
    }

    override fun onStart() {
        super.onStart()
        app.signals.acquire()
        app.prefs.raw.registerOnSharedPreferenceChangeListener(this)
        app.display.attach(this)
    }

    override fun onStop() {
        inFront = false
        leaving = false
        app.display.detach(this)
        app.prefs.raw.unregisterOnSharedPreferenceChangeListener(this)
        app.signals.release()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (leaving) return
        if (!inFront) shownAt = SystemClock.uptimeMillis()
        inFront = true
        @Suppress("DEPRECATION") // WindowInsetsController needs API 30
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        calibration = app.prefs.calibration
        chooseSource()
        if (!offerImport()) offerReplacing()
        surround.onResume()
        resumed = true
        refresh()
        handler.post(spin)
    }

    override fun onPause() {
        leaving = false
        resumed = false
        blinking = false
        blinkOn = true
        handler.removeCallbacks(blink)
        handler.removeCallbacks(spin)
        monitor.stop()
        surround.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        monitor.release()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        // The dialog only paused this activity; onResume has run or is about to run and picks the source.
        chooseSource()
    }

    private fun chooseSource() {
        val prefs = app.prefs
        surround.grid = prefs.grid
        val problem = if (prefs.demo) getString(R.string.demo_selected) else CameraFrameSource.unavailability(this, prefs.cameraId)
        demo = problem != null
        monitor.stop()
        surround.source = if (problem != null) DemoFrameSource(calibration.rig, prefs.grid)
        else CameraFrameSource(this) { reason -> showBanner(getString(R.string.camera_failed, reason)) }
        when {
            // Never let a generated picture pass for the real surroundings.
            problem != null -> showBanner(getString(R.string.demo_banner, problem))
            !calibration.calibrated -> showBanner(getString(R.string.not_calibrated))
            else -> banner.visibility = View.GONE
        }
    }

    /** On the first start in a car that the original app is already calibrated for. */
    private fun offerImport(): Boolean {
        if (calibration.calibrated || app.prefs.importOffered || !OriginalApp.hasCalibration) return false
        app.prefs.importOffered = true
        ConfigExchange(this) {
            calibration = app.prefs.calibration
            chooseSource()
            refresh()
        }.importInstalled()
        return true
    }

    /** While both apps are active, both react to reverse gear and compete for the camera. */
    private fun offerReplacing() {
        // Not over the picture when it is needed, that is, when a vehicle signal opened it.
        if (app.prefs.replacingOffered || app.display.policy.openedByTrigger || app.signals.state.reversing) return
        if (app.prefs.replacing == true || !OriginalApp.canSwitch(this) || OriginalApp.state(this) != OriginalApp.State.ON) return
        app.prefs.replacingOffered = true
        OriginalApp.offerReplacing(this)
    }

    private fun showBanner(text: String) {
        banner.text = text
        banner.visibility = View.VISIBLE
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) = refresh()

    override fun refresh() {
        if (!::calibration.isInitialized) return
        val d = app.display
        val s = app.signals.state
        val flash = resumed && (s.leftIndicator || s.rightIndicator || s.hazard)
        if (flash != blinking) {
            // Every flashing starts with the lamps on.
            blinking = flash
            blinkOn = true
            handler.removeCallbacks(blink)
            if (flash) handler.postDelayed(blink, BLINK_MS)
        }
        watchBlindSpot(s)
        frame = Frame(d.view, orbit, s, app.prefs.sceneOptions(d.alternate), calibration, blinkOn, monitor.report?.alert ?: BlindSpotAlert.NONE)
        for ((view, button) in navButtons) button.isSelected = view == d.view && !d.rotating
        rotateButton.isSelected = d.rotating
        surround.requestRender()
    }

    /** The detection runs only while a turn signal is on, which spares the processor and avoids needless warnings. */
    private fun watchBlindSpot(s: VehicleState) {
        val side = s.signalledSide.takeIf { resumed && !s.reversing && app.prefs.blindSpotDetection }
        // Without calibration nobody knows which part of the picture is the next lane.
        val able = calibration.calibrated || demo
        val before = monitor.side
        val watched = side.takeIf { able }
        // The detection has to find the moving pictures in place.
        if (demo && resumed && watched != before) {
            surround.source = watched?.let { DemoTrafficSource(calibration.rig, app.prefs.grid, it) } ?: DemoFrameSource(calibration.rig, app.prefs.grid)
        }
        if (watched != null) monitor.watch(watched, calibration.rig, app.prefs.blindSpotSound) else monitor.stop()
        if (side == null) {
            spot.visibility = View.GONE
            return
        }
        val name = getString(if (side == CameraId.LEFT) R.string.side_left else R.string.side_right)
        val report = monitor.report
        val alert = report?.alert ?: BlindSpotAlert.NONE
        spot.text = when {
            !able -> getString(R.string.blind_uncalibrated)
            report?.seeing == false -> getString(R.string.blind_unable)
            alert == BlindSpotAlert.DANGER -> getString(R.string.blind_danger, name)
            alert == BlindSpotAlert.PRESENT -> getString(R.string.blind_present, name)
            else -> getString(R.string.blind_watching, name)
        }
        spot.textSize = if (alert == BlindSpotAlert.NONE) 14f else 24f
        spot.setTextColor(if (alert == BlindSpotAlert.PRESENT) Color.BLACK else Color.WHITE)
        spot.setBackgroundColor((when (alert) { BlindSpotAlert.DANGER -> 0xF0D01818; BlindSpotAlert.PRESENT -> 0xF0FFC81E; else -> 0xB0303840 }).toInt())
        spot.visibility = View.VISIBLE
    }

    override fun close() {
        moveTaskToBack(true)
    }

    private val blink = object : Runnable {
        override fun run() {
            blinkOn = !blinkOn
            handler.postDelayed(this, BLINK_MS)
            refresh()
        }
    }

    private val spin = object : Runnable {
        override fun run() {
            if (app.display.rotating) {
                orbit = orbit.dragged(0.9, 0.0)
                refresh()
            }
            handler.postDelayed(this, 33)
        }
    }

    companion object {
        private const val BLINK_MS = 400L

        /** Set when a vehicle signal rather than the driver opened the view. */
        const val EXTRA_AUTOMATIC = "automatic"

        /** A button press that comes just after a vehicle signal opened the view was meant to open it, too. */
        private const val REOPEN_MS = 700L
    }
}
