package com.viewer360.core

import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Path and distance markings on the ground, in world space. */
object Guides {
    private val RED = Rgba(0.95f, 0.16f, 0.14f, 0.95f)
    private val YELLOW = Rgba(1.0f, 0.80f, 0.10f, 0.95f)
    private val GREEN = Rgba(0.18f, 0.85f, 0.35f, 0.95f)
    private const val LINE = 0.055
    private const val LIFT = 0.012

    private val DISTANCES = doubleArrayOf(0.5, 1.5, 3.0)
    private val BACKING = Rgba(0.04f, 0.05f, 0.06f, 0.55f)
    private val INK = Rgba(1f, 1f, 1f, 0.95f)

    /** Thin near the bumper, where the camera enlarges them most, and see-through. */
    private fun pathHalfWidth(d: Double) = 0.020 + 0.008 * d
    private const val PATH_OPACITY = 0.75f

    private fun colorAt(d: Double) = if (d < 0.5) RED else if (d < 1.5) YELLOW else GREEN

    /**
     * Track the body sweeps when driving on with the front wheels at [wheelAngleDeg] (positive = right).
     * All body points circle around a centre on the rear-axle line, at wheelbase / tan(angle).
     */
    fun trajectory(car: CarDimensions, wheelAngleDeg: Double, backwards: Boolean, length: Double = 4.0): Mesh {
        val b = ColorMeshBuilder()
        val edge = pathEdge(car)
        val at = path(car, wheelAngleDeg, backwards)
        val steps = 40
        for (x in doubleArrayOf(-edge, edge)) for (i in 0 until steps) {
            val s0 = length * i / steps
            val s1 = length * (i + 1) / steps
            val w0 = pathHalfWidth(s0)
            val w1 = pathHalfWidth(s1)
            b.quad(at(x - w0, s0), at(x + w0, s0), at(x + w1, s1), at(x - w1, s1), colorAt(s0).alpha(PATH_OPACITY))
        }
        for (d in DISTANCES) {
            val w = pathHalfWidth(d)
            // Between the lines alongside, as see-through lines would show darker where they cross.
            val inner = edge - w
            val n = 12
            for (i in 0 until n) {
                val x0 = -inner + 2 * inner * i / n
                val x1 = -inner + 2 * inner * (i + 1) / n
                b.quad(at(x0, d - w), at(x1, d - w), at(x1, d + w), at(x0, d + w), colorAt(d - 0.01).alpha(PATH_OPACITY))
            }
        }
        return b.build()
    }

    private fun pathEdge(car: CarDimensions) = car.halfWidth + 0.05

    /** Where the point of the bumper at x gets after some metres. */
    private fun path(car: CarDimensions, wheelAngleDeg: Double, backwards: Boolean): (Double, Double) -> V3 {
        val sign = if (backwards) -1.0 else 1.0
        val bumper = sign * car.halfLength
        val angle = wheelAngleDeg.coerceIn(-60.0, 60.0)
        val radius = if (abs(angle) < 0.5) null else car.wheelbase / tan(Math.toRadians(angle))
        return { x, s ->
            if (radius == null) V3(x, bumper + sign * s, LIFT)
            else rotateAbout(V3(x, bumper, LIFT), V3(radius, car.rearAxleY, 0.0), -sign * s / radius)
        }
    }

    /**
     * The distances written upright beside the cross lines of [trajectory], at whichever end is further right on screen.
     * [show] maps the road to what is seen, null for hidden points. A letter is [across] wide per unit of its height and
     * [up] high, and nothing gets beyond [limit] on the right.
     */
    fun distances(car: CarDimensions, wheelAngleDeg: Double, backwards: Boolean, across: Double, up: Double, limit: Double, show: (V3) -> V3?): Mesh {
        val b = ColorMeshBuilder()
        val edge = pathEdge(car)
        val at = path(car, wheelAngleDeg, backwards)
        for (d in DISTANCES) {
            val end = listOf(-edge, edge).mapNotNull { show(at(it, d)) }.maxByOrNull { it.x } ?: continue
            val (quads, width) = PlateMesh.lettering(metres(d))
            val x = minOf(end.x + 0.7 * across, limit - (width + 0.35) * across)
            val y = end.y + 0.4 * up
            fun point(a: Double, c: Double) = V3(x + a * across, y + c * up, end.z)
            b.quad(point(-0.35, -0.35), point(width + 0.35, -0.35), point(width + 0.35, 1.35), point(-0.35, 1.35), BACKING)
            for (q in quads) b.quad(point(q[0].first, q[0].second), point(q[1].first, q[1].second), point(q[2].first, q[2].second), point(q[3].first, q[3].second), INK)
        }
        return b.build()
    }

    /** "0,5 m" or "0.5 m", as the driver's language has it. */
    private fun metres(d: Double): String {
        val number = if (d % 1.0 == 0.0) d.toInt().toString() else String.format(Locale.ROOT, "%.1f", d)
        val point = if (DecimalFormatSymbols.getInstance().decimalSeparator == ',') ',' else PlateMesh.DECIMAL_POINT
        return number.replace('.', point) + " m"
    }

