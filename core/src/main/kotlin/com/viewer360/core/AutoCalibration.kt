package com.viewer360.core

import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Collectors
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Where the car stands: metres on the ground, heading in radians, positive to the right. */
data class CarPose(val x: Double = 0.0, val y: Double = 0.0, val heading: Double = 0.0) {
    private val c = cos(heading)
    private val s = sin(heading)

    fun rotate(v: V3) = V3(c * v.x + s * v.y, -s * v.x + c * v.y, v.z)
    fun toWorld(p: V3) = rotate(p) + V3(x, y, 0.0)
    fun toCar(p: V3): V3 {
        val dx = p.x - x
        val dy = p.y - y
        return V3(c * dx - s * dy, s * dx + c * dy, p.z)
    }
}

/** The four corners of the car where two cameras look at the same piece of road. */
enum class Seam(val a: CameraId, val b: CameraId, val sideX: Int, val sideY: Int) {
    FRONT_LEFT(CameraId.FRONT, CameraId.LEFT, -1, 1), FRONT_RIGHT(CameraId.FRONT, CameraId.RIGHT, 1, 1),
    REAR_LEFT(CameraId.REAR, CameraId.LEFT, -1, -1), REAR_RIGHT(CameraId.REAR, CameraId.RIGHT, 1, -1)
}

data class SeamQuality(val matches: Int, /** Typical mismatch of the two pictures on the road, in metres. */ val offset: Double)

data class AutoCalibrationResult(
    val rig: CameraRig,
    val seams: Map<Seam, SeamQuality>,
    /** Road points followed while driving, per camera. */
    val tracked: Map<CameraId, Int>,
    val distance: Double,
) {
    val weakSeams get() = Seam.entries.filter { s -> seams.getValue(s).let { it.matches < MIN_SEAM_MATCHES || it.offset > MAX_OFFSET } }
    val weakCameras get() = CameraId.entries.filter { tracked.getValue(it) < MIN_TRACKED }

    /** Every camera and every seam is backed by enough consistent observations. */
    val acceptable get() = weakSeams.isEmpty() && (distance == 0.0 || weakCameras.isEmpty())

    companion object {
        const val MIN_SEAM_MATCHES = 12
        const val MIN_TRACKED = 80
        const val MAX_OFFSET = 0.03
    }
}

/** On all processor cores. (Stream.toList would need Android 14.) */
internal fun <T, R> List<T>.parallelMap(f: (T) -> R): List<R> = parallelStream().map(f).collect(Collectors.toList())

/**
 * Calibration without mats: the road itself is the pattern.
 *
 * While the car creeps forward, points on the road move through every picture in a way that depends
 * on how the camera is mounted and on its lens. That fixes each camera on its own, however far it is
 * from the nominal mounting. Afterwards the same patches of road are looked up in neighbouring
 * pictures, and all cameras are adjusted together until they agree at the four corners.
 *
 * With pictures of a standing car only the second half is possible. It needs a reasonable [start].
 */
class AutoCalibrator(private val start: CameraRig, /** From 0 to 1, called on several threads. */ private val progress: (Double) -> Unit = {}) {
    /** Position of the same road point in two pictures, in full-size pixels. */
    private class Match(val camA: Int, val frameA: Int, val ax: Double, val ay: Double, val camB: Int, val frameB: Int, val bx: Double, val by: Double)

    private val ids = CameraId.entries
    private val car = start.car

