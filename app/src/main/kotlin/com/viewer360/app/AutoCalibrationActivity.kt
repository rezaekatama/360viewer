package com.viewer360.app

import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.viewer360.core.AutoCalibrationResult
import com.viewer360.core.AutoCalibrator
import com.viewer360.core.CalibrationData
import com.viewer360.core.CameraRig
import com.viewer360.core.DriveRecorder
import com.viewer360.core.FrameSet
import com.viewer360.core.MainView
import com.viewer360.core.Orbit
import com.viewer360.core.SceneBuilder
import com.viewer360.core.SceneOptions
import com.viewer360.core.Seam
import com.viewer360.core.VehicleState
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Finds the cameras from the road itself: roll a few metres, or fine-tune while parked. No mats. */
class AutoCalibrationActivity : ToolActivity() {
    private enum class Phase { IDLE, RECORDING, SOLVING, RESULT }

    private lateinit var view: SurroundView
    private lateinit var hint: TextView
    private lateinit var progress: ProgressBar
    private lateinit var drive: Button
    private lateinit var park: Button
    private lateinit var measure: Button
    private lateinit var compare: Button
    private lateinit var save: Button

    private lateinit var data: CalibrationData
    private var phase = Phase.IDLE
    private var found: AutoCalibrationResult? = null

    /** The generated picture is standing in for the cameras; its result means nothing for the real car. */
    private var demo = false

    @Volatile
    private var shown = CameraRig.nominal()

    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()

