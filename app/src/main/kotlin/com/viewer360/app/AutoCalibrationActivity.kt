package com.viewer360.app

import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import com.viewer360.core.CalibrationPackage
import com.viewer360.core.CameraRig
import com.viewer360.core.DriveRecorder
import com.viewer360.core.FrameSet
import com.viewer360.core.MainView
import com.viewer360.core.Orbit
import com.viewer360.core.SceneBuilder
import com.viewer360.core.SceneOptions
import com.viewer360.core.Seam
import com.viewer360.core.VehicleState
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds the cameras from the road itself: roll a few metres, or fine-tune while parked. No mats.
 *
 * With [EXTRA_PACKAGE] it takes the same pictures, but stores them for a calculation elsewhere.
 */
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

    /** Only take pictures. */
    private var packing = false
    private val pictures by lazy { packageDir(this) }

    /** What has been taken, and in which way. */
    private var packed = emptyList<File>()
    private var packedDriving = false

    /** Changes with every start and stop, so that late results of an abandoned run are recognised. */
    @Volatile
    private var run = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        packing = intent.getBooleanExtra(EXTRA_PACKAGE, false)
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
        park = button(if (packing) R.string.pack_park else R.string.auto_park) { tune() }
        measure = button(R.string.calib_measure) {
            measurementsDialog(data.car, null) { car, _ ->
                data = data.fittedTo(car)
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
        save = button(if (packing) R.string.pack_save else R.string.save) { if (packing) choosePlace() else store() }.apply { isSelected = true }
        root.addView(ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(dp(250), MATCH_PARENT))
        setContentView(root)
    }

    private fun enter(p: Phase) {
        phase = p
        (view.source as? DemoDriveSource)?.paused = p == Phase.SOLVING
        drive.setText(if (p == Phase.RECORDING) R.string.cancel else if (p == Phase.RESULT) R.string.auto_again else R.string.auto_drive)
        drive.isEnabled = p != Phase.SOLVING
        // Without an earlier calibration a parked car does not show enough.
        park.isEnabled = (p == Phase.IDLE || p == Phase.RESULT) && (data.calibrated || packing)
        measure.isEnabled = p == Phase.IDLE
        for (b in listOf(drive, park, measure)) b.alpha = if (b.isEnabled) 1f else 0.4f
        val result = if (p == Phase.RESULT) View.VISIBLE else View.GONE
        compare.visibility = if (packing) View.GONE else result
        save.visibility = result
        progress.visibility = if (p == Phase.RECORDING || p == Phase.SOLVING) View.VISIBLE else View.INVISIBLE
    }

    private fun idle() {
        run++
        view.grab = null
        found = null
        shown = currentRig()
        hint.text = when {
            packing -> getString(R.string.pack_intro) + if (demo) "\n\n" + getString(R.string.pack_demo) else ""
            else -> getString(if (demo) R.string.auto_intro_demo else R.string.auto_intro)
        }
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
        val album = if (packing) Album() else null
        capture(id) { rgb, w, h ->
            val set = frames(rgb, w, h)
            val status = recorder.add(set)
            if (recorder.last === set) {
                // Back at one means that the recording has started over.
                if (recorder.count == 1) album?.clear()
                album?.add(rgb, w, h)
            }
            val percent = (recorder.progress * 100).toInt()
            runOnUiThread {
                if (id != run) return@runOnUiThread
                progress.progress = percent
                when (status) {
                    DriveRecorder.Status.WAITING -> hint.setText(R.string.auto_go)
                    DriveRecorder.Status.RECORDING -> hint.setText(R.string.auto_recording)
                    DriveRecorder.Status.TOO_FAST -> hint.setText(R.string.auto_too_fast)
                    DriveRecorder.Status.DONE ->
                        if (album == null) solve(rig, recorder.frames)
                        else taken(if (recorder.backwards) album.files.reversed() else album.files.toList(), driving = true)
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
        if (packing) {
            hint.setText(R.string.exchange_busy)
            progress.progress = 0
            val album = Album()
            capture(id) { rgb, w, h ->
                album.add(rgb, w, h)
                val more = album.files.size < PARKED
                if (!more) runOnUiThread { if (id == run) taken(album.files.toList(), driving = false) }
                more
            }
            return
        }
        capture(id) { rgb, w, h ->
            val set = frames(rgb, w, h)
            runOnUiThread { if (id == run) solve(rig, listOf(set)) }
            false
        }
    }

    /** In the size the calculation works with. */
    private fun frames(rgb: IntArray, width: Int, height: Int): FrameSet {
        val (small, w, h) = FrameSet.reduced(rgb, width, height, 1280)
        return FrameSet.fromGrid(small, w, h, view.grid)
    }

    /** Hands pictures to [use] on the worker thread, one after the other, until it returns false. */
    private fun capture(id: Int, use: (rgb: IntArray, width: Int, height: Int) -> Boolean) {
        val busy = AtomicBoolean()
        view.grabSize = if (packing) packageSize() else 1280 to 720
        view.grabReady = { !busy.get() }
        view.grab = { rgb, w, h ->
            if (busy.compareAndSet(false, true)) worker.execute {
                val more = try {
                    id == run && use(rgb, w, h)
                } catch (e: OutOfMemoryError) {
                    failed(id, e, R.string.auto_memory)
                    false
                } catch (e: IOException) {
                    failed(id, e, R.string.pack_disk)
                    false
                }
                if (more) busy.set(false)
            }
        }
    }

    /** As the camera delivers it, but not beyond what every graphics chip can handle. */
    private fun packageSize() = if (demo) 1280 to 720 else app.prefs.pictureSize.let { if (it.first > 2560) 2560 to 1440 else it }

    /** The pictures taken so far, as files. Used on the worker thread. */
    private inner class Album {
        val files = ArrayList<File>()

        init {
            pictures.deleteRecursively()
        }

        fun clear() {
            files.forEach { it.delete() }
            files.clear()
        }

        fun add(rgb: IntArray, width: Int, height: Int) {
            if (!pictures.isDirectory && !pictures.mkdirs()) throw IOException("Cannot create $pictures")
            for (i in rgb.indices) rgb[i] = rgb[i] or (0xff shl 24)
            val bitmap = Bitmap.createBitmap(rgb, width, height, Bitmap.Config.ARGB_8888)
            val file = File(pictures, "${files.size}.jpg")
            file.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) throw IOException("Cannot write $file") }
            bitmap.recycle()
            files += file
        }
    }

    private fun taken(files: List<File>, driving: Boolean) {
        view.grab = null
        packed = files
        packedDriving = driving
        enter(Phase.RESULT)
        hint.text = getString(R.string.pack_taken, files.size)
        choosePlace()
    }

    private fun choosePlace() {
        val name = "360viewer-kalibrasi-" + SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date()) + ".zip"
        val places = ArrayList<Pair<String, () -> Unit>>()
        places += getString(R.string.pack_pick) to {
            try {
                @Suppress("DEPRECATION") // the replacement needs AndroidX
                startActivityForResult(
                    Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, name),
                    REQUEST_PLACE,
                )
            } catch (e: ActivityNotFoundException) {
                hint.setText(R.string.exchange_no_chooser)
            }
        }
        getExternalFilesDir("paket")?.let { dir ->
            val file = File(dir, name)
            places += getString(R.string.exchange_own, dir.path) to { write(file.path) { file.outputStream() } }
        }
        AlertDialog.Builder(this).setTitle(R.string.pack_save).setItems(places.map { it.first }.toTypedArray()) { _, i -> places[i].second() }
            .setNegativeButton(R.string.cancel, null).show()
    }

    @Deprecated("The replacement needs AndroidX")
    override fun onActivityResult(requestCode: Int, resultCode: Int, result: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, result)
        val uri: Uri = result?.data ?: return
        if (requestCode != REQUEST_PLACE || resultCode != RESULT_OK) return
        if (packed.isEmpty()) {
            // Android has ended the app behind the file chooser.
            hint.setText(R.string.pack_lost)
            return
        }
        write(contentResolver.fileName(uri)) {
            contentResolver.openOutputStream(uri, "w") ?: throw IOException("Cannot write $uri")
        }
    }

    private fun write(name: String, open: () -> OutputStream) {
        val content = CalibrationPackage(data, view.grid, packedDriving, demo)
        val files = packed
        val id = run
        save.isEnabled = false
        hint.setText(R.string.exchange_busy)
        worker.execute {
            val problem = try {
                content.write(open(), files)
                null
            } catch (e: IOException) {
                e
            } catch (e: SecurityException) {
                e
            }
            if (problem != null) Log.w(TAG, "Package not written", problem)
            runOnUiThread {
                if (id != run || isDestroyed) return@runOnUiThread
                save.isEnabled = true
                hint.text = if (problem == null) getString(R.string.pack_done, name) else getString(R.string.exchange_failed, problem.message ?: problem.javaClass.simpleName)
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
                failed(id, e, R.string.auto_memory)
                return@execute
            }
            runOnUiThread { if (id == run && !isDestroyed) present(result) }
        }
    }

    private fun failed(id: Int, e: Throwable, message: Int) {
        Log.e(TAG, "Calibration failed", e)
        runOnUiThread {
            if (id != run || isDestroyed) return@runOnUiThread
            idle()
            hint.setText(message)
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
        // Pictures of the surroundings are not left lying around.
        if (packing && isFinishing) worker.execute { pictures.deleteRecursively() }
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_PACKAGE = "package"

        /** Where the pictures wait until they are saved. */
        fun packageDir(context: Context) = File(context.cacheDir, "package")

        private const val REQUEST_PLACE = 81

        /** Several pictures of the same view help against noise. */
        private const val PARKED = 3
    }
}