    /** Null when the car drove but the pictures show no usable road. */
    fun solve(frames: List<FrameSet>): AutoCalibrationResult? {
        require(frames.isNotEmpty())
        progress(0.0)
        val tracks = if (frames.size < 2) emptyList() else track(frames)
        val driving = frames.size >= MIN_FRAMES
        var state: State
        if (driving) {
            progress(0.05)
            val done = AtomicInteger()
            // The cameras are worked on at the same time, each trying several mountings.
            val step = { progress(0.05 + 0.35 * done.incrementAndGet() / (ids.size * MOUNTINGS.size)) }
            val perCamera = ids.indices.toList().parallelMap { c ->
                solveAlone(c, tracks.filter { it.camA == c }, frames.size, step)
            }
            if (perCamera.any { it == null }) return null
            state = State(ids.indices.map { perCamera[it]!!.cams[it] }, averagePoses(perCamera.map { it!!.poses }))
            state = optimise(state, tracks, WIDE, 3.0, 25)
            progress(0.45)
        } else {
            state = State(ids.map { start[it] }, listOf(CarPose()))
        }
        val used = if (driving) frames else frames.takeLast(1)
        val prior = if (driving) WIDE else NARROW
        var seams = emptyList<Pair<Seam, Match>>()
        var road = emptyList<Match>()
        // Search less widely as things fall into place, but per corner: one may need longer than the others.
        val stage = IntArray(Seam.entries.size)
        var settled = 0
        for (round in 0 until MAX_ROUNDS) {
            seams = matchSeams(used, state) { RADII[stage[it.ordinal]] }
            if (driving) road = matchRoad(used, state, if (round == 0) 0.12 else 0.06)
            state = optimise(state, road + seams.map { it.second }, prior, if (round == 0) 2.0 else 1.0, 25)
            progress(0.45 + 0.55 * (round + 1) / MAX_ROUNDS)
            if (stage.all { it == RADII.lastIndex } && ++settled == FINE_ROUNDS) break
            for (s in Seam.entries) {
                val found = seams.count { it.first == s && roadError(state, it.second) < 0.05 }
                val i = s.ordinal
                if (found >= AutoCalibrationResult.MIN_SEAM_MATCHES && stage[i] < RADII.lastIndex) stage[i]++
            }
        }
        progress(1.0)
        return AutoCalibrationResult(
            CameraRig(car, ids.associateWith { state.cams[it.ordinal] }),
            Seam.entries.associateWith { s ->
                val e = seams.filter { it.first == s }.map { roadError(state, it.second) }.sorted()
                // Points on kerbs and other cars disagree by design, so count those that fit.
                SeamQuality(e.count { it < 0.05 }, if (e.isEmpty()) Double.MAX_VALUE else e[e.size / 2])
            },
            ids.associateWith { id -> road.count { it.camA == id.ordinal && roadError(state, it) < 0.05 } },
            state.poses.zipWithNext { a, b -> hypot(b.x - a.x, b.y - a.y) }.sum(),
        )
    }

    // --- following points while driving ---

    private fun track(frames: List<FrameSet>): List<Match> {
        val pyramids = frames.map { f -> ids.map { Pyramid(f[it]) } }
        val jobs = ids.indices.flatMap { c -> (0 until frames.size - 1).map { c to it } }
        return jobs.parallelMap { (c, k) ->
            val img = frames[k][ids[c]]
            val cam = start[ids[c]]
            val sx = cam.imageWidth / img.width
            val sy = cam.imageHeight / img.height
            val points = PointTracker.detect(img) { x, y -> cam.unproject((x + 0.5) * sx, (y + 0.5) * sy).z < -0.25 }
            PointTracker.follow(pyramids[k][c], pyramids[k + 1][c], points)
                // The own bodywork and dirt on the lens stand still.
                .filter { it.length > 0.7 }
                .map { Match(c, k, (it.x0 + 0.5) * sx, (it.y0 + 0.5) * sy, c, k + 1, (it.x1 + 0.5) * sx, (it.y1 + 0.5) * sy) }
        }.flatten()
    }

    private fun solveAlone(c: Int, tracks: List<Match>, frames: Int, step: () -> Unit): State? {
        if (tracks.size < 30) return null
        // Judged by few iterations, the best start is then followed to the end.
        val rough = MOUNTINGS.map { (pitch, yaw) ->
            val cams = ids.map { start[it] }.toMutableList()
            cams[c] = cams[c].copy(pitchDeg = cams[c].pitchDeg + pitch, yawDeg = cams[c].yawDeg + yaw)
            val poses = List(frames) { CarPose(0.0, it * 0.15, 0.0) }
            optimise(State(cams, poses), tracks, WIDE, 12.0, 12, only = c).also { step() }
        }
        val best = rough.minBy { cost(it, tracks, WIDE, 6.0) }
        return optimise(optimise(best, tracks, WIDE, 6.0, 15, only = c), tracks, WIDE, 2.0, 20, only = c)
    }

    private fun averagePoses(all: List<List<CarPose>>): List<CarPose> = all[0].indices.map { k ->
        fun middle(v: List<Double>) = v.sorted().let { (it[1] + it[2]) / 2 }
        CarPose(middle(all.map { it[k].x }), middle(all.map { it[k].y }), middle(all.map { it[k].heading }))
    }

    // --- comparing patches of road ---

