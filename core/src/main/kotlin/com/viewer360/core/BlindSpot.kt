package com.viewer360.core

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

enum class BlindSpotAlert {
    /** Nothing noticed. That does not mean that nothing is there. */
    NONE,

    /** A vehicle keeps up with the car, somewhat behind it. */
    PRESENT,

    /** A vehicle is right beside the car or closing in on it. */
    DANGER,
}

class BlindSpotReport(
    val alert: BlindSpotAlert,
    /** False when the picture is too dark or too flat to notice anything. */
    val seeing: Boolean = true,
)

/** The part of the road beside and behind the car that the door mirror does not show, in metres. */
class BlindSpotZone(private val car: CarDimensions, side: CameraId) {
    val sign = if (side == CameraId.LEFT) -1.0 else 1.0

    /** From just behind the mirror to some way behind the rear bumper. */
    val front = car.halfLength - car.mirrorFromFront - 0.2
    val back = -car.halfLength - BEHIND

    /** Distance from the side of the car. */
    fun beside(p: V3) = sign * p.x - car.halfWidth

    /** Distance behind the rear bumper, negative next to the car. */
    fun behind(p: V3) = -car.halfLength - p.y

    fun at(beside: Double, y: Double, z: Double = 0.0) = V3(sign * (car.halfWidth + beside), y, z)

    companion object {
        const val NEAR = 0.4
        const val FAR = 3.0
        const val BEHIND = 4.0
    }
}

/**
 * Notices vehicles beside the car in the pictures of one side camera.
 *
 * Everything that stands still moves backwards past a driving car. What keeps its place beside the car, or comes
 * forward, therefore has to be driving, too. For this every point is taken to lie on the road: a point above it is
 * really nearer and slower than calculated, by the same factor, so the direction of its movement is always right.
 *
 * How the car itself moves is seen by the road in front of it. Above roughly 15 km/h that is a blur, which is as good
 * an answer. Not thread safe.
 */
class BlindSpotDetector(private val rig: CameraRig, private val side: CameraId) {
    private class Seen(val timeMs: Long, val side: GrayImage, val sidePyramid: Pyramid, val front: GrayImage, val frontPyramid: Pyramid)

    /** A point on the road with its movement in metres per second, both as seen from the car. */
    internal class Motion(val at: V3, val vx: Double, val vy: Double, val track: Track)

    private sealed interface Own {
        object Standing : Own

        /** Too fast to follow the road. */
        object Fast : Own

        /** Forward speed and turning rate, positive to the left. */
        class Driving(val speed: Double, val turning: Double) : Own
    }

    private val zone = BlindSpotZone(rig.car, side)
    private var last: Seen? = null
    private val recent = ArrayDeque<BlindSpotAlert>()
    private var shown = BlindSpotAlert.NONE
    private var noticedAt = 0L
    private var driving: Pair<Long, Own>? = null

    private val sideMask = Mask(rig[side]) { p ->
        zone.beside(p) in BlindSpotZone.NEAR..SEEN_BESIDE && p.y > -rig.car.halfLength - SEEN_BEHIND && p.y < zone.front
    }
    private val roadMask = Mask(rig[CameraId.FRONT]) { p -> abs(p.x) < 2.2 && p.y - rig.car.halfLength in 0.3..2.6 }

    /** Needs the pictures of the side camera and of the front camera. */
    fun add(set: FrameSet, timeMs: Long): BlindSpotReport {
        val a = last
        val b = Seen(timeMs, set[side], Pyramid(set[side]), set[CameraId.FRONT], Pyramid(set[CameraId.FRONT]))
        last = b
        if (!sideMask.contrasted(b.side)) {
            recent.clear()
            shown = BlindSpotAlert.NONE
            return BlindSpotReport(shown, seeing = false)
        }
        val dt = if (a == null) 0.0 else (b.timeMs - a.timeMs) / 1000.0
        if (a == null || dt <= 0.0) return BlindSpotReport(shown)
        // After a pause there is nothing to compare with.
        if (dt > LONGEST_GAP) {
            recent.clear()
        } else {
            recent += judge(a, b, dt)
            while (recent.size > MEMORY) recent.removeFirst()
            val noticed = recent.filter { it != BlindSpotAlert.NONE }
            if (noticed.size >= CONFIRMED) {
                noticedAt = b.timeMs
                shown = if (noticed.count { it == BlindSpotAlert.DANGER } * 2 >= noticed.size) BlindSpotAlert.DANGER else BlindSpotAlert.PRESENT
            }
        }
        // Holds on a little: vehicles do not vanish, but following them fails now and then.
        if (b.timeMs - noticedAt > HOLD_MS) shown = BlindSpotAlert.NONE
        return BlindSpotReport(shown)
    }

