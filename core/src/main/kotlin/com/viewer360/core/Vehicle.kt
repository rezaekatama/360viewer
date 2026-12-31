package com.viewer360.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class Doors(
    val frontLeft: Boolean = false,
    val frontRight: Boolean = false,
    val rearLeft: Boolean = false,
    val rearRight: Boolean = false,
    val hood: Boolean = false,
    val trunk: Boolean = false,
) {
    val anyOpen get() = frontLeft || frontRight || rearLeft || rearRight || hood || trunk

    /** True when a door is open here that was closed in [before]. */
    fun openedSince(before: Doors) = (frontLeft && !before.frontLeft) || (frontRight && !before.frontRight) ||
        (rearLeft && !before.rearLeft) || (rearRight && !before.rearRight) ||
        (hood && !before.hood) || (trunk && !before.trunk)
}

/** Everything known about the car right now, whichever interface it came from. */
data class VehicleState(
    val reversing: Boolean = false,
    val leftIndicator: Boolean = false,
    val rightIndicator: Boolean = false,
    val hazard: Boolean = false,
    val doors: Doors = Doors(),
    val speedKmh: Int = 0,
    /** Steering position, -1 full left to 1 full right. */
    val steering: Double = 0.0,
    /** See [Guides.radar]. */
    val radar: List<Float> = NO_ECHO,
) {
    val turningLeft get() = leftIndicator && !rightIndicator && !hazard
    val turningRight get() = rightIndicator && !leftIndicator && !hazard

    /** The side the driver is about to move to, as a camera. */
    val signalledSide get() = if (turningLeft) CameraId.LEFT else if (turningRight) CameraId.RIGHT else null
    val nearestObstacle: Float? get() = radar.filter { it >= 0 }.minOrNull()

    companion object {
        val NO_ECHO: List<Float> = List(12) { -1f }
    }
}

/**
 * Message formats found in the vendor app. Two transports carry them: the
 * `com.percherry.roundadas.*` broadcasts and HZBHD's "share data" binder service.
 * Malformed messages leave the state unchanged.
 */
object VehicleProtocol {
    const val ACTION_CAN = "com.percherry.roundadas.LOOK_AROUND_360_CAN"
    const val ACTION_CAN_EVENT = "com.percherry.roundadas.LOOK_AROUND_360_CAN_DataEvent"
    const val ACTION_SPEECH = "com.percherry.roundadas.LOOK_AROUND_360_SPEECH"
    const val EXTRA_SPEECH_COMMAND = "car360cmd"

    /** Broadcast steering angles span -350..350. */
    private const val BROADCAST_STEERING_RANGE = 350.0

    /** The share-data service reports -25..25 with the opposite sign. */
    private const val SHARE_STEERING_RANGE = 25.0

    /** Radar levels from the share-data service are steps of 15 cm; 0 means no echo. */
    private const val RADAR_STEP_METRES = 0.15f

    val BROADCAST_KEYS = listOf("gear_box", "light", "double_flash", "speed", "radar", "steering_wheel", "door")

    fun applyBroadcast(state: VehicleState, key: String, json: String): VehicleState = guarded(state) {
        val o = JSONObject(json)
        when (key.lowercase()) {
            "gear_box" -> state.copy(reversing = o.optString("mode").equals("R", ignoreCase = true))
            "light" -> {
                val left = o.optString("turn_left").equals("on", ignoreCase = true)
                val right = o.optString("turn_right").equals("on", ignoreCase = true)
                state.copy(leftIndicator = left, rightIndicator = right, hazard = left && right)
            }
            "double_flash" -> state.copy(hazard = o.optInt("double_flash") == 1)
            "speed" -> state.copy(speedKmh = o.optInt("current_speed", state.speedKmh))
            "steering_wheel" -> state.copy(steering = (o.getDouble("angle") / BROADCAST_STEERING_RANGE).coerceIn(-1.0, 1.0))
            "door" -> state.copy(
                doors = Doors(
                    frontLeft = o.optInt("front_left") == 1,
                    frontRight = o.optInt("front_right") == 1,
                    rearLeft = o.optInt("back_left") == 1,
                    rearRight = o.optInt("back_right") == 1,
                    hood = o.optInt("hood") == 1,
                    trunk = o.optInt("luggage") == 1,
                ),
            )
            "radar" -> state.copy(radar = sixFloats(o.getJSONArray("front")) + sixFloats(o.getJSONArray("back")))
            else -> state
        }
    }

    fun applyShareSpeed(state: VehicleState, value: Int) = if (value < 0) state else state.copy(speedKmh = value)

    fun applyShareSteering(state: VehicleState, value: Int) =
        state.copy(steering = (-value / SHARE_STEERING_RANGE).coerceIn(-1.0, 1.0))

    fun applyShareDoors(state: VehicleState, json: String) = guarded(state) {
        val o = JSONObject(json)
        state.copy(
            doors = Doors(
                frontLeft = o.optBoolean("door_left_front"),
                frontRight = o.optBoolean("door_right_front"),
                rearLeft = o.optBoolean("door_left_rear"),
                rearRight = o.optBoolean("door_right_rear"),
                hood = o.optBoolean("door_front"),
                trunk = o.optBoolean("door_back"),
            ),
        )
    }

    fun applyShareRadar(state: VehicleState, front: Boolean, json: String) = guarded(state) {
        val o = JSONObject(json)
        val inner = listOf("left", "left_mid", "right_mid", "right").map {
            val level = o.optInt(it)
            if (level <= 0) -1f else level * RADAR_STEP_METRES
        }
        val six = listOf(-1f) + inner + listOf(-1f)
        state.copy(radar = if (front) six + state.radar.drop(6) else state.radar.take(6) + six)
    }

    private fun sixFloats(a: JSONArray) = List(6) { a.optDouble(it, -1.0).toFloat() }

    private inline fun guarded(state: VehicleState, parse: () -> VehicleState): VehicleState =
        try {
            parse()
        } catch (e: JSONException) {
            state
        }
}