    private fun matchSeams(frames: List<FrameSet>, s: State, radius: (Seam) -> Double): List<Pair<Seam, Match>> {
        class Job(val seam: Seam, val a: Int, val b: Int, val g: V3)
        val jobs = ArrayList<Job>()
        // Neighbouring frames show almost the same; a handful spread over the drive is enough.
        val step = max(1, frames.size / 6)
        // A parked car offers only one look at each corner, so look closely.
        val fine = if (frames.size == 1) 2 else 1
        val grid = 0.4 / fine
        for (seam in Seam.entries) for (k in frames.indices step step) for (lag in LAGS) {
            // The corners are far from the side cameras. The front camera sees a patch before the side
            // camera gets close to it, the rear camera sees it afterwards.
            val other = frameAt(s.poses, k, seam.sideY * lag) ?: continue
            for (i in 0..5 * fine) for (j in 0..5 * fine) {
                val g = V3(seam.sideX * (car.halfWidth + 0.35 + i * grid), seam.sideY * (car.halfLength + j * grid - 0.35), 0.0)
                jobs += Job(seam, k, other, g)
            }
        }
        return jobs.parallelMap { j ->
            compare(frames[j.a], j.seam.a.ordinal, j.a, frames[j.b], j.seam.b.ordinal, j.b, j.g, s, radius(j.seam))?.let { j.seam to it }
        }.filterNotNull()
    }

    /** The frame in which the car stands [ahead] metres further along than in frame [k], if there is one. */
    private fun frameAt(poses: List<CarPose>, k: Int, ahead: Double): Int? {
        if (ahead == 0.0) return k
        val along = DoubleArray(poses.size)
        for (i in 1 until poses.size) along[i] = along[i - 1] + hypot(poses[i].x - poses[i - 1].x, poses[i].y - poses[i - 1].y)
        val best = poses.indices.minBy { abs(along[it] - along[k] - ahead) }
        return best.takeIf { abs(along[it] - along[k] - ahead) < 0.3 }
    }

    private fun matchRoad(frames: List<FrameSet>, s: State, radius: Double): List<Match> {
        val jobs = ArrayList<Triple<Int, Int, V3>>()
        for (c in ids.indices) for (k in 0 until frames.size - 1) for (i in -4..4) for (j in 0..5) {
            val yaw = Math.toRadians(ids[c].nominalYawDeg)
            val across = i * 0.6
            val out = 0.3 + j * 0.45 + if (c < 2) car.halfLength else car.halfWidth
            val along = if (c < 2) 0.0 else start[ids[c]].position.y
            jobs += Triple(c, k, V3(sin(yaw) * out + cos(yaw) * across, cos(yaw) * out - sin(yaw) * across + along, 0.0))
        }
        return jobs.parallelMap { (c, k, g) -> compare(frames[k], c, k, frames[k + 1], c, k + 1, g, s, radius) }.filterNotNull()
    }

