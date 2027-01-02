package com.viewer360.core

import kotlin.math.cos
import kotlin.math.hypot

/** Turns the fixes of a satellite receiver into a usable road speed in m/s. */
class SpeedFilter {
    private var value = 0.0
    private var reportedAt: Long? = null
    private var anchorTime: Long? = null
    private var anchorLat = 0.0
    private var anchorLon = 0.0

    /**
     * [reported] is the speed from the receiver in m/s, or null when this fix does not carry one, [accuracy] how far off
     * the position may be in metres.
     */
    fun next(timeMs: Long, lat: Double, lon: Double, reported: Double?, accuracy: Double): Double {
        val seconds = anchorTime?.let { (timeMs - it) / 1000.0 } ?: Double.MAX_VALUE
        when {
            reported != null -> {
                value = reported
                reportedAt = timeMs
                anchor(timeMs, lat, lon)
            }
            // Many receivers only put the speed in every other fix: keep the last one meanwhile.
            reportedAt?.let { timeMs - it < 3_000 } == true -> anchor(timeMs, lat, lon)
            // No speed from this chip at all: measure it, over at least a second to tame the noise.
            seconds > 10 -> {
                value = 0.0
                anchor(timeMs, lat, lon)
            }
            seconds >= 0.95 -> {
                val moved = distance(lat, lon)
                val v = moved / seconds
                // The position wanders while parked.
                value = if (moved < accuracy * 0.5 && v < 3) 0.0 else v
                anchor(timeMs, lat, lon)
            }
        }
        if (value < 0.7 || value > 90) value = 0.0
        return value
    }

    fun reset() {
        value = 0.0
        anchorTime = null
        reportedAt = null
    }

    private fun anchor(t: Long, lat: Double, lon: Double) {
        anchorTime = t
        anchorLat = lat
        anchorLon = lon
    }

    private fun distance(lat: Double, lon: Double) =
        hypot((lat - anchorLat) * METRES_PER_DEGREE, (lon - anchorLon) * METRES_PER_DEGREE * cos(Math.toRadians(lat)))

    private companion object {
        const val METRES_PER_DEGREE = 111_195.0
    }
}