    /** Fixed lines along both sides of the car, for squeezing past obstacles. */
    fun sideLimits(car: CarDimensions): Mesh {
        val b = ColorMeshBuilder()
        val y0 = -car.halfLength
        val y1 = car.halfLength + 3.0
        for (side in doubleArrayOf(-1.0, 1.0)) for ((offset, color) in listOf(0.10 to RED, 0.40 to YELLOW)) {
            val x = side * (car.halfWidth + offset)
            val n = 30
            for (i in 0 until n) {
                val a = y0 + (y1 - y0) * i / n
                val c = y0 + (y1 - y0) * (i + 1) / n
                b.quad(V3(x - LINE / 2, a, LIFT), V3(x + LINE / 2, a, LIFT), V3(x + LINE / 2, c, LIFT), V3(x - LINE / 2, c, LIFT), color)
            }
        }
        return b.build()
    }

    /** The lane beside the car, with marks 1, 3 and 5 m behind the rear bumper. */
    fun blindSpot(car: CarDimensions, side: CameraId): Mesh {
        val b = ColorMeshBuilder()
        val zone = BlindSpotZone(car, side)
        val inner = BlindSpotZone.NEAR
        val outer = BlindSpotZone.FAR
        val end = -car.halfLength - 5.0
        fun strip(x0: Double, x1: Double, y0: Double, y1: Double, n: Int, along: Boolean, color: Rgba) {
            for (i in 0 until n) {
                val s = i.toDouble() / n
                val e = (i + 1.0) / n
                if (along) b.quad(zone.at(x0, y0 + (y1 - y0) * s, LIFT), zone.at(x1, y0 + (y1 - y0) * s, LIFT), zone.at(x1, y0 + (y1 - y0) * e, LIFT), zone.at(x0, y0 + (y1 - y0) * e, LIFT), color)
                else b.quad(zone.at(x0 + (x1 - x0) * s, y0, LIFT), zone.at(x0 + (x1 - x0) * e, y0, LIFT), zone.at(x0 + (x1 - x0) * e, y1, LIFT), zone.at(x0 + (x1 - x0) * s, y1, LIFT), color)
            }
        }
        for ((from, to, color) in listOf(Triple(zone.front, -car.halfLength - 1.0, RED), Triple(-car.halfLength - 1.0, -car.halfLength - 3.0, YELLOW), Triple(-car.halfLength - 3.0, end, GREEN))) {
            for (x in doubleArrayOf(inner, outer)) strip(x - LINE / 2, x + LINE / 2, from, to, 16, true, color)
            // Further away the marks have to be wider to look alike.
            val wide = LINE * (1 + 0.25 * (-car.halfLength - to))
            strip(inner, outer, to + wide, to - wide, 12, false, color)
        }
        return b.build()
    }

    /** The same lane as an area, when a vehicle has been noticed in it. */
    fun blindSpotAlert(car: CarDimensions, side: CameraId, alert: BlindSpotAlert): Mesh {
        val b = ColorMeshBuilder()
        val zone = BlindSpotZone(car, side)
        val color = (if (alert == BlindSpotAlert.DANGER) RED else YELLOW).alpha(0.42f)
        val columns = 6
        val rows = 24
        fun at(c: Int, r: Int) = zone.at(
            BlindSpotZone.NEAR + (BlindSpotZone.FAR - BlindSpotZone.NEAR) * c / columns, zone.front + (zone.back - zone.front) * r / rows, LIFT * 1.5,
        )
        for (r in 0 until rows) for (c in 0 until columns) b.quad(at(c, r), at(c + 1, r), at(c + 1, r + 1), at(c, r + 1), color)
        return b.build()
    }

    /**
     * Parking-sensor echo arcs. [distances] holds twelve values in metres, negative meaning no echo:
     * six across the front from left to right, then six across the rear from left to right.
     */
    fun radar(car: CarDimensions, distances: FloatArray): Mesh {
        val b = ColorMeshBuilder()
        for (i in 0 until minOf(12, distances.size)) {
            val d = distances[i].toDouble()
            if (d < 0 || d > MAX_ECHO) continue
            val front = i < 6
            val slot = i % 6
            val color = (if (d <= 0.4) RED else if (d <= 0.9) YELLOW else GREEN).alpha(0.55f)
            // Sensors sit across the bumper and fan out from 70 degrees left to 70 degrees right.
            val a0 = Math.toRadians(-70.0 + 140.0 * slot / 6 + 1.5)
            val a1 = Math.toRadians(-70.0 + 140.0 * (slot + 1) / 6 - 1.5)
            val y = if (front) car.halfLength else -car.halfLength
            val dir = if (front) 1.0 else -1.0
            fun at(t: Double, r: Double): V3 {
                val a = a0 + (a1 - a0) * t
                val base = (a / Math.toRadians(70.0)) * car.halfWidth * 0.9
                return V3(base + sin(a) * r, y + dir * cos(a) * r, LIFT * 2)
            }
            val inner = maxOf(0.08, d)
            for (band in 0..2) {
                val r0 = inner + band * 0.16
                val r1 = r0 + 0.10
                for (k in 0 until 6) b.quad(at(k / 6.0, r0), at((k + 1) / 6.0, r0), at((k + 1) / 6.0, r1), at(k / 6.0, r1), color.alpha(0.75f - band * 0.22f))
            }
        }
        return b.build()
    }

    private const val MAX_ECHO = 2.5
}