    /** Looks for the patch of road around [g] (car coordinates in [frameA]) in the second picture, up to [radius] metres off. */
    private fun compare(
        setA: FrameSet, camA: Int, frameA: Int, setB: FrameSet, camB: Int, frameB: Int, g: V3, s: State, radius: Double,
    ): Match? {
        val a = s.cams[camA]
        val b = s.cams[camB]
        val imgA = setA[ids[camA]]
        val imgB = setB[ids[camB]]
        // The farther away, the coarser the pictures: use bigger pixels and patches there.
        val far = max(hypot(g.x - a.position.x, g.y - a.position.y), hypot(g.x - b.position.x, g.y - b.position.y))
        val res = (0.012 * far).coerceIn(0.015, 0.05).coerceAtLeast(radius / 14)
        val r = Math.ceil(radius / res).toInt()
        val n = PATCH
        val template = DoubleArray(n * n)
        val h = (n - 1) / 2.0
        for (v in 0 until n) for (u in 0 until n) {
            template[v * n + u] = sample(a, imgA, V3(g.x + (u - h) * res, g.y + (v - h) * res, 0.0)) ?: return null
        }
        val norm = normalise(template)
        if (norm < MIN_CONTRAST) return null
        val m = n + 2 * r
        val area = DoubleArray(m * m)
        val poseA = s.poses[frameA]
        val poseB = s.poses[frameB]
        val same = frameA == frameB
        for (v in 0 until m) for (u in 0 until m) {
            val p = V3(g.x + (u - h - r) * res, g.y + (v - h - r) * res, 0.0)
            // Not in the picture: rules out every offset that would need it.
            area[v * m + u] = sample(b, imgB, if (same) p else poseB.toCar(poseA.toWorld(p))) ?: Double.NaN
        }
        val size = 2 * r + 1
        val score = DoubleArray(size * size)
        for (dy in 0 until size) for (dx in 0 until size) {
            var sum = 0.0
            var sq = 0.0
            var dot = 0.0
            for (v in 0 until n) for (u in 0 until n) {
                val q = area[(v + dy) * m + u + dx]
                sum += q; sq += q * q; dot += q * template[v * n + u]
            }
            val dev = sq - sum * sum / (n * n)
            score[dy * size + dx] = if (dev > 1e-6) dot / sqrt(dev) else 0.0
        }
        val top = score.indices.maxBy { score[it] }
        val tx = top % size
        val ty = top / size
        if (score[top] < MIN_SCORE || tx == 0 || ty == 0 || tx == size - 1 || ty == size - 1) return null
        // Repeating patterns such as paving stones fit in several places; do not guess.
        for (i in score.indices) if (score[i] > score[top] - AMBIGUITY && hypot((i % size - tx).toDouble(), (i / size - ty).toDouble()) > 4) return null
        fun peak(l: Double, c: Double, r: Double) = (l - r) / (2 * (l - 2 * c + r))
        val ox = tx - r + peak(score[top - 1], score[top], score[top + 1])
        val oy = ty - r + peak(score[top - size], score[top], score[top + size])
        val pa = a.project(g) ?: return null
        val moved = V3(g.x + ox * res, g.y + oy * res, 0.0)
        val pb = b.project(if (same) moved else poseB.toCar(poseA.toWorld(moved))) ?: return null
        return Match(camA, frameA, pa[0], pa[1], camB, frameB, pb[0], pb[1])
    }

    private fun sample(cam: FisheyeCamera, img: GrayImage, p: V3): Double? {
        val q = cam.project(p) ?: return null
        val x = q[0] * img.width / cam.imageWidth - 0.5
        val y = q[1] * img.height / cam.imageHeight - 0.5
        return if (img.inside(x, y, 1.0)) img.at(x, y).toDouble() else null
    }

    /** Subtracts the average and scales to unit length. Returns the standard deviation before. */
    private fun normalise(v: DoubleArray): Double {
        val mean = v.average()
        var sq = 0.0
        for (i in v.indices) {
            v[i] -= mean; sq += v[i] * v[i]
        }
        val len = sqrt(sq)
        if (len > 0) for (i in v.indices) v[i] /= len
        return len / sqrt(v.size.toDouble())
    }

    // --- adjustment of all cameras and car positions ---

    private class State(val cams: List<FisheyeCamera>, val poses: List<CarPose>)

    /** Position of a pixel on the road, in car coordinates. */
    private fun onRoad(cam: FisheyeCamera, x: Double, y: Double): V3? {
        val d = cam.unproject(x, y)
        return if (d.z > -0.05) null else cam.position + d * (-cam.position.z / d.z)
    }

    /** How far apart the two observations are on the road, in metres. */
    private fun roadError(s: State, m: Match): Double {
        val a = onRoad(s.cams[m.camA], m.ax, m.ay) ?: return Double.MAX_VALUE
        val b = onRoad(s.cams[m.camB], m.bx, m.by) ?: return Double.MAX_VALUE
        val d = s.poses[m.frameA].toWorld(a) - s.poses[m.frameB].toWorld(b)
        return hypot(d.x, d.y)
    }

    private fun residual(camA: FisheyeCamera, poseA: CarPose, camB: FisheyeCamera, poseB: CarPose, m: Match, out: DoubleArray): Boolean {
        val g = onRoad(camA, m.ax, m.ay) ?: return false
        val q = camB.project(if (m.frameA == m.frameB) g else poseB.toCar(poseA.toWorld(g))) ?: return false
        out[0] = q[0] - m.bx
        out[1] = q[1] - m.by
        return true
    }

    private fun robust(sq: Double, scale: Double) = scale * scale * ln(1 + sq / (scale * scale))

    private fun toVector(c: FisheyeCamera) = doubleArrayOf(
        c.position.x, c.position.y, c.position.z, c.yawDeg, c.pitchDeg, c.rollDeg, c.focal, c.k1, c.cx, c.cy,
    )