    /** Changes with every start and stop, so that late results of an abandoned run are recognised. */
    @Volatile
    private var run = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        data = app.prefs.calibration
        shown = currentRig()
        buildLayout()
        idle()
    }

    /** An uncalibrated car starts from typical mounting positions. */
    private fun currentRig() = if (data.calibrated) data.rig else CameraRig.nominal(data.car)

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildLayout() {
        val root = LinearLayout(this)
        view = SurroundView(this)
        val builder = SceneBuilder(shown)
        val options = app.prefs.sceneOptions(false).copy(layout = SceneOptions().layout, showTrajectory = false, showRadar = false)
        view.scene = { w, h ->
            builder.rig = shown
            builder.build(w, h, MainView.FRONT, Orbit(), VehicleState(), options, true)
        }
        root.addView(view, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        hint = TextView(this).apply {
            setTextColor(0xFFE2E8EE.toInt())
            textSize = 15f
            setPadding(dp(4), dp(4), dp(4), dp(8))
        }
        panel.addView(hint, MATCH_PARENT, WRAP_CONTENT)
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        panel.addView(progress, MATCH_PARENT, dp(20))
        fun button(label: Int, action: () -> Unit) = Button(this).apply {
            setText(label)
            isAllCaps = false
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.nav_button)
            setOnClickListener { action() }
            panel.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { setMargins(dp(2), dp(3), dp(2), dp(3)) })
        }
        drive = button(R.string.auto_drive) { if (phase == Phase.RECORDING) idle() else record() }
        park = button(R.string.auto_park) { tune() }
        measure = button(R.string.calib_measure) {
            measurementsDialog(data.car, null) { car, _ ->
                data = data.copy(car = car)
                shown = currentRig()
                view.requestRender()
            }
        }
        compare = button(R.string.auto_compare) {
            val new = found?.rig ?: return@button
            shown = if (shown === new) currentRig() else new
            compare.setText(if (shown === new) R.string.auto_compare else R.string.auto_compare_back)
            view.requestRender()
        }
        save = button(R.string.save) { store() }.apply { isSelected = true }
        root.addView(ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(dp(250), MATCH_PARENT))
        setContentView(root)
    }

    private fun enter(p: Phase) {
        phase = p
        (view.source as? DemoDriveSource)?.paused = p == Phase.SOLVING
        drive.setText(if (p == Phase.RECORDING) R.string.cancel else if (p == Phase.RESULT) R.string.auto_again else R.string.auto_drive)
        drive.isEnabled = p != Phase.SOLVING
        // Without an earlier calibration a parked car does not show enough.
        park.isEnabled = (p == Phase.IDLE || p == Phase.RESULT) && data.calibrated
        measure.isEnabled = p == Phase.IDLE
        for (b in listOf(drive, park, measure)) b.alpha = if (b.isEnabled) 1f else 0.4f
        val result = if (p == Phase.RESULT) View.VISIBLE else View.GONE
        compare.visibility = result
        save.visibility = result
        progress.visibility = if (p == Phase.RECORDING || p == Phase.SOLVING) View.VISIBLE else View.INVISIBLE
    }

    private fun idle() {
        run++
        view.grab = null
        found = null
        shown = currentRig()
        hint.text = getString(if (demo) R.string.auto_intro_demo else R.string.auto_intro)
        enter(Phase.IDLE)
        view.requestRender()
    }

    private fun record() {
        idle()
        val id = ++run
        enter(Phase.RECORDING)
        hint.setText(R.string.auto_go)
        progress.progress = 0
        // Not from the present calibration: a bad one could be the very reason for doing this.
        val rig = CameraRig.nominal(data.car)
        val recorder = DriveRecorder(rig)
        capture(id) { set ->
            val status = recorder.add(set)
            val percent = (recorder.progress * 100).toInt()
            runOnUiThread {
                if (id != run) return@runOnUiThread
                progress.progress = percent
                when (status) {
                    DriveRecorder.Status.WAITING -> hint.setText(R.string.auto_go)
                    DriveRecorder.Status.RECORDING -> hint.setText(R.string.auto_recording)
                    DriveRecorder.Status.TOO_FAST -> hint.setText(R.string.auto_too_fast)
                    DriveRecorder.Status.DONE -> solve(rig, recorder.frames)
                }
            }
            status != DriveRecorder.Status.DONE
        }
    }

    private fun tune() {
        idle()
        val id = ++run
        enter(Phase.RECORDING)
        val rig = data.rig
        capture(id) { set ->
            runOnUiThread { if (id == run) solve(rig, listOf(set)) }
            false
        }
    }

    /** Hands pictures to [use] on the worker thread, dropping those that arrive too early, until it returns false. */
    private fun capture(id: Int, use: (FrameSet) -> Boolean) {
        busy.set(false)
        val grid = view.grid
        view.grab = { rgb, w, h ->
            if (busy.compareAndSet(false, true)) worker.execute {
                val more = try {
                    id == run && use(FrameSet.fromGrid(rgb, w, h, grid))
                } catch (e: OutOfMemoryError) {
                    failed(id, e)
                    false
                }
                if (more) busy.set(false)
            }
        }
    }

    private fun solve(rig: CameraRig, frames: List<FrameSet>) {
        view.grab = null
        val id = run
        enter(Phase.SOLVING)
        hint.setText(R.string.auto_solving)
        progress.progress = 0
        worker.execute {
            val result = try {
                AutoCalibrator(rig) { p -> runOnUiThread { if (id == run) progress.progress = (p * 100).toInt() } }.solve(frames)
            } catch (e: OutOfMemoryError) {
                failed(id, e)
                return@execute
            }
            runOnUiThread { if (id == run && !isDestroyed) present(result) }
        }
    }

    private fun failed(id: Int, e: Throwable) {
        Log.e(TAG, "Calibration ran out of memory", e)
        runOnUiThread {
            if (id != run || isDestroyed) return@runOnUiThread
            idle()
            hint.setText(R.string.auto_memory)
        }
    }

    private fun present(result: AutoCalibrationResult?) {
        if (result == null) {
            idle()
            hint.setText(R.string.auto_no_texture)
            return
        }
        found = result
        shown = result.rig
        compare.setText(R.string.auto_compare)
        enter(Phase.RESULT)
        save.isEnabled = !demo
        save.alpha = if (demo) 0.4f else 1f
        hint.text = buildString {
            append(getString(if (result.acceptable) R.string.auto_good else R.string.auto_weak))
            append("\n\n")
            for ((seam, q) in result.seams) {
                val value = if (seam in result.weakSeams) getString(R.string.auto_seam_weak) else getString(R.string.auto_seam_cm, q.offset * 100)
                append("${getString(name(seam))}: $value\n")
            }
            if (demo) append("\n").append(getString(R.string.auto_demo_result))
        }
        view.requestRender()
    }

    private fun name(s: Seam) = when (s) {
        Seam.FRONT_LEFT -> R.string.seam_front_left
        Seam.FRONT_RIGHT -> R.string.seam_front_right
        Seam.REAR_LEFT -> R.string.seam_rear_left
        Seam.REAR_RIGHT -> R.string.seam_rear_right
    }

    private fun store() {
        val result = found ?: return
        val write = {
            // Mat marks of an earlier calibration do not belong to these cameras.
            app.prefs.calibration = data.copy(rig = result.rig, points = emptyMap(), measured = true)
            Toast.makeText(this, R.string.calib_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
        if (result.acceptable) write()
        else AlertDialog.Builder(this).setMessage(R.string.auto_confirm_weak)
            .setPositiveButton(R.string.save) { _, _ -> write() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    override fun onResume() {
        super.onResume()
        val prefs = app.prefs
        view.grid = prefs.grid
        val problem = if (prefs.demo) getString(R.string.demo_selected) else CameraFrameSource.unavailability(this, prefs.cameraId)
        demo = problem != null
        view.source = if (demo) DemoDriveSource(data.car, prefs.grid)
        else CameraFrameSource(this, prefs.cameraId, prefs.pictureSize) { reason -> hint.text = getString(R.string.camera_failed, reason) }
        // A finished result survives a short trip to another app, a half recorded drive does not.
        if (phase == Phase.IDLE || phase == Phase.RECORDING) idle()
        view.onResume()
    }

    override fun onPause() {
        view.grab = null
        view.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        run++
        worker.shutdownNow()
        super.onDestroy()
    }
}