    private fun judge(a: Seen, b: Seen, dt: Double): BlindSpotAlert {
        // The road is lost now and then, but no car changes its speed in half a second.
        val own = ownMotion(a, b, dt).let { now ->
            if (now is Own.Driving) driving = b.timeMs to now
            driving?.takeIf { now == Own.Fast && b.timeMs - it.first < REMEMBER_MS }?.second ?: now
        }
        val points = thin(PointTracker.detect(a.side, SIDE_CELL, sideMask.of(a.side)), MAX_SIDE)
        val moves = motions(rig[side], a.side, PointTracker.follow(a.sidePyramid, b.sidePyramid, points), dt)
        val (driving, still) = moves.partition { keepsUp(it, own) }
        val solid = driving.filter { d ->
            val r = CLOSE_BY * hypot(d.at.x - rig[side].position.x, d.at.y - rig[side].position.y)
            fun around(all: List<Motion>) = all.count { hypot(it.at.x - d.at.x, it.at.y - d.at.y) < r }
            around(still) <= around(driving) / 2 &&
                // Lane markings and kerbs look the same all along, so they seem to keep up.
                PointTracker.distinctness(a.side, d.track.x0, d.track.y0) > STRAIGHT &&
                PointTracker.change(a.side, b.side, d.track) < SIMILAR
        }
        // Shade of the own car keeps up as well, but the road passing below it shows through. So does the road behind the
        // edge of a vehicle, only that there are many more points on one.
        val evidence = solid.sumOf {
            if (hypot(it.vx, it.vy) < SLOWEST && PointTracker.change(a.side, b.side, it.track) > UNCHANGED) 0.5 else 1.0
        }
        if (evidence < ENOUGH) return BlindSpotAlert.NONE
        // The lowest points are the nearest and the only ones whose place is right.
        val beside = solid.map { zone.beside(it.at) }.sorted()[solid.size / 5]
        val behind = solid.map { zone.behind(it.at) }.sorted()[solid.size / 5]
        val closing = solid.map { it.vy }.sorted()[solid.size / 2]
        return when {
            beside > BlindSpotZone.FAR || behind > BlindSpotZone.BEHIND + maxOf(0.0, closing) * AHEAD_S -> BlindSpotAlert.NONE
            behind < BESIDE || closing > CLOSING -> BlindSpotAlert.DANGER
            else -> BlindSpotAlert.PRESENT
        }
    }

    /** Whether something at this place moves like a vehicle rather than like the surroundings. */
    private fun keepsUp(m: Motion, own: Own): Boolean = when (own) {
        Own.Standing -> m.vy > CLOSING
        Own.Fast -> m.vy > -SLOWEST
        is Own.Driving -> {
            // How the road would move here. Things above it move even faster.
            val x = own.turning * (m.at.y - rig.car.rearAxleY)
            val y = -own.speed - own.turning * m.at.x
            (m.vx * x + m.vy * y) / (x * x + y * y) < 0.4 && m.vy > -SLOWEST
        }
    }

    private fun ownMotion(a: Seen, b: Seen, dt: Double): Own {
        val points = thin(PointTracker.detect(a.front, ROAD_CELL, roadMask.of(a.front)), MAX_ROAD)
        if (points.size < MIN_ROAD) return Own.Fast
        val m = motions(rig[CameraId.FRONT], a.front, PointTracker.follow(a.frontPyramid, b.frontPyramid, points), dt)
        if (m.count { hypot(it.vx, it.vy) < 0.25 } >= points.size * 0.6) return Own.Standing
        // Without side slip one point is enough to tell speed and turning rate.
        val ry = rig.car.rearAxleY
        var best = emptyList<Motion>()
        for (p in m) {
            val turning = p.vx / (p.at.y - ry)
            val speed = -p.vy - turning * p.at.x
            if (speed < 0.3 || abs(turning) > 1.2) continue
            val near = m.filter { hypot(it.vx - turning * (it.at.y - ry), it.vy + speed + turning * it.at.x) < 0.25 + 0.12 * speed }
            if (near.size > best.size) best = near
        }
        if (best.size < maxOf(MIN_ROAD, points.size / 4)) return Own.Fast
        val turning = best.map { it.vx / (it.at.y - ry) }.sorted()[best.size / 2]
        return Own.Driving(best.map { -it.vy - turning * it.at.x }.sorted()[best.size / 2], turning)
    }