    private fun fromVector(p: DoubleArray, base: FisheyeCamera) = base.copy(
        position = V3(p[0], p[1], p[2]), yawDeg = p[3], pitchDeg = p[4], rollDeg = p[5], focal = p[6], k1 = p[7], cx = p[8], cy = p[9],
    )

    /** A car at walking pace does not slide: the rear axle moves along the direction the car points in. */
    private fun slide(a: CarPose, b: CarPose): Double {
        val axle = V3(0.0, car.rearAxleY, 0.0)
        val d = b.toWorld(axle) - a.toWorld(axle)
        val h = (a.heading + b.heading) / 2
        return (d.x * cos(h) - d.y * sin(h)) / SLIDE_SIGMA
    }

    private fun cost(s: State, matches: List<Match>, sigma: DoubleArray, scale: Double, only: Int = -1): Double {
        val r = DoubleArray(2)
        var sum = 0.0
        for (m in matches) {
            sum += if (residual(s.cams[m.camA], s.poses[m.frameA], s.cams[m.camB], s.poses[m.frameB], m, r)) {
                robust((r[0] * r[0] + r[1] * r[1]) / NOISE, scale)
            } else {
                robust(1e6, scale)
            }
        }
        for (c in s.cams.indices) if (only < 0 || only == c) {
            val v = toVector(s.cams[c])
            val p = toVector(start[ids[c]])
            for (i in v.indices) sum += ((v[i] - p[i]) / sigma[i]).let { it * it }
        }
        for (k in 1 until s.poses.size) sum += slide(s.poses[k - 1], s.poses[k]).let { it * it }
        return sum
    }

    /** Levenberg-Marquardt over the cameras (or [only] one) and all car positions after the first. */
    private fun optimise(from: State, matches: List<Match>, sigma: DoubleArray, scale: Double, iterations: Int, only: Int = -1): State {
        var s = from
        val slot = IntArray(4) { if (only < 0) it * CAM else if (it == only) 0 else -1 }
        val poseBase = if (only < 0) 4 * CAM else CAM
        val n = poseBase + 3 * (s.poses.size - 1)
        fun poseSlot(k: Int) = if (k == 0) -1 else poseBase + 3 * (k - 1)
        var current = cost(s, matches, sigma, scale, only)
        var lambda = 1e-3
        val r0 = DoubleArray(2)
        val r1 = DoubleArray(2)
        for (iteration in 0 until iterations) {
            val h = Array(n) { DoubleArray(n) }
            val g = DoubleArray(n)
            val moved = s.cams.map { c -> toVector(c).let { v -> Array(CAM) { i -> fromVector(v.copyOf().also { it[i] += STEP[i] }, c) } } }
            val movedPose = s.poses.map { p -> arrayOf(p.copy(x = p.x + 1e-5), p.copy(y = p.y + 1e-5), p.copy(heading = p.heading + 1e-6)) }
            val index = IntArray(2 * CAM + 6)
            val jx = DoubleArray(index.size)
            val jy = DoubleArray(index.size)
            for (m in matches) {
                val ca = s.cams[m.camA]
                val cb = s.cams[m.camB]
                val pa = s.poses[m.frameA]
                val pb = s.poses[m.frameB]
                if (!residual(ca, pa, cb, pb, m, r0)) continue
                val w = 1 / (1 + (r0[0] * r0[0] + r0[1] * r0[1]) / NOISE / (scale * scale)) / NOISE
                var used = 0
                fun column(at: Int, step: Double, valid: Boolean) {
                    index[used] = at
                    jx[used] = if (valid) (r1[0] - r0[0]) / step else 0.0
                    jy[used] = if (valid) (r1[1] - r0[1]) / step else 0.0
                    used++
                }
                val same = m.camA == m.camB
                for (i in 0 until CAM) {
                    column(slot[m.camA] + i, STEP[i], residual(moved[m.camA][i], pa, if (same) moved[m.camA][i] else cb, pb, m, r1))
                    if (!same) column(slot[m.camB] + i, STEP[i], residual(ca, pa, moved[m.camB][i], pb, m, r1))
                }
                if (m.frameA != m.frameB) for (i in 0..2) {
                    val step = if (i == 2) 1e-6 else 1e-5
                    if (m.frameA > 0) column(poseSlot(m.frameA) + i, step, residual(ca, movedPose[m.frameA][i], cb, pb, m, r1))
                    if (m.frameB > 0) column(poseSlot(m.frameB) + i, step, residual(ca, pa, cb, movedPose[m.frameB][i], m, r1))
                }
                for (i in 0 until used) {
                    g[index[i]] += w * (jx[i] * r0[0] + jy[i] * r0[1])
                    for (j in 0 until used) h[index[i]][index[j]] += w * (jx[i] * jx[j] + jy[i] * jy[j])
                }
            }
            for (c in 0..3) if (slot[c] >= 0) {
                val v = toVector(s.cams[c])
                val p = toVector(start[ids[c]])
                for (i in 0 until CAM) {
                    h[slot[c] + i][slot[c] + i] += 1 / (sigma[i] * sigma[i])
                    g[slot[c] + i] += (v[i] - p[i]) / (sigma[i] * sigma[i])
                }
            }
            for (k in 1 until s.poses.size) {
                val e = slide(s.poses[k - 1], s.poses[k])
                val at = IntArray(6)
                val j = DoubleArray(6)
                for (i in 0..2) {
                    val step = if (i == 2) 1e-6 else 1e-5
                    at[i] = poseSlot(k - 1) + i
                    j[i] = if (k == 1) 0.0 else (slide(movedPose[k - 1][i], s.poses[k]) - e) / step
                    at[3 + i] = poseSlot(k) + i
                    j[3 + i] = (slide(s.poses[k - 1], movedPose[k][i]) - e) / step
                }
                val first = if (k == 1) 3 else 0
                for (a in first..5) {
                    g[at[a]] += j[a] * e
                    for (b in first..5) h[at[a]][at[b]] += j[a] * j[b]
                }
            }
            var better = false
            for (attempt in 0 until 8) {
                val m = Array(n) { a -> h[a].copyOf().also { it[a] += lambda * h[a][a] + 1e-9 } }
                val dx = solveLinear(m, DoubleArray(n) { -g[it] })
                val next = State(
                    s.cams.mapIndexed { c, cam -> if (slot[c] < 0) cam else fromVector(toVector(cam).also { v -> for (i in 0 until CAM) v[i] += dx[slot[c] + i] }, cam) },
                    s.poses.mapIndexed { k, p -> if (k == 0) p else poseSlot(k).let { CarPose(p.x + dx[it], p.y + dx[it + 1], p.heading + dx[it + 2]) } },
                )
                val c = if (next.cams.all { it.focal > 100 && it.position.z > 0.1 }) cost(next, matches, sigma, scale, only) else Double.MAX_VALUE
                if (c < current) {
                    better = current - c > 1e-6 * current
                    s = next
                    current = c
                    lambda = max(lambda / 6, 1e-9)
                    break
                }
                lambda *= 8
            }
            if (!better) break
        }
        return s
    }

