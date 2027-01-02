package com.viewer360.app

import android.app.Activity
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.viewer360.core.Doors
import com.viewer360.core.VehicleState

/** What this particular head unit offers, and a way to try the automatic opening without driving. */
class DiagnosticsActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var text: TextView
    private lateinit var fixed: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        actionBar?.setDisplayHomeAsUpEnabled(true)
        fixed = deviceReport()
        val p = (12 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(p, p, p, p)
        }
        root.addView(TextView(this).apply { setText(R.string.diag_simulate) })
        val row = LinearLayout(this)
        fun button(label: Int, change: (VehicleState) -> VehicleState) = row.addView(
            Button(this).apply {
                setText(label)
                isAllCaps = false
                setOnClickListener { app.signals.update(change) }
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
        )
        button(R.string.diag_reverse) { it.copy(reversing = !it.reversing) }
        button(R.string.nav_left) { it.copy(leftIndicator = !it.leftIndicator) }
        button(R.string.nav_right) { it.copy(rightIndicator = !it.rightIndicator) }
        button(R.string.diag_hazard) { it.copy(hazard = !it.hazard) }
        button(R.string.diag_doors) { it.copy(doors = if (it.doors.anyOpen) Doors() else Doors(frontLeft = true)) }
        button(R.string.diag_radar) { s ->
            s.copy(radar = if (s.nearestObstacle != null) VehicleState.NO_ECHO else VehicleState.NO_ECHO.mapIndexed { i, v -> if (i == 8) 0.35f else v })
        }
        button(R.string.diag_clear) { VehicleState() }
        root.addView(row)
        text = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setTextIsSelectable(true)
        }
        root.addView(ScrollView(this).apply { addView(text) })
        setContentView(root)
    }

    override fun onNavigateUp(): Boolean {
        finish()
        return true
    }

    override fun onStart() {
        super.onStart()
        app.signals.acquire()
        app.gps.watched = true
        handler.post(update)
    }

    override fun onStop() {
        handler.removeCallbacks(update)
        app.gps.watched = false
        app.signals.release()
        super.onStop()
    }

    private val update = object : Runnable {
        override fun run() {
            val s = app.signals
            val now = buildString {
                appendLine("share_CANBUS      ${s.shareDataStatus}")
                appendLine("libBodaGpio       ${s.gpioStatus}")
                appendLine("original app      ${OriginalApp.state(this@DiagnosticsActivity).name.lowercase()}")
                appendLine("last broadcast    ${s.lastBroadcast ?: "–"}")
                appendLine("camera            ${app.camera.report}")
                appendLine("navigation        ${app.navigation.report}")
                appendLine("GPS speed         ${app.gps.report}")
                appendLine("overlay allowed   ${Settings.canDrawOverlays(this@DiagnosticsActivity)}")
                appendLine()
                appendLine(s.state.toString().replace(", ", "\n  ").replace("(", "(\n  "))
            }
            val all = now + "\n" + fixed
            // Replacing the text would drop a selection the user is about to copy.
            if (text.text.toString() != all && !text.hasSelection()) text.text = all
            handler.postDelayed(this, 500)
        }
    }

    private fun deviceReport() = buildString {
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} / ${Build.HARDWARE} / Android ${Build.VERSION.RELEASE}")
        appendLine("version ${BuildConfig.VERSION_NAME} ${BuildConfig.FLAVOR}, uid ${Process.myUid()}")
        appendLine()
        val manager = getSystemService(CameraManager::class.java)
        val listed = try {
            manager.cameraIdList.toList()
        } catch (e: CameraAccessException) {
            appendLine("camera list: $e")
            emptyList()
        }
        appendLine("cameras listed: ${listed.ifEmpty { listOf("none") }.joinToString()}")
        for (id in (listed + app.prefs.cameraId).distinct()) {
            val sizes = try {
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                    ?.getOutputSizes(SurfaceTexture::class.java)?.joinToString { "${it.width}x${it.height}" } ?: "no sizes reported"
            } catch (e: IllegalArgumentException) {
                "not present"
            } catch (e: CameraAccessException) {
                "not accessible: ${e.message}"
            }
            appendLine("  camera $id: $sizes")
        }
    }
}
