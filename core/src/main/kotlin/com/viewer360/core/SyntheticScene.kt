package com.viewer360.core

import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Ray-traced car park as the four cameras would see it, delivered in the head unit's 2x2 layout.
 * Used as demo picture when no camera is present, and as ground truth in tests.
 */
class SyntheticScene(
    private val rig: CameraRig,
    private val mats: MatLayout? = null,
    /** An empty road with lane markings instead of a car park. */
    private val open: Boolean = false,
    /** Direction towards the sun as seen from the car, to have it cast a shadow. */
    private val sun: V3? = null,
) {
    /** A vehicle on the road, given by its middle. */
    data class Traffic(val x: Double, val y: Double, val bike: Boolean = false, val color: Int = 0x8c9299)

    private class Box(val lo: V3, val hi: V3, val color: Int)

    private val boxes = ArrayList<Box>()

    /** Moves with the cameras: side cameras always see a strip of their own bodywork. */
    private val body = rig.car.let { Box(V3(-it.halfWidth, -it.halfLength + 0.03, 0.3), V3(it.halfWidth, it.halfLength - 0.03, 1.0), 0x5a5d62) }

    init {
        val c = rig.car
        fun parked(x: Double, y: Double, color: Int) {
            boxes += Box(V3(x - 0.9, y - 2.2, 0.25), V3(x + 0.9, y + 2.2, 0.85), color)
            boxes += Box(V3(x - 0.75, y - 1.5, 0.85), V3(x + 0.75, y + 0.9, 1.45), 0x2b3640)
        }
        if (mats == null && !open) {
            parked(-c.halfWidth - 2.6, -0.4, 0xb02a2a)
            parked(c.halfWidth + 2.6, 0.5, 0x2a5fb0)
            for (x in listOf(-1.6, 0.0, 1.6)) boxes += Box(V3(x - 0.12, c.halfLength + 2.6, 0.0), V3(x + 0.12, c.halfLength + 2.84, 0.75), 0xf07a1e)
            boxes += Box(V3(-6.0, -c.halfLength - 4.2, 0.0), V3(6.0, -c.halfLength - 3.9, 1.1), 0xa79c88)
        }
    }

    /** Packed RGB of one camera, row by row, with the car standing at [pose]. */
    fun render(id: CameraId, width: Int, height: Int, pose: CarPose = CarPose(), traffic: List<Traffic> = emptyList()): IntArray {
        val cam = rig[id]
        val things = traffic.map(::vehicle)
        val out = IntArray(width * height)
        val rays = rays(id, width, height)
        IntStream.range(0, height).parallel().forEach { y ->
            for (i in y * width until (y + 1) * width) {
                out[i] = trace(cam.position, V3(rays[3 * i].toDouble(), rays[3 * i + 1].toDouble(), rays[3 * i + 2].toDouble()), pose, things)
            }
        }
        return out
    }

    private val directions = HashMap<CameraId, Pair<Int, FloatArray>>()

    /** Viewing direction of every pixel. They stay the same while the car moves. */
    @Synchronized
    private fun rays(id: CameraId, width: Int, height: Int): FloatArray {
        directions[id]?.let { (w, r) -> if (w == width && r.size == 3 * width * height) return r }
        val cam = rig[id]
        val r = FloatArray(3 * width * height)
        IntStream.range(0, height).parallel().forEach { y ->
            for (x in 0 until width) {
                val d = cam.unproject((x + 0.5) / width * cam.imageWidth, (y + 0.5) / height * cam.imageHeight)
                val i = 3 * (y * width + x)
                r[i] = d.x.toFloat()
                r[i + 1] = d.y.toFloat()
                r[i + 2] = d.z.toFloat()
            }
        }
        directions[id] = width to r
        return r
    }

    /** The combined picture, ARGB. */
    fun renderGrid(width: Int, height: Int, layout: GridLayout = GridLayout(), pose: CarPose = CarPose(), traffic: List<Traffic> = emptyList()): IntArray {
        val w = width / 2
        val h = height / 2
        val out = IntArray(width * height)
        for (id in CameraId.entries) {
            val part = render(id, w, h, pose, traffic)
            val q = layout.quadrants[id.ordinal]
            val flip = id in layout.mirrored
            for (y in 0 until h) for (x in 0 until w) {
                val sx = if (flip) w - 1 - x else x
                out[(y + q / 2 * h) * width + x + q % 2 * w] = part[y * w + sx] or (0xff shl 24)
            }
        }
        return out
    }

    /** The four cameras as [AutoCalibrator] wants them. */
    fun frames(
        width: Int, height: Int, pose: CarPose = CarPose(), traffic: List<Traffic> = emptyList(), wanted: Collection<CameraId> = CameraId.entries,
    ) = FrameSet(
        wanted.associateWith { id ->
            val rgb = render(id, width, height, pose, traffic)
            GrayImage(width, height, FloatArray(rgb.size) { rgb[it].let { c -> ((c shr 16 and 255) * 0.299 + (c shr 8 and 255) * 0.587 + (c and 255) * 0.114).toFloat() } })
        },
    )

    /** An outline to skip it quickly, and its parts. */
    private class Thing(val outline: Box, val parts: List<Box>)

    private fun vehicle(t: Traffic): Thing {
        fun box(x0: Double, x1: Double, y0: Double, y1: Double, z0: Double, z1: Double, color: Int) =
            Box(V3(t.x + x0, t.y + y0, z0), V3(t.x + x1, t.y + y1, z1), color)
        val parts = ArrayList<Box>()
        if (t.bike) {
            for (y in listOf(-0.65, 0.65)) {
                parts += box(-0.06, 0.06, y - 0.29, y + 0.29, 0.0, 0.58, 0x1c1c1e)
                parts += box(-0.07, 0.07, y - 0.12, y + 0.12, 0.17, 0.41, 0xb9bcc0)
            }
            parts += box(-0.17, 0.17, -0.75, 0.35, 0.40, 0.78, t.color)
            parts += box(-0.20, 0.20, 0.35, 0.62, 0.55, 1.02, t.color)
            parts += box(-0.09, 0.09, 0.60, 0.66, 0.72, 0.88, 0xf6f4e0)
            parts += box(-0.23, 0.23, -0.35, 0.10, 0.75, 1.40, 0x2f4a6b)
            parts += box(-0.24, 0.24, -0.05, 0.35, 0.45, 0.62, 0x23262b)
            parts += box(-0.13, 0.13, -0.22, 0.06, 1.42, 1.70, 0xd8d8d2)
        } else {
            parts += box(-0.82, 0.82, -1.95, 1.95, 0.30, 0.88, t.color)
            parts += box(-0.72, 0.72, -1.55, 0.95, 0.88, 1.48, 0x2b3640)
            parts += box(-0.84, 0.84, -1.90, 1.90, 0.20, 0.34, 0x202226)
            for (y in listOf(-1.25, 1.25)) {
                parts += box(-0.85, 0.85, y - 0.30, y + 0.30, 0.0, 0.60, 0x1a1b1d)
                parts += box(-0.86, 0.86, y - 0.17, y + 0.17, 0.13, 0.47, 0xb4b8bd)
            }
            for (x in listOf(-0.62, 0.62)) {
                parts += box(x - 0.17, x + 0.17, 1.90, 1.97, 0.62, 0.78, 0xf3f1e2)
                parts += box(x - 0.17, x + 0.17, -1.97, -1.90, 0.62, 0.82, 0xa01c1c)
            }
            parts += box(-0.24, 0.24, 1.90, 1.98, 0.40, 0.53, 0x101012)
            for (y in listOf(-0.75, 0.15)) parts += box(-0.835, 0.835, y - 0.09, y + 0.09, 0.72, 0.76, 0x34383d)
            for (y in listOf(-1.05, -0.20, 0.80)) parts += box(-0.825, 0.825, y - 0.012, y + 0.012, 0.34, 0.88, 0x34383d)
        }
        val lo = V3(parts.minOf { it.lo.x }, parts.minOf { it.lo.y }, 0.0)
        val hi = V3(parts.maxOf { it.hi.x }, parts.maxOf { it.hi.y }, parts.maxOf { it.hi.z })
        return Thing(Box(lo, hi, 0), parts)
    }

    private fun trace(origin: V3, direction: V3, pose: CarPose, things: List<Thing>): Int {
        var best = Double.MAX_VALUE
        var color = 0
        val own = hit(body, origin, direction)
        if (!own.isNaN()) {
            best = own
            color = shade(body.color, faceLight(body, origin + direction * own))
        }
        val o = pose.toWorld(origin)
        val d = pose.rotate(direction)
        for (b in boxes) {
            val t = hit(b, o, d)
            if (t < best) { // false for NaN
                best = t
                color = shade(b.color, faceLight(b, o + d * t))
            }
        }
        for (thing in things) {
            if (hit(thing.outline, o, d).isNaN()) continue
            for (b in thing.parts) {
                val t = hit(b, o, d)
                if (t < best) {
                    best = t
                    color = shade(b.color, faceLight(b, o + d * t))
                }
            }
        }
        if (d.z < -1e-4) {
            val t = -o.z / d.z
            if (t < best) {
                val c = ground(o.x + d.x * t, o.y + d.y * t)
                return if (sun != null && !hit(body, origin + direction * t, sun).isNaN()) shade(c, 0.45) else c
            }
        }
        if (best < Double.MAX_VALUE) return color
        val k = max(0.0, d.z)
        return rgb(196 - 110 * k, 214 - 80 * k, 232 - 30 * k)
    }

    /** Distance along the ray, NaN when it misses. Runs millions of times per picture, so nothing is allocated. */
    private fun hit(b: Box, o: V3, d: V3): Double {
        var t0 = 0.0
        var t1 = Double.MAX_VALUE
        for (axis in 0..2) {
            val p: Double
            val v: Double
            val lo: Double
            val hi: Double
            when (axis) {
                0 -> { p = o.x; v = d.x; lo = b.lo.x; hi = b.hi.x }
                1 -> { p = o.y; v = d.y; lo = b.lo.y; hi = b.hi.y }
                else -> { p = o.z; v = d.z; lo = b.lo.z; hi = b.hi.z }
            }
            if (abs(v) < 1e-12) {
                if (p < lo || p > hi) return Double.NaN
                continue
            }
            val a = (lo - p) / v
            val c = (hi - p) / v
            t0 = max(t0, min(a, c))
            t1 = min(t1, max(a, c))
        }
        return if (t0 >= 1e-6 && t0 <= t1) t0 else Double.NaN
    }

    private fun faceLight(b: Box, p: V3): Double = when {
        abs(p.z - b.hi.z) < 1e-6 -> 1.0
        abs(p.x - b.lo.x) < 1e-6 || abs(p.x - b.hi.x) < 1e-6 -> 0.62
        else -> 0.78
    }

    private fun ground(x: Double, y: Double): Int {
        mats?.let { m ->
            for (o in m.origins(rig.car)) {
                val u = x - o.x
                val v = y - o.y
                if (u in 0.0..m.size && v in 0.0..m.size) return 0x101010
                if (u in -0.12..m.size + 0.12 && v in -0.12..m.size + 0.12) return 0xf2f2f2
            }
            return rgb(128.0, 130.0, 132.0)
        }
        if (open) {
            // Dashed lines on both sides of the lane.
            if (abs(abs(x) - 1.75) < 0.06 && (y / 8 - floor(y / 8)) * 8 < 3) return 0xf0f0ea
            val v = 98 + 16 * valueNoise(x / 0.31, y / 0.31, 1) + 18 * valueNoise(x / 0.07, y / 0.07, 2)
            return rgb(v, v + 1, v + 4)
        }
        val c = rig.car
        // Parking bays: a line every 2.6 m either side of this one, closed at the rear.
        val bay = c.halfWidth + 1.3 - 0.6
        val line = abs((abs(x) - bay).let { it - floor(it / 2.6 + 0.5) * 2.6 }) < 0.06 && abs(x) > bay - 0.1
        if (line && y in -c.halfLength - 1.0..c.halfLength + 0.6) return 0xf4f4f0
        if (abs(y + c.halfLength + 1.0) < 0.06) return 0xf4f4f0
        val tile = (floor(x / 0.5).toInt() + floor(y / 0.5).toInt()) and 1
        val base = 92.0 + tile * 6 + 20 * valueNoise(x / 0.31, y / 0.31, 1) + 14 * valueNoise(x / 0.09, y / 0.09, 2)
        return rgb(base, base + 2, base + 6)
    }

    private fun shade(c: Int, k: Double) = rgb((c shr 16 and 255) * k, (c shr 8 and 255) * k, (c and 255) * k)

    private fun rgb(r: Double, g: Double, b: Double) =
        (r.toInt().coerceIn(0, 255) shl 16) or (g.toInt().coerceIn(0, 255) shl 8) or b.toInt().coerceIn(0, 255)
}