    companion object {
        /** Fewer than this are treated as a standing car. */
        const val MIN_FRAMES = 6
        private const val MAX_ROUNDS = 9

        /** Rounds at the closest look; with only one, a corner could stay almost 4 cm apart. */
        private const val FINE_ROUNDS = 4

        /** Deviations from the assumed pitch and yaw to start from, in degrees. */
        private val MOUNTINGS = listOf(0.0, -14.0, 14.0).flatMap { p -> listOf(0.0, -10.0, 10.0).map { p to it } }
        private val RADII = doubleArrayOf(0.50, 0.15, 0.06)

        /** Position x y z, yaw, pitch, roll, focal length, k1, centre x y. */
        private const val CAM = 10
        private val STEP = doubleArrayOf(1e-5, 1e-5, 1e-5, 1e-4, 1e-4, 1e-4, 1e-3, 1e-6, 1e-3, 1e-3)

        /** How far a camera may be from the assumed mounting: unknown installation, and one that was calibrated before. */
        private val WIDE = doubleArrayOf(0.06, 0.06, 0.06, 25.0, 25.0, 15.0, 60.0, 0.02, 15.0, 15.0)
        private val NARROW = doubleArrayOf(0.03, 0.03, 0.03, 4.0, 4.0, 3.0, 4.0, 0.003, 4.0, 4.0)

        /** Variance of a matched position, in square pixels of the full picture. */
        private const val NOISE = 0.5
        private val LAGS = doubleArrayOf(0.0, 0.8, 1.6, 2.4)
        private const val SLIDE_SIGMA = 0.004
        private const val PATCH = 21
        private const val MIN_CONTRAST = 2.5
        private const val MIN_SCORE = 0.80
        private const val AMBIGUITY = 0.06
    }
}