    private fun motions(cam: FisheyeCamera, image: GrayImage, tracks: List<Track>, dt: Double) = tracks.mapNotNull { t ->
        val p = ground(cam, image, t.x0, t.y0) ?: return@mapNotNull null
        val q = ground(cam, image, t.x1, t.y1) ?: return@mapNotNull null
        Motion(p, (q.x - p.x) / dt, (q.y - p.y) / dt, t)
    }

    private fun thin(points: List<DoubleArray>, most: Int) =
        if (points.size <= most) points else List(most) { points[it * points.size / most] }

    /** Which parts of a picture show the wanted piece of road. */
    private class Mask(private val cam: FisheyeCamera, private val wanted: (V3) -> Boolean) {
        private var width = 0
        private var cells = BooleanArray(0)

        fun of(image: GrayImage): (Double, Double) -> Boolean {
            prepare(image)
            val w = (image.width + STEP - 1) / STEP
            return { x, y -> cells[y.toInt() / STEP * w + x.toInt() / STEP] }
        }

        private fun prepare(image: GrayImage) {
            if (image.width == width) return
            width = image.width
            val w = (image.width + STEP - 1) / STEP
            val h = (image.height + STEP - 1) / STEP
            cells = BooleanArray(w * h) { i ->
                ground(cam, image, (i % w + 0.5) * STEP, (i / w + 0.5) * STEP)?.let(wanted) ?: false
            }
        }

        /** Whether it is bright enough and shows more than a uniform area. */
        fun contrasted(image: GrayImage): Boolean {
            prepare(image)
            val w = (image.width + STEP - 1) / STEP
            var n = 0
            var sum = 0.0
            var squares = 0.0
            for (i in cells.indices) if (cells[i]) {
                val v = image.data[i / w * STEP * image.width + i % w * STEP]
                n++; sum += v; squares += v * v
            }
            if (n == 0) return false
            val mean = sum / n
            return mean > 16 && sqrt(maxOf(0.0, squares / n - mean * mean)) > 3.5
        }

        private companion object {
            const val STEP = 4
        }
    }

    private companion object {
        /** Points above the road appear further away than they are, so look beyond the zone. */
        const val SEEN_BESIDE = 7.0
        const val SEEN_BEHIND = 11.0
        const val SIDE_CELL = 16
        const val ROAD_CELL = 20
        const val MAX_SIDE = 110
        const val MAX_ROAD = 36
        const val MIN_ROAD = 6

        /** Points that belong to a vehicle for sure. */
        const val ENOUGH = 5.0

        /** Metres per second. */
        const val SLOWEST = 1.0
        const val CLOSING = 0.7

        /** Less than this behind the bumper counts as beside the car, in metres. */
        const val BESIDE = 1.0

        /** Something fast is announced this many seconds before it reaches the zone. */
        const val AHEAD_S = 0.6
        const val CLOSE_BY = 0.12

        /** See [PointTracker.change]. Something that comes nearer grows, so it changes more. */
        const val UNCHANGED = 0.28
        const val SIMILAR = 0.7

        /** See [PointTracker.distinctness]. */
        const val STRAIGHT = 0.06
        const val MEMORY = 4
        const val CONFIRMED = 3
        const val HOLD_MS = 900L
        const val REMEMBER_MS = 600L
        const val LONGEST_GAP = 0.6

        fun ground(cam: FisheyeCamera, image: GrayImage, x: Double, y: Double): V3? {
            val d = cam.unproject((x + 0.5) * cam.imageWidth / image.width, (y + 0.5) * cam.imageHeight / image.height)
            if (d.z > -0.04) return null
            return cam.position + d * (cam.position.z / -d.z)
        }
    }
}
