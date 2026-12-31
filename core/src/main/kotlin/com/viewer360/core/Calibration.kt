package com.viewer360.core

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Four square mats, one off each corner of the car, so that every mat is seen by two
 * neighbouring cameras. Same arrangement as the "black block" cloth sold with these kits.
 */
data class MatLayout(
    val size: Double = 1.0,
    /** Front bumper to the near edge of the front mats. */
    val frontGap: Double = 0.30,
    /** Rear bumper to the near edge of the rear mats. */
    val rearGap: Double = 0.30,
    /** Side of the car to the inner edge of every mat. */
    val sideGap: Double = 0.30,
) {
    /** Lower-left (min x, min y) corner of each mat: front-left, front-right, rear-left, rear-right. */
    fun origins(car: CarDimensions): List<V3> {
        val left = -car.halfWidth - sideGap - size
        val right = car.halfWidth + sideGap
        val front = car.halfLength + frontGap
        val rear = -car.halfLength - rearGap - size
        return listOf(V3(left, front, 0.0), V3(right, front, 0.0), V3(left, rear, 0.0), V3(right, rear, 0.0))
    }

    /**
     * The eight mat corners [camera] sees. Points 1-4 belong to the mat on the left of its picture,
     * 5-8 to the one on the right; each starts at the far left corner and runs clockwise.
     */
    fun pointsFor(camera: CameraId, car: CarDimensions): List<V3> {
        val (fl, fr, rl, rr) = origins(car)
        val mats = when (camera) {
            CameraId.FRONT -> listOf(fl, fr)
            CameraId.REAR -> listOf(rr, rl)
            CameraId.LEFT -> listOf(rl, fl)
            CameraId.RIGHT -> listOf(fr, rr)
        }
        val yaw = Math.toRadians(camera.nominalYawDeg)
        val ahead = V3(sin(yaw), cos(yaw), 0.0)
        val right = V3(cos(yaw), -sin(yaw), 0.0)
        val h = size / 2
        return mats.flatMap { o ->
            val c = o + V3(h, h, 0.0)
            listOf(
                c + ahead * h - right * h,
                c + ahead * h + right * h,
                c - ahead * h + right * h,
                c - ahead * h - right * h,
            )
        }
    }
}

data class CalibrationResult(val camera: FisheyeCamera, val rmsPixels: Double) {
    /** Above this the stitching seams become visible, usually because a point is on the wrong corner. */
    val acceptable get() = rmsPixels <= 6.0
}

/**
 * Finds pose and lens parameters of one camera from the eight mat corners, by damped least squares.
 *
 * Eight coplanar points do not pin down ten unknowns on their own, so each unknown is also pulled
 * gently toward the measured mounting position / nominal lens with the standard deviations given to [solve].
 */
object Calibrator {
    /** Position (m), yaw, pitch, roll (degrees), focal length (px), k1, centre (px). */
    internal val SIGMA = doubleArrayOf(0.12, 0.12, 0.12, 25.0, 25.0, 15.0, 60.0, 0.02, 15.0, 15.0)

    /** For a lens described by its manufacturer: only the mounting is unknown. */
    internal val LENS_KNOWN = doubleArrayOf(0.3, 0.3, 0.3, 30.0, 30.0, 20.0, 1.0, 1e-4, 0.5, 0.5)
    private val STEP = doubleArrayOf(1e-5, 1e-5, 1e-5, 1e-4, 1e-4, 1e-4, 1e-3, 1e-6, 1e-3, 1e-3)
    private const val PIXEL_SIGMA = 1.5
    private const val UNSEEN_PENALTY = 2000.0

    /** Root mean square distance in pixels between [pixels] and where [camera] sees [world]. */
    internal fun deviation(camera: FisheyeCamera, world: List<V3>, pixels: List<DoubleArray>) = sqrt(
        world.indices.sumOf { i ->
            val seen = camera.project(world[i]) ?: return Double.MAX_VALUE / 8
            (seen[0] - pixels[i][0]).pow(2) + (seen[1] - pixels[i][1]).pow(2)
        } / world.size,
    )

    fun solve(nominal: FisheyeCamera, world: List<V3>, pixels: List<DoubleArray>, sigma: DoubleArray = SIGMA): CalibrationResult {
        require(world.size == pixels.size && world.size >= 4) { "Need matching world and pixel points" }
        // A strongly tilted installation can start in the wrong valley; try several pitches.
        return listOf(0.0, -15.0, 15.0, 30.0)
            .map { refine(nominal, nominal.copy(pitchDeg = nominal.pitchDeg + it), world, pixels, sigma) }
            .minBy { it.rmsPixels }
    }

