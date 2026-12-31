package com.viewer360.core

import org.json.JSONArray
import org.json.JSONObject

/** Where each camera sits in the combined 2x2 picture. */
data class GridLayout(
    /** Quadrant per camera in [CameraId] order: 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right. */
    val quadrants: List<Int> = listOf(0, 1, 2, 3),
    val mirrored: Set<CameraId> = emptySet(),
) {
    val valid get() = quadrants.sorted() == listOf(0, 1, 2, 3)

    /** Value for the uQuadrant shader uniform. */
    fun uniform(id: CameraId): FloatArray {
        val q = quadrants[id.ordinal]
        val x = (q % 2) * 0.5f
        val y = (q / 2) * 0.5f
        return if (id in mirrored) floatArrayOf(x + 0.5f, y, -0.5f, 0.5f) else floatArrayOf(x, y, 0.5f, 0.5f)
    }
}

/** Everything the calibration screens produce. */
data class CalibrationData(
    val car: CarDimensions = CarDimensions.AYLA,
    val mats: MatLayout = MatLayout(),
    val rig: CameraRig = CameraRig.nominal(car),
    /** Marked mat corners per camera, in pixels of a single 1280x720 picture. */
    val points: Map<CameraId, List<DoubleArray>> = emptyMap(),
    /** [rig] was found by other means than [points]: from the road, or from the original app's files. */
    val measured: Boolean = false,
) {
    val calibrated get() = measured || points.size == CameraId.entries.size

    fun toJson(): String {
        val o = JSONObject()
        o.put("version", 1)
        o.put("car", numbers(car.length, car.width, car.height, car.wheelbase, car.rearOverhang, car.mirrorFromFront, car.frontCameraHeight, car.rearCameraHeight, car.sideCameraHeight))
        o.put("mats", numbers(mats.size, mats.frontGap, mats.rearGap, mats.sideGap))
        val cams = JSONObject()
        for (id in CameraId.entries) {
            val c = rig[id]
            cams.put(id.name, numbers(c.position.x, c.position.y, c.position.z, c.yawDeg, c.pitchDeg, c.rollDeg, c.focal, c.k1, c.k2, c.cx, c.cy))
        }
        o.put("cameras", cams)
        val pts = JSONObject()
        for ((id, list) in points) pts.put(id.name, numbers(*list.flatMap { listOf(it[0], it[1]) }.toDoubleArray()))
        o.put("points", pts)
        o.put("measured", measured)
        return o.toString()
    }

    companion object {
        fun fromJson(text: String): CalibrationData {
            val o = JSONObject(text)
            val c = doubles(o.getJSONArray("car"), 9)
            val car = CarDimensions(c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8])
            val m = doubles(o.getJSONArray("mats"), 4)
            val cams = o.getJSONObject("cameras")
            val rig = CameraRig(
                car,
                CameraId.entries.associateWith { id ->
                    val v = doubles(cams.getJSONArray(id.name), 11)
                    FisheyeCamera(V3(v[0], v[1], v[2]), v[3], v[4], v[5], v[6], v[7], v[8], v[9], v[10])
                },
            )
            val pts = o.optJSONObject("points") ?: JSONObject()
            val points = CameraId.entries.filter { pts.has(it.name) }.associateWith { id ->
                doubles(pts.getJSONArray(id.name), 16).toList().chunked(2) { doubleArrayOf(it[0], it[1]) }
            }
            return CalibrationData(car, MatLayout(m[0], m[1], m[2], m[3]), rig, points, o.optBoolean("measured"))
        }

        private fun numbers(vararg v: Double) = JSONArray().also { a -> v.forEach { a.put(it) } }

        private fun doubles(a: JSONArray, n: Int): DoubleArray {
            require(a.length() == n) { "Expected $n numbers, got ${a.length()}" }
            return DoubleArray(n) { a.getDouble(it) }
        }
    }
}
