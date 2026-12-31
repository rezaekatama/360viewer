package com.viewer360.app

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.viewer360.core.Blend
import com.viewer360.core.CalibrationData
import com.viewer360.core.CalibrationResult
import com.viewer360.core.Calibrator
import com.viewer360.core.CameraId
import com.viewer360.core.CameraRig
import com.viewer360.core.CarDimensions
import com.viewer360.core.Draw
import com.viewer360.core.Mat4
import com.viewer360.core.MatLayout
import com.viewer360.core.Mesh
import com.viewer360.core.Pane
import com.viewer360.core.PaneScene
import com.viewer360.core.SyntheticScene
import com.viewer360.core.VertexFormat
import kotlin.math.hypot

/** Marks the corners of the four calibration mats in every camera picture and solves for the cameras. */
class CalibrationActivity : ToolActivity() {
    private lateinit var view: SurroundView
    private lateinit var marks: MarksView
    private lateinit var hint: TextView
    private lateinit var saveButton: Button
    private val cameraButtons = HashMap<CameraId, Button>()

    private var car = CarDimensions()
    private var mats = MatLayout()
    private val points = HashMap<CameraId, MutableList<DoubleArray>>()

    /** Cameras whose points the user has moved; the others follow the measurements. */
    private val edited = HashSet<CameraId>()
    private var camera = CameraId.FRONT
    private var solving = false

    /** Magnifier position in picture pixels, null while hidden. */
    @Volatile
    private var focus: DoubleArray? = null