    private fun toVector(c: FisheyeCamera) = doubleArrayOf(
        c.position.x, c.position.y, c.position.z, c.yawDeg, c.pitchDeg, c.rollDeg, c.focal, c.k1, c.cx, c.cy,
    )

    private fun fromVector(p: DoubleArray, base: FisheyeCamera) = base.copy(
        position = V3(p[0], p[1], p[2]), yawDeg = p[3], pitchDeg = p[4], rollDeg = p[5],
        focal = p[6], k1 = p[7], cx = p[8], cy = p[9],
    )

    private fun residuals(p: DoubleArray, prior: DoubleArray, base: FisheyeCamera, world: List<V3>, px: List<DoubleArray>, sigma: DoubleArray): DoubleArray {
        val cam = fromVector(p, base)
        val r = DoubleArray(world.size * 2 + p.size)
        for (i in world.indices) {
            val q = cam.project(world[i])
            r[2 * i] = if (q == null) UNSEEN_PENALTY else (q[0] - px[i][0]) / PIXEL_SIGMA
            r[2 * i + 1] = if (q == null) UNSEEN_PENALTY else (q[1] - px[i][1]) / PIXEL_SIGMA
        }
        for (j in p.indices) r[world.size * 2 + j] = (p[j] - prior[j]) / sigma[j]
        return r
    }

    private fun refine(nominal: FisheyeCamera, start: FisheyeCamera, world: List<V3>, px: List<DoubleArray>, sigma: DoubleArray): CalibrationResult {
        val prior = toVector(nominal)
        var p = toVector(start)
        val n = p.size
        var r = residuals(p, prior, nominal, world, px, sigma)
        var cost = r.sumOf { it * it }
        var lambda = 1e-2
        for (iteration in 0 until 80) {
            val jac = Array(n) { j ->
                val q = p.copyOf().also { it[j] += STEP[j] }
                val rq = residuals(q, prior, nominal, world, px, sigma)
                DoubleArray(r.size) { (rq[it] - r[it]) / STEP[j] }
            }
            val g = DoubleArray(n) { a -> r.indices.sumOf { jac[a][it] * r[it] } }
            val h = Array(n) { a -> DoubleArray(n) { b -> r.indices.sumOf { jac[a][it] * jac[b][it] } } }
            var improved = false
            for (attempt in 0 until 10) {
                val m = Array(n) { a -> h[a].copyOf().also { it[a] += lambda * h[a][a] } }
                val dx = solveLinear(m, DoubleArray(n) { -g[it] })
                val q = DoubleArray(n) { p[it] + dx[it] }
                val rq = residuals(q, prior, nominal, world, px, sigma)
                val c = rq.sumOf { it * it }
                if (c < cost) {
                    improved = cost - c > 1e-9 * cost
                    p = q; r = rq; cost = c
                    lambda = maxOf(lambda / 5, 1e-9)
                    break
                }
                lambda *= 6
            }
            if (!improved) break
        }
        val cam = fromVector(p, nominal)
        val sq = world.indices.sumOf { i ->
            val q = cam.project(world[i]) ?: return CalibrationResult(cam, Double.MAX_VALUE)
            val dx = q[0] - px[i][0]
            val dy = q[1] - px[i][1]
            dx * dx + dy * dy
        }
        return CalibrationResult(cam, sqrt(sq / world.size))
    }
}

/** Gaussian elimination with partial pivoting; modifies its arguments. */
internal fun solveLinear(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
    val n = b.size
    for (c in 0 until n) {
        val piv = (c until n).maxBy { abs(a[it][c]) }
        val rowTmp = a[c]; a[c] = a[piv]; a[piv] = rowTmp
        val bTmp = b[c]; b[c] = b[piv]; b[piv] = bTmp
        for (i in c + 1 until n) {
            val f = a[i][c] / a[c][c]
            if (f == 0.0) continue
            for (j in c until n) a[i][j] -= f * a[c][j]
            b[i] -= f * b[c]
        }
    }
    for (i in n - 1 downTo 0) {
        for (j in i + 1 until n) b[i] -= a[i][j] * b[j]
        b[i] /= a[i][i]
    }
    return b
}
