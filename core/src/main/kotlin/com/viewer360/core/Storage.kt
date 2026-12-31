package com.viewer360.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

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

    /**
     * The same installation on a car whose measurements turn out to be [real]. Marked mats are solved anew.
     * What was found from the road has no such reference, but the length of the car gives its scale: enlarging
     * or shrinking everything alike keeps the pictures joined exactly as they were.
     */
    fun fittedTo(real: CarDimensions): CalibrationData {
        if (real == car) return this
        // The original app's cloth has a fixed width, so its mats stay where they are when the car gets narrower.
        val laid = if (measured && points.isNotEmpty()) mats.copy(sideGap = mats.sideGap + car.halfWidth - real.halfWidth) else mats
        if (!calibrated) return copy(car = real, mats = laid, rig = CameraRig.nominal(real))
        if (points.size == CameraId.entries.size) {
            fun total(solved: Map<CameraId, CalibrationResult>) = solved.values.sumOf { it.rmsPixels }
            val before = CameraId.entries.sumOf { Calibrator.deviation(rig[it], mats.pointsFor(it, car), points.getValue(it)) }
            val nominal = CameraRig.nominal(real)
            fun solve(sigma: DoubleArray) = CameraId.entries.associateWith {
                Calibrator.solve(rig[it].copy(position = nominal[it].position), laid.pointsFor(it, real), points.getValue(it), sigma)
            }
            val sameLens = solve(Calibrator.LENS_KNOWN)
            val free = solve(Calibrator.SIGMA)
            val best = if (total(free) < total(sameLens) / 2) free else sameLens
            // Otherwise the mats were not laid around a car of this size, and the old solution is the better one.
            if (total(best) <= maxOf(before * 1.5, 1.5 * CameraId.entries.size)) {
                return copy(car = real, mats = laid, rig = CameraRig(real, best.mapValues { it.value.camera }))
            }
        }
        val front = rig[CameraId.FRONT].position.y
        val rear = rig[CameraId.REAR].position.y
        val scale = if (abs(real.length - car.length) < 0.01) 1.0 else (real.length / (front - rear)).takeIf { it in 0.4..2.5 } ?: 1.0
        val middle = if (scale == 1.0) 0.0 else (front + rear) / 2
        return copy(
            car = real, measured = true, points = emptyMap(),
            rig = CameraRig(real, rig.cameras.mapValues { (_, c) -> c.copy(position = (c.position - V3(0.0, middle, 0.0)) * scale) }),
        )
    }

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