    @Volatile
    private var shown = CameraId.FRONT

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val data = app.prefs.calibrationDraft ?: app.prefs.calibration
        car = data.car
        mats = data.mats
        for ((id, list) in data.points) {
            points[id] = list.map { it.copyOf() }.toMutableList()
            edited += id
        }
        for (id in CameraId.entries) if (id !in edited) points[id] = expected(id)
        buildLayout()
        select(CameraId.FRONT)
    }

    /** Where the mats would appear with nominally mounted cameras. */
    private fun expected(id: CameraId): MutableList<DoubleArray> {
        val cam = CameraRig.nominal(car)[id]
        return mats.pointsFor(id, car).map { p ->
            val q = cam.project(p) ?: doubleArrayOf(WIDTH / 2, HEIGHT / 2)
            doubleArrayOf(q[0].coerceIn(0.0, WIDTH), q[1].coerceIn(0.0, HEIGHT))
        }.toMutableList()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun buildLayout() {
        val root = LinearLayout(this)
        val picture = FrameLayout(this)
        view = SurroundView(this)
        view.scene = ::scene
        marks = MarksView(this)
        picture.addView(view, MATCH_PARENT, MATCH_PARENT)
        picture.addView(marks, MATCH_PARENT, MATCH_PARENT)
        root.addView(picture, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        fun button(parent: LinearLayout, text: CharSequence, action: () -> Unit) = Button(this).apply {
            this.text = text
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            setTextColor(Color.WHITE)
            setBackgroundResource(R.drawable.nav_button)
            setOnClickListener { action() }
            parent.addView(this, LinearLayout.LayoutParams(0, dp(46), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
        }
        fun row() = LinearLayout(this).also { panel.addView(it, MATCH_PARENT, WRAP_CONTENT) }
        val first = row()
        cameraButtons[CameraId.FRONT] = button(first, getString(R.string.nav_front)) { select(CameraId.FRONT) }
        cameraButtons[CameraId.REAR] = button(first, getString(R.string.nav_rear)) { select(CameraId.REAR) }
        val second = row()
        cameraButtons[CameraId.LEFT] = button(second, getString(R.string.nav_left)) { select(CameraId.LEFT) }
        cameraButtons[CameraId.RIGHT] = button(second, getString(R.string.nav_right)) { select(CameraId.RIGHT) }
        hint = TextView(this).apply {
            setText(R.string.calib_hint)
            setTextColor(0xFFC4CCD4.toInt())
            textSize = 13f
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        panel.addView(hint, MATCH_PARENT, WRAP_CONTENT)
        val arrows = row()
        button(arrows, "◀") { nudge(-1.0, 0.0) }
        button(arrows, "▲") { nudge(0.0, -1.0) }
        button(arrows, "▼") { nudge(0.0, 1.0) }
        button(arrows, "▶") { nudge(1.0, 0.0) }
        button(row(), getString(R.string.calib_measure)) { editMeasurements() }
        button(row(), getString(R.string.calib_reset)) {
            AlertDialog.Builder(this).setMessage(R.string.calib_confirm_reset)
                .setPositiveButton(R.string.calib_reset) { _, _ ->
                    edited -= camera
                    points[camera] = expected(camera)
                    refresh()
                }
                .setNegativeButton(R.string.cancel, null).show()
        }
        saveButton = button(row(), getString(R.string.calib_save)) { solve() }.apply { isSelected = true }
        root.addView(ScrollView(this).apply { addView(panel) }, LinearLayout.LayoutParams(dp(220), MATCH_PARENT))
        setContentView(root)
    }

    private fun select(id: CameraId) {
        camera = id
        shown = id
        focus = null
        marks.selected = -1
        for ((c, b) in cameraButtons) b.isSelected = c == id
        refresh()
    }

    private fun refresh() {
        marks.invalidate()
        view.requestRender()
    }

    private fun nudge(dx: Double, dy: Double) {
        val i = marks.selected
        if (i >= 0) move(i, points.getValue(camera)[i][0] + dx, points.getValue(camera)[i][1] + dy)
    }

    private fun move(index: Int, x: Double, y: Double) {
        val p = doubleArrayOf(x.coerceIn(0.0, WIDTH), y.coerceIn(0.0, HEIGHT))
        points.getValue(camera)[index] = p
        edited += camera
        focus = p
        refresh()
    }

    override fun onResume() {
        super.onResume()
        val prefs = app.prefs
        view.grid = prefs.grid
        val demo = prefs.demo || CameraFrameSource.unavailability(this, prefs.cameraId) != null
        view.source = if (demo) {
            val rig = CameraRig.nominal(car)
            DemoFrameSource(rig, prefs.grid, SyntheticScene(rig, mats))
        } else {
            CameraFrameSource(this, prefs.cameraId, prefs.pictureSize) { reason -> hint.text = getString(R.string.camera_failed, reason) }
        }
        view.onResume()
    }

    override fun onPause() {
        view.onPause()
        if (!saved) app.prefs.calibrationDraft = CalibrationData(car, mats, CameraRig.nominal(car), points.filterKeys { it in edited })
        super.onPause()
    }

    private var saved = false

    private fun solve() {
        if (solving) return
        solving = true
        saveButton.isEnabled = false
        val carNow = car
        val matsNow = mats
        val marked = points.mapValues { (_, list) -> list.map { it.copyOf() } }
        Thread({
            val nominal = CameraRig.nominal(carNow)
            val results = CameraId.entries.associateWith { Calibrator.solve(nominal[it], matsNow.pointsFor(it, carNow), marked.getValue(it)) }
            runOnUiThread { if (!isDestroyed) present(carNow, matsNow, marked, results) }
        }, "calibration").start()
    }

    private fun present(car: CarDimensions, mats: MatLayout, marked: Map<CameraId, List<DoubleArray>>, results: Map<CameraId, CalibrationResult>) {
        solving = false
        saveButton.isEnabled = true
        val rms = CameraId.entries.map { results.getValue(it).rmsPixels.coerceAtMost(999.0) }
        hint.text = getString(R.string.calib_result, rms[0], rms[1], rms[2], rms[3])
        val store = {
            app.prefs.calibration = CalibrationData(car, mats, CameraRig(car, results.mapValues { it.value.camera }), marked)
            saved = true
            Toast.makeText(this, R.string.calib_saved, Toast.LENGTH_SHORT).show()
            finish()
        }
        val poor = CameraId.entries.filter { !results.getValue(it).acceptable }
        if (poor.isEmpty()) {
            store()
            return
        }
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.calib_poor, poor.joinToString { cameraButtons.getValue(it).text }))
            .setPositiveButton(R.string.save) { _, _ -> store() }
            .setNegativeButton(R.string.cancel) { _, _ -> select(poor.first()) }
            .show()
    }

    private class Field(val label: Int, val metres: Double, val range: IntRange)

    private fun editMeasurements() {
        val fields = listOf(
            Field(R.string.m_length, car.length, 200..900), Field(R.string.m_width, car.width, 120..280),
            Field(R.string.m_height, car.height, 100..350), Field(R.string.m_wheelbase, car.wheelbase, 150..600),
            Field(R.string.m_overhang, car.rearOverhang, 20..250), Field(R.string.m_mirror, car.mirrorFromFront, 50..350),
            Field(R.string.m_front_height, car.frontCameraHeight, 20..200), Field(R.string.m_rear_height, car.rearCameraHeight, 20..320),
            Field(R.string.m_side_height, car.sideCameraHeight, 50..250), Field(R.string.m_mat_size, mats.size, 20..200),
            Field(R.string.m_mat_front, mats.frontGap, 0..300), Field(R.string.m_mat_rear, mats.rearGap, 0..300),
            Field(R.string.m_mat_side, mats.sideGap, 0..200),
        )
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(8))
        }
        val inputs = fields.map { f ->
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            row.addView(TextView(this).apply { setText(f.label) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val input = EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                contentDescription = getString(f.label)
                setText(Math.round(f.metres * 100).toString())
            }
            row.addView(input, dp(90), WRAP_CONTENT)
            list.addView(row)
            input
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.calib_measure)
            .setView(ScrollView(this).apply { addView(list) })
            .setPositiveButton(R.string.save, null).setNegativeButton(R.string.cancel, null).show()
        // Set separately so that a wrong number keeps the dialog open.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            var valid = true
            val v = fields.indices.map { i ->
                val n = inputs[i].text.toString().toIntOrNull()
                val r = fields[i].range
                if (n == null || n !in r) {
                    inputs[i].error = getString(R.string.number_invalid, r.first.toString(), r.last.toString())
                    valid = false
                }
                (n ?: 0) / 100.0
            }
            if (valid) {
                car = CarDimensions(v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7], v[8])
                mats = MatLayout(v[9], v[10], v[11], v[12])
                for (id in CameraId.entries) if (id !in edited) points[id] = expected(id)
                refresh()
                dialog.dismiss()
            }
        }
    }

    // --- picture ---

    /** Largest 16:9 rectangle in a view of the given size: x, y, width, height. */
    private fun pictureRect(w: Int, h: Int): IntArray {
        val width = minOf(w, h * 16 / 9)
        val height = width * 9 / 16
        return intArrayOf((w - width) / 2, (h - height) / 2, width, height)
    }

    /** Magnifier square; on the side away from the point, so that finger and picture stay visible. */
    private fun magnifierRect(w: Int, h: Int, f: DoubleArray): IntArray {
        val size = minOf(w, h) * 2 / 5
        return intArrayOf(if (f[0] < WIDTH / 2) w - size else 0, 0, size, size)
    }

    private fun quad(u0: Double, v0: Double, u1: Double, v1: Double) = Mesh(
        VertexFormat.TEXTURED,
        floatArrayOf(
            -1f, -1f, 0f, u0.toFloat(), v1.toFloat(), 1f,
            1f, -1f, 0f, u1.toFloat(), v1.toFloat(), 1f,
            1f, 1f, 0f, u1.toFloat(), v0.toFloat(), 1f,
            -1f, 1f, 0f, u0.toFloat(), v0.toFloat(), 1f,
        ),
        shortArrayOf(0, 1, 2, 0, 2, 3),
    )

    private val whole = quad(0.0, 0.0, 1.0, 1.0)

    /** GL thread. GL counts rows from the bottom. */
    private fun scene(w: Int, h: Int): List<PaneScene> {
        val id = shown
        fun pane(r: IntArray, mesh: Mesh) =
            PaneScene(Pane(r[0], h - r[1] - r[3], r[2], r[3]), listOf(Draw(mesh, Mat4.IDENTITY, Blend.NONE, camera = id)))
        val out = arrayListOf(pane(pictureRect(w, h), whole))
        focus?.let { f ->
            val r = MAGNIFIED / 2
            out += pane(magnifierRect(w, h, f), quad((f[0] - r) / WIDTH, (f[1] - r) / HEIGHT, (f[0] + r) / WIDTH, (f[1] + r) / HEIGHT))
        }
        return out
    }

    /** Draws and moves the eight marks on top of the picture. */
    private inner class MarksView(context: Context) : View(context) {
        var selected = -1
        private var offsetX = 0f
        private var offsetY = 0f
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2).toFloat()
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(16).toFloat()
            isFakeBoldText = true
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        private val path = Path()

        private fun onScreen(p: DoubleArray, r: IntArray) =
            floatArrayOf((r[0] + p[0] / WIDTH * r[2]).toFloat(), (r[1] + p[1] / HEIGHT * r[3]).toFloat())

        override fun onDraw(canvas: Canvas) {
            val r = pictureRect(width, height)
            val list = points[camera] ?: return
            val at = list.map { onScreen(it, r) }
            for (m in 0..1) {
                line.color = if (m == 0) COLORS[0] else COLORS[1]
                path.reset()
                for (k in 0..3) at[m * 4 + k].let { if (k == 0) path.moveTo(it[0], it[1]) else path.lineTo(it[0], it[1]) }
                path.close()
                canvas.drawPath(path, line)
            }
            val s = dp(9).toFloat()
            for ((i, p) in at.withIndex()) {
                val c = if (i == selected) Color.WHITE else COLORS[i / 4]
                line.color = c
                label.color = c
                canvas.drawLine(p[0] - s, p[1], p[0] + s, p[1], line)
                canvas.drawLine(p[0], p[1] - s, p[0], p[1] + s, line)
                canvas.drawText((i + 1).toString(), p[0] + s, p[1] - s / 2, label)
            }
            focus?.let { f ->
                val b = magnifierRect(width, height, f)
                line.color = Color.WHITE
                val cx = b[0] + b[2] / 2f
                val cy = b[1] + b[3] / 2f
                canvas.drawRect(b[0].toFloat(), b[1].toFloat(), (b[0] + b[2]).toFloat(), (b[1] + b[3]).toFloat(), line)
                canvas.drawLine(cx - s * 2, cy, cx + s * 2, cy, line)
                canvas.drawLine(cx, cy - s * 2, cx, cy + s * 2, line)
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val r = pictureRect(width, height)
            if (r[2] == 0 || r[3] == 0) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val at = points.getValue(camera).map { onScreen(it, r) }
                    val nearest = at.indices.minBy { hypot(at[it][0] - e.x, at[it][1] - e.y) }
                    val near = hypot(at[nearest][0] - e.x, at[nearest][1] - e.y) < dp(40)
                    selected = if (near) nearest else -1
                    focus = if (near) points.getValue(camera)[nearest] else null
                    // The mark keeps its distance to the finger instead of jumping underneath it.
                    if (near) {
                        offsetX = at[nearest][0] - e.x
                        offsetY = at[nearest][1] - e.y
                    }
                    refresh()
                }
                MotionEvent.ACTION_MOVE -> if (selected >= 0) {
                    move(selected, (e.x + offsetX - r[0]) / r[2] * WIDTH, (e.y + offsetY - r[1]) / r[3] * HEIGHT)
                }
            }
            return true
        }
    }

    private companion object {
        const val WIDTH = 1280.0
        const val HEIGHT = 720.0

        /** Picture pixels across the magnifier. */
        const val MAGNIFIED = 90.0
        val COLORS = intArrayOf(0xFFFFC21A.toInt(), 0xFF35D0F2.toInt())
    }
}
