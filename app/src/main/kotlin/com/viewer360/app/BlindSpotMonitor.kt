package com.viewer360.app

import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.viewer360.core.BlindSpotAlert
import com.viewer360.core.BlindSpotDetector
import com.viewer360.core.BlindSpotReport
import com.viewer360.core.CameraId
import com.viewer360.core.CameraRig
import com.viewer360.core.FrameSet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Looks for vehicles beside the car while a turn signal is on. Main thread only. */
class BlindSpotMonitor(private val view: SurroundView, private val onChange: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var tone: ToneGenerator? = null
    private var sound = false

    /** How many pictures in a row were too dark. The first ones of a camera often are. */
    private var dark = 0

    /** Identifies the present watch, so that late results of an earlier one are ignored. */
    @Volatile
    private var run = 0

    /** The side being watched. */
    var side: CameraId? = null
        private set

    /** The latest result; null while there is none yet. */
    var report: BlindSpotReport? = null
        private set

    private val overdue = Runnable { publish(BlindSpotReport(BlindSpotAlert.NONE, seeing = false)) }

    fun watch(side: CameraId, rig: CameraRig, sound: Boolean) {
        this.sound = sound
        if (side == this.side) return
        stop()
        this.side = side
        dark = 0
        val id = ++run
        val detector = BlindSpotDetector(rig, side)
        val wanted = listOf(side, CameraId.FRONT)
        val grid = view.grid
        val busy = AtomicBoolean()
        view.grab = { rgb, w, h ->
            val now = view.source?.pictureTimeMs ?: SystemClock.uptimeMillis()
            if (id == run && busy.compareAndSet(false, true)) worker.execute {
                try {
                    if (id == run) {
                        val result = detector.add(FrameSet.fromGrid(rgb, w, h, grid, wanted), now)
                        main.post {
                            if (id == run) {
                                dark = if (result.seeing) 0 else dark + 1
                                publish(if (dark in 1 until DARK) BlindSpotReport(BlindSpotAlert.NONE) else result)
                            }
                        }
                    }
                } finally {
                    busy.set(false)
                }
            }
        }
        if (view.source?.pictureTimeMs == null) main.postDelayed(overdue, FIRST_MS)
    }

    fun stop() {
        if (side == null) return
        run++
        view.grab = null
        main.removeCallbacks(overdue)
        side = null
        report = null
    }

    fun release() {
        stop()
        worker.shutdown()
        tone?.release()
        tone = null
    }

    private fun publish(new: BlindSpotReport) {
        val before = report
        report = new
        main.removeCallbacks(overdue)
        // Without new pictures nothing may be claimed. Generated ones may take their time.
        if (new.seeing && view.source?.pictureTimeMs == null) main.postDelayed(overdue, OVERDUE_MS)
        if (new.alert > (before?.alert ?: BlindSpotAlert.NONE)) beep(new.alert)
        if (before == null || before.alert != new.alert || before.seeing != new.seeing) onChange()
    }

    private fun beep(alert: BlindSpotAlert) {
        if (!sound) return
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_MUSIC, 90).also { tone = it }
            t.startTone(if (alert == BlindSpotAlert.DANGER) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP)
        } catch (e: RuntimeException) {
            Log.w(TAG, "No sound", e) // all audio tracks taken
        }
    }

    private companion object {
        /** Opening the camera takes a while. */
        const val FIRST_MS = 4000L
        const val DARK = 5
        const val OVERDUE_MS = 1500L
    }
}
