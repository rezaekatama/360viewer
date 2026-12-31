package com.viewer360.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** Order matches the vendor app's port numbering (front 0, rear 1, left 2, right 3). */
enum class CameraId(val nominalYawDeg: Double) {
    FRONT(0.0), REAR(180.0), LEFT(-90.0), RIGHT(90.0)
}

data class CarDimensions(
    val length: Double = 4.86,
    val width: Double = 1.90,
    val height: Double = 1.60,
    val wheelbase: Double = 2.90,
    /** Rear axle to rear bumper. */
    val rearOverhang: Double = 1.05,
    /** Front bumper to the cameras under the door mirrors. */
    val mirrorFromFront: Double = 1.75,
    val frontCameraHeight: Double = 0.65,
    val rearCameraHeight: Double = 0.85,
    val sideCameraHeight: Double = 1.05,
) {
    val halfLength get() = length / 2
    val halfWidth get() = width / 2
    val rearAxleY get() = -halfLength + rearOverhang
    val frontAxleY get() = rearAxleY + wheelbase

    /** The body of [other] with the camera heights of this one, unless those were never entered either. */
    fun withBodyOf(other: CarDimensions) = if (this == CarDimensions()) other else
        other.copy(frontCameraHeight = frontCameraHeight, rearCameraHeight = rearCameraHeight, sideCameraHeight = sideCameraHeight)

    companion object {
        /** Daihatsu Ayla 1.2 R, 2017: what the app starts from until other measurements are entered or imported. */
        val AYLA = CarDimensions(
            length = 3.66, width = 1.60, height = 1.52, wheelbase = 2.45, rearOverhang = 0.46, mirrorFromFront = 1.27,
            frontCameraHeight = 0.60, rearCameraHeight = 0.95, sideCameraHeight = 0.95,
        )
    }
}

/**
 * Equidistant fisheye with two odd distortion terms: r = f (t + k1 t^3 + k2 t^5), t being the
 * angle from the optical axis. Pixel units refer to a [imageWidth] x [imageHeight] picture.
 */
data class FisheyeCamera(
    val position: V3,
    /** 0 looks forward, 90 looks right. */
    val yawDeg: Double,
    /** Positive looks down. */
    val pitchDeg: Double,
    val rollDeg: Double = 0.0,
    val focal: Double = DEFAULT_FOCAL,
    val k1: Double = 0.0,
    val k2: Double = 0.0,
    val cx: Double = 640.0,
    val cy: Double = 360.0,
    val imageWidth: Double = 1280.0,
    val imageHeight: Double = 720.0,
) {
    private val forward: V3
    private val right: V3
    private val down: V3

    init {
        val yaw = Math.toRadians(yawDeg)
        val pitch = Math.toRadians(pitchDeg)
        val roll = Math.toRadians(rollDeg)
        forward = V3(sin(yaw) * cos(pitch), cos(yaw) * cos(pitch), -sin(pitch))
        val r0 = V3(cos(yaw), -sin(yaw), 0.0)
        val d0 = forward.cross(r0)
        right = r0 * cos(roll) + d0 * sin(roll)
        down = d0 * cos(roll) - r0 * sin(roll)
    }

    /** Pixel position of a direction, or null when it is too far behind the lens to be meaningful. */
    fun projectDirection(d: V3): DoubleArray? {
        val x = d.dot(right)
        val y = d.dot(down)
        val z = d.dot(forward)
        val h = hypot(x, y)
        val t = atan2(h, z)
        if (t > MAX_ANGLE) return null
        if (h < 1e-9) return doubleArrayOf(cx, cy)
        val t2 = t * t
        val r = focal * t * (1 + t2 * (k1 + t2 * k2))
        return doubleArrayOf(cx + r * x / h, cy + r * y / h)
    }

    fun project(p: V3): DoubleArray? = projectDirection(p - position)

    /** Viewing direction of a pixel (inverse of [projectDirection]). */
    fun unproject(px: Double, py: Double): V3 {
        val dx = px - cx
        val dy = py - cy
        val r = hypot(dx, dy)
        if (r < 1e-9) return forward
        val t = angleAt(r)
        val s = sin(t) / r
        return right * (dx * s) + down * (dy * s) + forward * cos(t)
    }

    /** Angle from the optical axis of a pixel [r] pixels off the centre. */
    fun angleAt(r: Double): Double {
        val rn = r / focal
        var t = rn
        repeat(8) {
            val t2 = t * t
            val g = t * (1 + t2 * (k1 + t2 * k2)) - rn
            val dg = 1 + t2 * (3 * k1 + 5 * t2 * k2)
            t -= g / dg
        }
        return t
    }

    /** 1 well inside the picture, fading to 0 at its border. */
    fun coverage(px: Double, py: Double): Double {
        val m = minOf(px, imageWidth - px, (py), imageHeight - py)
        return smoothstep(m / (imageHeight * EDGE_FADE))
    }

    companion object {
        /** About 198 degrees across a 1280 px wide picture, typical for these kits. */
        const val DEFAULT_FOCAL = 370.0
        private const val MAX_ANGLE = 1.95
        private const val EDGE_FADE = 0.03
    }
}

/** The four calibrated cameras plus the car they are mounted on. */
data class CameraRig(val car: CarDimensions, val cameras: Map<CameraId, FisheyeCamera>) {
    operator fun get(id: CameraId): FisheyeCamera = cameras.getValue(id)

    companion object {
        /** Where the cameras of a typical installation sit, before any calibration. */
        fun nominal(car: CarDimensions = CarDimensions.AYLA, focal: Double = FisheyeCamera.DEFAULT_FOCAL): CameraRig {
            val sideX = car.halfWidth + 0.08
            val sideY = car.halfLength - car.mirrorFromFront
            return CameraRig(
                car,
                mapOf(
                    CameraId.FRONT to FisheyeCamera(V3(0.0, car.halfLength, car.frontCameraHeight), 0.0, 28.0, focal = focal),
                    CameraId.REAR to FisheyeCamera(V3(0.0, -car.halfLength, car.rearCameraHeight), 180.0, 32.0, focal = focal),
                    CameraId.LEFT to FisheyeCamera(V3(-sideX, sideY, car.sideCameraHeight), -90.0, 45.0, focal = focal),
                    CameraId.RIGHT to FisheyeCamera(V3(sideX, sideY, car.sideCameraHeight), 90.0, 45.0, focal = focal),
                ),
            )
        }
    }
}
