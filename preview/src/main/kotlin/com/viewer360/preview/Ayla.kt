package com.viewer360.preview

import com.viewer360.core.AylaMaterial
import com.viewer360.core.AylaMaterial.*
import com.viewer360.core.V3
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Daihatsu Ayla 1.2 R, 2017. Own model, measured in photographs, see [AylaOutlines].
 *
 * In metres on the real car: x to the right, q backwards from the front bumper, z up. Writes the file the app loads:
 * ./gradlew :preview:ayla
 */
fun main(args: Array<String>) {
    val t = System.nanoTime()
    val parts = Ayla.build()
    val bytes = pack(parts)
    File(args[0]).writeBytes(bytes)
    println("${bytes.size / 1024} KB in ${(System.nanoTime() - t) / 1_000_000} ms: " + parts.joinToString { "${it.name} ${it.at.size}/${it.faces.size}" })
}

object Ayla {
    private const val HALF_WIDTH = 0.80
    private const val FRONT_AXLE = 0.75
    private const val REAR_AXLE = 3.20
    private const val RADIUS = 0.292
    private const val ARCH = 0.340

    // ---- outlines, seen from the front (x, z), the rear (x, z), the right (q, z) or above (x, q) -----------------------

    private val GRILLE = whole(AylaOutlines.GRILLE)
    private val INTAKE = whole(AylaOutlines.INTAKE)
    private val FOG = flat(AylaOutlines.FOG)
    private val NUMBER = whole(AylaOutlines.NUMBER_AREA)
    private val VENT = flat(AylaOutlines.VENT, From.REAR)

    private val grille = Region(GRILLE)
    private val intake = Region(INTAKE)
    private val fog = Region(FOG)
    private val number = Region(NUMBER)
    private val vent = Region(VENT)
    private val tailLamp = Region(flat(AylaOutlines.TAIL_OUTER, From.REAR))

    private class Spots(val at: List<V3>, val sharp: List<Boolean>)

    private fun spots(text: String) = text.split(" ").map { t -> t.trimEnd('*').split(",").map(String::toDouble).let { V3(it[0], it[1], it[2]) } to t.endsWith("*") }
        .let { p -> Spots(p.map { it.first }, p.map { it.second }) }

    /** Contour of [AylaOutlines] as seen from one side, by default from the front or rear. */
    private fun flat(text: String, from: From = From.FRONT, closed: Boolean = true) =
        spots(text).let { s -> through(s.at.map { Point(from.u(it), from.v(it)) }, s.sharp, closed) }

    /** One that starts and ends in the middle of the car, together with its other half. */
    private fun whole(text: String, from: From = From.FRONT, closed: Boolean = true): List<Point> {
        val s = spots(text)
        val half = s.at.mapIndexed { i, p -> if (i == 0 || i == s.at.size - 1 && closed) V3(0.0, p.y, p.z) else p }
        val n = half.size
        if (!closed) {
            val points = half.drop(1).reversed().map { V3(-it.x, it.y, it.z) } + half
            return through(points.map { Point(from.u(it), from.v(it)) }, s.sharp.drop(1).reversed() + s.sharp, false)
        }
        val other = (n - 1 downTo 0).filter { half[it].x != 0.0 }
        val all = half + other.map { V3(-half[it].x, half[it].y, half[it].z) }
        return through(all.map { Point(from.u(it), from.v(it)) }, s.sharp + other.map { s.sharp[it] }, closed)
    }

    // ---- shape -------------------------------------------------------------------------------------------------------

    /** Half width of the lower body at a height. */
    private val SIDE = Curve(0.050, 0.18, 0.762, 0.30, 0.769, 0.42, 0.776, 0.56, 0.785, 0.70, 0.788, 0.84, 0.779, 0.98, 0.756, 1.12, 0.720)

    /** Front end in the middle of the car at a height. */
    private val NOSE = Curve(0.007, 0.18, 0.055, 0.205, 0.022, 0.235, 0.030, 0.265, 0.050, 0.33, 0.058, 0.45, 0.056, 0.58, 0.064, 0.70, 0.090, 0.76, 0.130, 0.82, 0.200, 0.88, 0.300, 0.94, 0.425, 1.00, 0.580, 1.10, 0.90)
    private val TAIL = Curve(0.012, 0.18, 3.660, 0.24, 3.668, 0.42, 3.672, 0.56, 3.672, 0.62, 3.668, 0.67, 3.648, 0.72, 3.626, 0.80, 3.614, 0.88, 3.600, 0.96, 3.582, 1.05, 3.535, 1.20, 3.503)

    /** How much narrower than at the doors the car is at its rear corners. */
    private val TAPER = Curve(0.030, 0.24, 0.022, 0.45, 0.026, 0.60, 0.037, 0.72, 0.059, 0.84, 0.079, 0.96, 0.088, 1.08, 0.107)

    /** Bonnet, then the shoulder underneath the cabin. */
    private val DECK = Curve(0.10, 0.00, 0.715, 0.10, 0.785, 0.20, 0.843, 0.35, 0.910, 0.60, 0.978, 0.85, 1.014, 1.05, 1.022, 1.40, 1.02, 2.40, 1.08, 3.10, 1.16, 3.60, 1.14)
    private val CABIN = Curve(0.03, 0.85, 0.765, 1.00, 0.742, 1.10, 0.718, 1.25, 0.672, 1.40, 0.618, 1.47, 0.585, 1.52, 0.55)
    private val ROOF = Curve(0.10, 1.45, 1.440, 1.65, 1.484, 1.90, 1.510, 2.20, 1.520, 2.60, 1.520, 3.00, 1.502, 3.30, 1.470)

    private fun toAxle(q: Double, z: Double) = hypot(q - if (q < 1.9) FRONT_AXLE else REAR_AXLE, z - RADIUS)

    private fun lower(x: Double, q: Double, z: Double): Double {
        val r2 = square(x / HALF_WIDTH)
        val axle = toAxle(q, z)
        // The waist line rises towards the rear.
        var side = SIDE(z - 0.075 * (q - 1.9).coerceIn(-0.9, 1.3))
        val door = step(q, 1.12, 1.40) * (1 - step(q, 2.62, 2.90))
        side -= 0.006 * door * exp(-square((z - 0.46 - 0.03 * (q - 1.9)) / 0.16))
        side += 0.020 * exp(-square(maxOf(0.0, axle - 0.385) / 0.060)) * step(z, 0.20, 0.36)
        // Side skirt, and the kit around both ends.
        val skirt = 1 - step(z, 0.268, 0.288)
        side += 0.022 * skirt * step(q, 1.05, 1.13) * (1 - step(q, 2.80, 2.86))
        side += 0.014 * (1 - step(z, 0.245, 0.27)) * (1 - step(q, 0.42, 0.46))
        side -= 0.022 * square(((0.85 - q) / 0.85).coerceIn(0.0, 1.0))
        side -= TAPER(z) * square(((q - 3.0) / 0.6).coerceIn(0.0, 1.2))
        // Lower edge of the bumper, set off by a crease.
        val lip = 0.007 * (1 - step(z - 0.030 * step(x, 0.45, 0.75), 0.350, 0.368))
        side += lip * step(q, 3.36, 3.44)

        var nose = NOSE(z) + 0.155 * r2 * r2
        if (q < 0.6) {
            nose += 0.022 * step(grille.depth(x, z), 0.003, 0.022)
            nose += 0.030 * step(intake.depth(x, z), 0.003, 0.022)
            nose += 0.022 * step(fog.depth(x, z), 0.004, 0.030)
        }
        var tail = TAIL(z) - 0.030 * r2 - 0.022 * r2 * r2 + lip
        if (q > 3.2) {
            tail -= 0.022 * step(number.depth(x, z), 0.003, 0.022)
            tail -= 0.009 * step(vent.depth(x, z), -0.002, 0.016)
            // The lamps stand out of the body.
            tail += 0.016 * step(tailLamp.depth(x, z), -0.002, 0.016) * step(x, 0.50, 0.62)
        }

        // The bonnet is low in the middle and swells above the lamps; a crease runs back along the inside of the swelling.
        val beside = x - (0.415 + 0.17 * (q - 0.20).coerceIn(0.0, 0.8))
        val swelling = step(beside, -0.050, 0.115) * (1 - step(q, 0.45, 1.05))
        val deck = DECK(q) - 0.002 - 0.040 * r2 + 0.031 * swelling
        val bottom = 0.185 + step(q, 3.30, 3.52) * (0.083 + 0.040 * step(x, 0.55, 0.75) + 0.036 * (1 - step(x, 0.318, 0.366)))

        var d = x - side
        d = smoothMax(d, (nose - q) * 0.9, 0.095)
        d = smoothMax(d, (q - tail) * 0.9, 0.066)
        d = smoothMax(d, z - deck, 0.100 - 0.060 * step(q, 0.9, 2.0) + 0.040 * step(q, 2.2, 3.1))
        return smoothMax(d, bottom - z, 0.025)
    }

    private fun cabin(x: Double, q: Double, z: Double): Double {
        val c = x / 0.7
        // Withdraws into the lower body, or its end would show as a fold all around the car.
        val inside = 0.10 * (1 - step(z, 0.80, 1.04))
        var d = (x - CABIN(z) + inside + 0.006 * step(q, 2.25, 2.9) + 0.029 * square(maxOf(0.0, q - 2.25)) + 0.020 * square(maxOf(0.0, 1.7 - q))) * 0.95
        d = smoothMax(d, (0.797 + (z - 1.0) * 1.94 + 0.065 * c * c - q) * 0.46, 0.05)
        d = smoothMax(d, (q - minOf(3.567 - (z - 1.05) * 0.68, TAIL(z) - 0.008) + inside + 0.05 * abs(c * c * c)) * 0.83, 0.040)
        d = smoothMax(d, z - ROOF(q) + 0.045 * c * c, 0.06)
        return smoothMax(d, 0.85 - z, 0.05)
    }

    private fun spoiler(x: Double, q: Double, z: Double): Double {
        val r = x / 0.60
        val r4 = square(r * r)
        // Rises out of the roof without a step.
        val top = 1.507 - 0.105 * (q - 3.05) - 0.040 * r * r - 0.012 * r4 - 0.030 * (1 - step(q, 2.95, 3.22))
        val tip = 3.500 - 0.060 * r4 - 0.38 * maxOf(0.0, top - 0.015 - z)
        val under = top - 0.070 - 0.10 * (3.5 - q).coerceIn(0.0, 0.4) - 0.016 * r4 - 0.016 * (1 - step(x, 0.165, 0.225))
        var d = z - top
        d = smoothMax(d, (q - tip) * 0.93, 0.034)
        d = smoothMax(d, under - z, 0.022)
        d = smoothMax(d, x - 0.592 - 0.022 * step(q, 3.18, 3.40) + 0.14 * (z - 1.40), 0.035)
        return smoothMax(d, 2.95 - q, 0.03)
    }

    private fun handles(x: Double, q: Double, z: Double): Double {
        var best = 1.0
        for ((hq, hz) in HANDLES) {
            val u = q - hq
            val v = z - hz - 0.08 * u
            if (abs(u) > 0.2 || abs(v) > 0.1) continue
            val outer = lower(x, q, z) - 0.014
            val box = hypot(maxOf(0.0, abs(u) - 0.050), maxOf(0.0, abs(v) - 0.004)) - 0.017
            best = minOf(best, smoothMax(outer, box, 0.012))
        }
        return best
    }

    private val body = Surface { px, q, z ->
        val x = abs(px)
        var d = smoothMin(lower(x, q, z), cabin(x, q, z), 0.045 + 0.035 * step(q, 2.2, 3.1))
        if (q > 2.8) d = smoothMin(d, spoiler(x, q, z), 0.035)
        if (x > 0.7) d = smoothMin(d, handles(x, q, z), 0.006)
        val well = minOf(x - 0.52, ARCH - toAxle(q, z))
        smoothMax(d, well, 0.008)
    }

    private val HANDLES = listOf(2.105 to 0.850, 2.995 to 0.932)

    /** Door mirror: a rounded box on a short foot. */
    private val mirror = Surface { x, q, z ->
        val u = x - 0.888
        val v = q - 1.305 - 0.28 * u
        val w = z - 1.050 - 0.05 * u
        // Bulging towards the front, flat at the glass.
        val thick = 0.054 - 0.024 * square(u / 0.11) - 0.014 * square(w / 0.075)
        val shell = roundBox(u, v + 0.012, w, 0.108 - 0.10 * maxOf(0.0, w), maxOf(0.02, thick), 0.074 - 0.12 * maxOf(0.0, u), 0.052)
        val foot = roundBox(x - 0.775, q - 1.275, z - 0.965, 0.085, 0.034, 0.018, 0.014)
        smoothMin(shell, foot, 0.03)
    }

    private fun roundBox(x: Double, y: Double, z: Double, a: Double, b: Double, c: Double, r: Double): Double {
        val k = minOf(r, b * 0.98)
        val u = abs(x) - a + k
        val v = abs(y) - b + k
        val w = abs(z) - c + k
        return sqrt(square(maxOf(u, 0.0)) + square(maxOf(v, 0.0)) + square(maxOf(w, 0.0))) + minOf(maxOf(u, v, w), 0.0) - k
    }

    // ---- assembling --------------------------------------------------------------------------------------------------

    private fun swap(m: Int) = when (m) {
        INDICATOR_LEFT.ordinal -> INDICATOR_RIGHT.ordinal
        INDICATOR_RIGHT.ordinal -> INDICATOR_LEFT.ordinal
        else -> m
    }

    /** Draws on the right and mirrors the result. */
    private fun Part.both(draw: Part.() -> Unit) {
        val v = at.size
        val f = faces.size
        draw()
        mirror(v, f, ::swap)
    }

    private fun Part.area(from: From, outline: List<Point>, level: Int, m: AylaMaterial, on: Surface = body) =
        on.decal(this, from, outline, level, m.ordinal)

    private fun Part.strip(from: From, pieces: List<List<Point>>, level: Int, m: AylaMaterial) =
        body.decals(this, from, pieces, m.ordinal, 0.03, 0.0025 + 0.0016 * level)

    private fun Part.line(from: From, width: Double, level: Int, m: AylaMaterial, text: String, closed: Boolean = false, taper: Double = width) =
        strip(from, stroke(curve(text, closed).let { if (closed) it + it.first() else it }, width, taper), level, m)

    fun build(): List<Part> {
        val skin = Part("skin")
        body.skin(skin, V3(-0.88, -0.06, 0.12), V3(0.88, 3.74, 1.58), 0.034) { p, n ->
            when {
                toAxle(p.y, p.z) < ARCH + 0.004 && abs(p.x) > 0.50 -> WELL
                p.z < 0.32 && -n.z > (if (p.y > 3.2 && abs(p.x) < 0.48) 0.5 else 0.75) -> WELL
                else -> PAINT
            }.ordinal
        }
        val trim = Part("trim")
        trim.glazing()
        trim.front()
        trim.rear()
        trim.sides()
        trim.mirrors()
        val lamps = Part("lamps")
        lamps.headLamps()
        lamps.tailLamps()
        return (listOf(skin, trim, lamps) + doors()).onEach { it.bend(::fitted) } + wheel()
    }

    /**
     * The contours were first taken from a picture that turned out to be squeezed. This moves everything to where five
     * undistorted photographs have it: lamps closer to the middle, corners more rounded, the windscreen's foot and the
     * front doors further forward and so a shorter bonnet.
     */
    private fun fitted(p: V3): V3 {
        val x = abs(p.x)
        val front = 1 - step(p.y, 0.18, 0.80)
        val lamps = 0.078 * exp(-square((p.z - 0.665) / if (p.z < 0.665) 0.11 else 0.20)) + 0.022 * exp(-square((p.z - 0.41) / 0.06))
        val inwards = lamps * front * step(x, 0.08, 0.52) * (1 - 0.40 * step(x, 0.60, 0.78))
        var q = p.y + 0.036 * front * step(x, 0.12, 0.52)
        val low = -0.030 * step(p.y, 1.095, 1.17) * (1 - step(p.y, 1.60, 2.10))
        val high = FOOT(p.y) * (1 - step(p.z, 1.03, 1.42))
        q += low + (high - low) * step(p.z, 0.84, 0.95)
        // The rear as measured ends a little behind the 3.66 m of the data sheet.
        q -= 0.017 * step(p.y, 3.36, 3.62)
        return V3(if (p.x < 0) p.x + inwards else p.x - inwards, q, p.z)
    }

    private val FOOT = Curve(0.0, 0.50, 0.0, 0.60, -0.008, 0.88, -0.060, 0.98, -0.056, 1.12, -0.032, 1.50, -0.025, 2.10, 0.0, 2.50, 0.0)

    private val SCREEN = curve(
        "0,0.855 0.35,0.868 0.58,0.905 0.665,0.950 0.672,1.000 0.640,1.18 0.565,1.580 0.535,1.645 0.45,1.660 0,1.640 " +
            "-0.45,1.660 -0.535,1.645 -0.565,1.580 -0.640,1.18 -0.672,1.000 -0.665,0.950 -0.58,0.905 -0.35,0.868", true,
    )
    private val SCREEN_GLASS = curve(
        "0,0.945 0.35,0.958 0.56,0.985 0.632,1.020 0.637,1.050 0.612,1.20 0.542,1.565 0.518,1.612 0.44,1.626 0,1.606 " +
            "-0.44,1.626 -0.518,1.612 -0.542,1.565 -0.612,1.20 -0.637,1.050 -0.632,1.020 -0.56,0.985 -0.35,0.958", true,
    )

    private val FRONT_GLASS = curve("1.392,0.965 1.647,0.990 2.132,1.052* 2.132,1.362* 1.967,1.350 1.747,1.297 1.547,1.212 1.407,1.120 1.362,1.055", true)
    private val REAR_GLASS = curve("2.312,1.072* 2.812,1.132* 2.812,1.352* 2.312,1.368*", true)
    private val BACK = curve(
        "0,1.014 0.181,1.019 0.350,1.034 0.480,1.056 0.560,1.077 0.588,1.120 0.582,1.21 0.552,1.305 0.48,1.345 0.25,1.366 0,1.374 " +
            "-0.25,1.366 -0.48,1.345 -0.552,1.305 -0.582,1.21 -0.588,1.120 -0.560,1.077 -0.480,1.056 -0.350,1.034 -0.181,1.019", true,
    )
    private val BACK_GLASS = curve(
        "0,1.047 0.10,1.047 0.325,1.060 0.430,1.082 0.496,1.135 0.518,1.200 0.514,1.245 0.480,1.286 0.39,1.306 0,1.316 " +
            "-0.39,1.306 -0.480,1.286 -0.514,1.245 -0.518,1.200 -0.496,1.135 -0.430,1.082 -0.325,1.060 -0.10,1.047", true,
    )

    private fun Part.glazing() {
        area(From.TOP, SCREEN, 0, PIANO)
        area(From.TOP, SCREEN_GLASS, 1, GLASS)
        // Wipers at rest.
        line(From.TOP, 0.016, 3, TRIM, "0.54,0.985 0.20,0.985 -0.06,0.955", taper = 0.010)
        line(From.TOP, 0.016, 3, TRIM, "0.04,0.945 -0.25,0.965 -0.56,1.010", taper = 0.010)

        // Pillars, frames and rain guards.
        val frame = curve(
            "1.052,0.928 1.147,0.912* 1.347,0.918 1.597,0.955 2.147,1.022 2.847,1.108 3.017,1.150 3.102,1.200 3.099,1.250 3.032,1.352 2.977,1.402 2.827,1.425 " +
                "2.447,1.442 2.127,1.440 1.847,1.408 1.597,1.322 1.367,1.180 1.197,1.050", true,
        )
        both { area(From.RIGHT, frame, 0, PIANO) }
        both { area(From.RIGHT, FRONT_GLASS, 1, GLASS) }
        both { area(From.RIGHT, REAR_GLASS, 1, GLASS) }
        both { area(From.RIGHT, curve("2.847,1.137* 2.997,1.172 3.052,1.205 3.052,1.240 2.992,1.340 2.947,1.350 2.847,1.352*", true), 1, GLASS) }
        // Lower edge of the rain guards, the rubber below the glass, the gap between the doors.
        both { line(From.RIGHT, 0.010, 2, TRIM, "1.347,1.085 1.547,1.225 1.767,1.315 1.977,1.366 2.147,1.378 2.647,1.372 2.977,1.350") }
        both { line(From.RIGHT, 0.007, 3, GAP, "2.222,1.03* 2.217,1.435*") }

        area(From.REAR, BACK, 0, PIANO)
        area(From.REAR, BACK_GLASS, 1, GLASS)
        strip(From.REAR, stroke(whole(AylaOutlines.REAR_CHROME, From.REAR, closed = false), 0.013), 2, CHROME)
        line(From.REAR, 0.022, 4, TRIM, "0.100,0.940 0.060,1.004 0.028,1.035 -0.054,1.057 -0.356,1.082", taper = 0.014)
        area(From.REAR, ellipse(0.100, 0.940, 0.024), 5, TRIM)
        for (i in -1..1) line(From.REAR, 0.0025, 2, GAP, "-0.46,${1.20 + 0.05 * i} 0.46,${1.20 + 0.05 * i}")
    }

    private fun Part.front() {
        area(From.FRONT, GRILLE, 0, PIANO)
        for ((z, w) in listOf(0.643 to 0.475, 0.612 to 0.462)) line(From.FRONT, 0.006, 1, TRIM, "-$w,${z + 0.011} -0.30,$z 0.30,$z $w,${z + 0.011}")
        both { line(From.FRONT, 0.012, 2, CHROME, "0.084,0.679 0.293,0.684 0.482,0.692") }
        // The chrome band below the upper grille: wide next to the number plate, pointed towards the lamps.
        // One piece of chrome, rounded: it mirrors the sky above, the horizon further down, and has a bright lower lip.
        val first = at.size
        body.decal(this, From.FRONT, whole(AylaOutlines.CHROME_BAND), 1, CHROME.ordinal, cell = 0.012)
        for (i in first until at.size) {
            val x = abs(at[i].x)
            val top = 0.567 + 0.024 * step(x, 0.30, 0.53) + 0.039 * step(x, 0.52, 0.63)
            val low = 0.463 + 0.018 * step(x, 0.25, 0.48) + 0.149 * step(x, 0.47, 0.63)
            val t = ((top - at[i].z) / (top - low)).coerceIn(0.0, 1.0)
            val up = 0.60 - 0.32 * step(t, 0.10, 0.75) + 0.32 * step(t, 0.78, 0.88)
            normal[i] = V3(normal[i].x, normal[i].y, up).normalized()
        }
        area(From.FRONT, INTAKE, 0, PIANO)
        for (z in listOf(0.440, 0.408, 0.376)) line(From.FRONT, 0.006, 1, TRIM, "-0.42,$z 0.42,$z")

        // The badge of this model: a triangle like the letter A in an oval ring, upright and the same on both sides. Its
        // legs end at the ring, the bar between them is bent upwards in the middle.
        fun badge(u: Double, v: Double) = Point(0.069 * u, 0.697 + 0.0465 * v)
        area(From.FRONT, ellipse(0.0, 0.697, 0.090, 0.0625), 2, PIANO)
        strip(From.FRONT, ring(0.0, 0.697, 0.069, 0.0465, 0.0105), 4, CHROME)
        both {
            area(From.FRONT, listOf(badge(0.045, 0.90), badge(0.200, 0.88), badge(0.420, 0.25), badge(0.800, -0.62), badge(0.660, -0.62), badge(0.330, -0.16)), 4, CHROME)
            area(From.FRONT, listOf(badge(0.0, 0.10), badge(0.330, -0.16), badge(0.700, -0.62), badge(0.300, -0.33), badge(0.0, -0.20)), 4, CHROME)
        }

        plate(From.FRONT, 0.490)

        // Black panels with the fog lamps in them, joined below the intake; daytime running lights.
        both { area(From.FRONT, FOG, 0, TRIM) }
        both { area(From.FRONT, flat(AylaOutlines.FOG_BOWL), 1, PIANO) }
        both { area(From.FRONT, flat(AylaOutlines.FOG_RING), 2, CHROME) }
        both { area(From.FRONT, flat(AylaOutlines.FOG_LENS), 3, LAMP_REFLECTOR) }
        both { area(From.FRONT, ellipse(0.722, 0.408, 0.012, 0.017), 4, LAMP_LENS) }
        both { for (k in -1..1) line(From.FRONT, 0.002, 5, LAMP_LENS, "${0.722 + 0.010 * k},0.379 ${0.722 + 0.010 * k},0.436") }
        both { area(From.FRONT, flat(AylaOutlines.DAYLIGHT_FRAME), 2, TRIM) }
        both { area(From.FRONT, flat(AylaOutlines.DAYLIGHT), 3, LED) }
        // Dark stripe in the lip, fuller in the middle.
        area(From.FRONT, whole(AylaOutlines.LIP_STRIPE), 0, TRIM)

        // Gap around the bonnet: along grille and lamps, then up to the windscreen.
        both { strip(From.TOP, stroke(flat(HOOD.substringAfter("* "), From.TOP, closed = false), 0.0065), 0, GAP) }
    }

    /** Along the lamp as in [AylaOutlines.HOOD], then straight to the corner of the windscreen; that part measured after [fitted]. */
    private val HOOD = AylaOutlines.HOOD.split(" ").takeWhile { !it.startsWith("0.697") }.joinToString(" ") + " " +
        listOf(V3(0.690, 0.457, 0.904), V3(0.686, 0.600, 0.945), V3(0.681, 0.720, 0.972), V3(0.676, 0.800, 0.989), V3(0.664, 0.832, 1.002), V3(0.645, 0.850, 1.01))
            .joinToString(" ") { t -> (0 until 12).fold(t) { p, _ -> p + (t - fitted(p)) }.let { "${it.x},${it.y},${it.z}" } }

    private fun ring(u: Double, v: Double, ru: Double, rv: Double, width: Double) = stroke(ellipse(u, v, ru, rv, 48).let { it + it.first() }, width)

    /** A flat board in front of the body. */
    private fun Part.plate(from: From, z: Double) {
        val out = if (from === From.FRONT) -1.0 else 1.0
        val q = if (from === From.FRONT) 0.036 else 3.676
        fun box(u0: Double, v0: Double, u1: Double, v1: Double, lift: Double, m: AylaMaterial) {
            val n = V3(0.0, out, 0.0)
            fun corner(u: Double, v: Double) = vertex(V3(u, q + out * lift, z + v), n, m.ordinal)
            quad(corner(u0, v0), corner(u1, v0), corner(u1, v1), corner(u0, v1))
        }
        box(-0.224, -0.074, 0.224, 0.074, 0.0, TRIM)
        // Its edges.
        for ((a, b) in listOf(-0.224 to -0.074, 0.224 to -0.074, 0.224 to 0.074, -0.224 to 0.074).let { it.zip(it.drop(1) + it.first()) }) {
            val n = V3(-(b.second - a.second), 0.0, b.first - a.first).normalized() * -1.0
            fun edge(p: Pair<Double, Double>, depth: Double) = vertex(V3(p.first, q - out * depth, z + p.second), n, TRIM.ordinal)
            quad(edge(a, 0.0), edge(b, 0.0), edge(b, 0.030), edge(a, 0.030))
        }
        box(-0.215, -0.066, 0.215, 0.066, 0.002, PLATE)
        for (v in listOf(-0.060, 0.057)) box(-0.209, v, 0.209, v + 0.003, 0.004, PLATE_TEXT)
        for (u in listOf(-0.209, 0.206)) box(u, -0.060, u + 0.003, 0.060, 0.004, PLATE_TEXT)
    }

    private fun Part.rear() {
        // Tail gate.
        strip(From.REAR, stroke(GATE, 0.0065), 0, GAP)
        val edge = From.corner(rear = true, deg = 36.0, down = 6.0)
        both { strip(edge, stroke(flat("0.575,3.200,1.425 0.605,3.300,1.330 0.632,3.390,1.220 0.647,3.455,1.120 0.652,3.505,1.045", edge, false), 0.0055), 0, GAP) }
        // The maker's badge: a slanted D in an oval ring.
        strip(From.REAR, ring(0.0, 0.893, 0.058, 0.0375, 0.008), 2, SILVER)
        for (t in listOf(AylaOutlines.D_TOP, AylaOutlines.D_BOTTOM, AylaOutlines.D_BLADE)) area(From.REAR, flat(t), 2, SILVER)
        area(From.REAR, ellipse(0.0, 0.771, 0.013), 1, CHROME)
        area(From.REAR, ellipse(0.0, 0.771, 0.007), 2, PIANO)
        letters(0.318, 0.742, 0.034, "AYLA")
        letters(0.371, 0.707, 0.021, "1.2")
        area(From.REAR, curve("0.428,0.705* 0.479,0.705* 0.479,0.730* 0.428,0.730*", true), 1, SILVER)
        letters(0.445, 0.709, 0.017, "R", PIANO)
        letters(-0.476, 0.750, 0.022, "ASTRA")
        area(From.REAR, curve("-0.477,0.719* -0.358,0.719* -0.358,0.742* -0.477,0.742*", true), 1, SILVER)
        letters(-0.466, 0.724, 0.013, "DAIHATSU", PIANO)

        // Bumper.
        area(From.REAR, NUMBER, 0, TRIM)
        plate(From.REAR, 0.449)
        both { area(From.REAR, ellipse(0.275, 0.553, 0.011), 1, PIANO) }
        both {
            // The two arms and what joins them, each on its own: cutting the whole shape into cells leaves slivers.
            for (t in listOf(
                "0.680,0.516* 0.491,0.515* 0.509,0.481* 0.649,0.485* 0.683,0.480*",
                "0.680,0.516* 0.640,0.515* 0.640,0.4848* 0.649,0.485 0.665,0.476 0.668,0.437 0.661,0.4193 0.645,0.4137 0.640,0.4134* 0.640,0.374* 0.662,0.377 0.678,0.391 0.683,0.426 0.683,0.477",
                "0.676,0.400* 0.645,0.4137* 0.552,0.4083* 0.578,0.364* 0.662,0.377*",
            )) area(From.REAR, curve(t, true), 1, TRIM)
            area(From.REAR, flat(AylaOutlines.REFLECTOR, From.REAR), 1, TAIL_RED)
        }
        // High brake light in the edge of the spoiler.
        area(From.REAR, curve("-0.120,1.447* 0.120,1.447* 0.114,1.424* -0.114,1.424*", true), 1, TAIL_RED)
        for (i in 0 until 6) area(From.REAR, ellipse(-0.090 + 0.036 * i, 1.4355, 0.0105, 0.007, 12), 2, TAIL_GLOW)
        exhaust()
    }

    private fun Part.exhaust() {
        val n = 24
        val rows = listOf(Triple(0.030, 3.40, CHROME), Triple(0.030, 3.600, CHROME), Triple(0.026, 3.605, CHROME), Triple(0.025, 3.52, WELL), Triple(0.0, 3.52, WELL))
        val ids = rows.map { (r, q, m) ->
            IntArray(n) { i ->
                val a = 2 * PI * i / n
                val d = V3(cos(a), 0.0, sin(a))
                vertex(V3(0.435 + r * d.x, q, 0.228 + r * d.z), if (m == CHROME) d else V3(0.0, 1.0, 0.0), m.ordinal, if (m == CHROME) 0.6 else 0.3)
            }
        }
        for (k in 0 until rows.size - 1) for (i in 0 until n) quad(ids[k][i], ids[k][(i + 1) % n], ids[k + 1][(i + 1) % n], ids[k + 1][i])
    }

    /** Badges facing backwards: real chrome would mirror the dark road there and be lost on the paint. */
    private val SILVER = LAMP_REFLECTOR

    /** Badge letters made of strokes; [u] is the left end as seen from behind, where x grows to the right. */
    private fun Part.letters(u: Double, z: Double, h: Double, text: String, m: AylaMaterial = SILVER) {
        var at = u
        for (c in text) {
            val (width, strokes) = LETTERS.getValue(c)
            for (s in strokes.split(";")) {
                val p = curve(s, false).map { Point(at + (it.u + 0.18 * it.v) * h, z + it.v * h) }
                strip(From.REAR, stroke(p, h * 0.17), if (m == SILVER) 2 else 3, m)
            }
            at += (width + 0.32) * h
        }
    }

    private val LETTERS = mapOf(
        'A' to (0.95 to "0,0* 0.5,1*;0.5,1* 0.95,0*;0.2,0.33* 0.78,0.33*"),
        'Y' to (0.90 to "0,1* 0.45,0.45*;0.90,1* 0.45,0.45*;0.45,0.45* 0.45,0*"),
        'L' to (0.70 to "0.05,1* 0.05,0.08*;0,0.08* 0.70,0.08*"),
        'S' to (0.70 to "0.62,0.85 0.35,0.96 0.10,0.80 0.35,0.52 0.60,0.25 0.35,0.05 0.05,0.18"),
        'T' to (0.75 to "0,0.92* 0.75,0.92*;0.375,0.92* 0.375,0*"),
        'D' to (0.72 to "0.08,0.08* 0.08,0.92* 0.40,0.90 0.66,0.50 0.40,0.10 0.08,0.08*"),
        'I' to (0.18 to "0.09,0* 0.09,1*"),
        'H' to (0.72 to "0.08,0* 0.08,1*;0.64,0* 0.64,1*;0.08,0.5* 0.64,0.5*"),
        'U' to (0.72 to "0.08,1* 0.08,0.30 0.36,0.06 0.64,0.30 0.64,1*"),
        '1' to (0.35 to "0.25,0* 0.25,1*;0.25,1* 0.0,0.8*"),
        '.' to (0.18 to "0.02,0.06* 0.18,0.06*"),
        '2' to (0.70 to "0.02,0.75 0.30,0.95 0.62,0.75 0.40,0.40 0.05,0.08*;0.02,0.08* 0.70,0.08*"),
        'R' to (0.70 to "0.05,0* 0.05,1*;0.05,0.92* 0.50,0.90 0.62,0.70 0.50,0.48 0.05,0.48*;0.35,0.48* 0.68,0*"),
    )

    /** Lower edge of the tail gate from lamp to lamp. */
    private val GATE = whole(AylaOutlines.GATE.split(" ").reversed().joinToString(" "), From.REAR, closed = false)

    private val DOOR_FRONT = curve(
        "1.189,0.905 1.181,0.70 1.183,0.42 1.197,0.345 1.247,0.312* 2.279,0.332* 2.269,0.60 2.237,0.90 2.222,1.03*", false,
    )
    private val DOOR_REAR = curve("2.279,0.332* 2.700,0.342 2.775,0.375 2.875,0.520 3.020,0.700 3.167,0.880 3.212,1.030 3.197,1.180 3.132,1.330 3.067,1.405", false)

    private fun Part.sides() {
        for (axle in doubleArrayOf(FRONT_AXLE, REAR_AXLE)) {
            // Rolled edge of the wheel arch; hides where the skin turns into the well.
            val low = if (axle == FRONT_AXLE) -0.095 to 1.10 else -0.04 to 1.06
            fun edge(r: Double) = List(61) { val a = PI * (low.first + (low.second - low.first) * it / 60); Point(axle + r * cos(a), RADIUS + r * sin(a)) }
            both { area(From.RIGHT, edge(ARCH + 0.008) + edge(ARCH + 0.0015).reversed(), 0, TRIM) }
        }
        both { strip(From.RIGHT, stroke(DOOR_FRONT, 0.0065), 1, GAP) }
        both { strip(From.RIGHT, stroke(DOOR_REAR, 0.0065), 1, GAP) }
        both { line(From.RIGHT, 0.004, 0, GAP, "1.10,0.279 2.83,0.279") }
        // Front bumper and wing.
        both { line(From.RIGHT, 0.0055, 0, GAP, "0.364,0.718 0.435,0.679 0.500,0.612 0.523,0.575") }
        both { line(From.RIGHT, 0.004, 0, GAP, "0.290,0.362 0.392,0.362") }
        for ((q, z) in HANDLES) both { strip(From.RIGHT, panel(q - 0.080, z - 0.032, q + 0.080, z + 0.030, 0.020, 0.08).let { stroke(it + it.first(), 0.0035) }, 1, GAP) }
        // Fuel flap, on the left only.
        val v = at.size
        val f = faces.size
        strip(From.RIGHT, panel(3.272, 0.785, 3.430, 0.930, 0.022).let { stroke(it + it.first(), 0.0045) }, 1, GAP)
        for (i in v until at.size) { at[i] = at[i].let { V3(-it.x, it.y, it.z) }; normal[i] = normal[i].let { V3(-it.x, it.y, it.z) } }
        check(f < faces.size)
    }

    private fun Part.mirrors() = both {
        mirror.skin(this, V3(0.68, 1.17, 0.93), V3(1.04, 1.43, 1.15), 0.009) { p, n ->
            when {
                p.z < 0.998 + 0.05 * (p.x - 0.878) -> TRIM
                n.y > 0.80 && abs(p.x - 0.878) < 0.092 && abs(p.z - 1.053) < 0.058 -> GLASS
                else -> PAINT
            }.ordinal
        }
    }

    // ---- lamps ----------------------------------------------------------------------------------------------------------

    private fun Part.headLamps() = both {
        val c = From.corner(rear = false, deg = 40.0, down = 22.0)
        fun lens(text: String, level: Int, m: AylaMaterial) = area(c, flat(text, c), level, m)
        lens(AylaOutlines.LAMP, 0, PIANO)
        lens(AylaOutlines.LAMP_INSIDE_AREA, 1, LAMP_LENS)
        lens(AylaOutlines.LAMP_OUTER, 2, LAMP_REFLECTOR)
        // Reflector next to the grille, the projector in its dark surround outside.
        lens(AylaOutlines.BOWL, 2, LAMP_REFLECTOR)
        lens(AylaOutlines.BOWL_INSIDE, 3, LAMP_LENS)
        strip(c, stroke(flat(AylaOutlines.BOWL_SLOT, c, false), 0.010, 0.006), 4, LAMP_REFLECTOR)
        lens(AylaOutlines.SHADE, 2, LAMP_INSIDE)
        strip(c, stroke(flat(AylaOutlines.LAMP_RIB, c, false), 0.007, 0.010), 3, LAMP_REFLECTOR)
        lens(AylaOutlines.SPARKLE, 3, LAMP_REFLECTOR)
        lens(AylaOutlines.PROJECTOR_RING, 4, CHROME)
        lens(AylaOutlines.PROJECTOR, 5, GLASS)
        lens(AylaOutlines.PROJECTOR_SPARK, 6, LAMP_REFLECTOR)
        // Turn signal behind clear, fluted glass.
        lens(AylaOutlines.TURN_SIGNAL, 1, INDICATOR_RIGHT)
        for (k in 0..12) {
            val x = 0.575 + 0.013 * k
            strip(From.FRONT, stroke(listOf(Point(x, maxOf(0.643 + 0.40 * (x - 0.621), 0.643 + 0.40 * (0.621 - x))), Point(x, 0.690 + 0.14 * (x - 0.557))), 0.0022), 2, LAMP_INSIDE)
        }
        strip(c, stroke(flat(AylaOutlines.LIGHT_GUIDE, c, false), 0.014, 0.009), 4, LED)
        // Repeater in the mirror.
        mirror.decal(this, From.FRONT, curve("0.815,1.012 0.90,1.010 0.985,1.016* 0.985,1.027* 0.90,1.022 0.815,1.022", true), 1, INDICATOR_RIGHT.ordinal, 0.012)
        mirror.decal(this, From.RIGHT, curve("1.205,1.016* 1.265,1.018* 1.265,1.028* 1.205,1.027*", true), 1, INDICATOR_RIGHT.ordinal, 0.012)
    }

    private fun Part.tailLamps() = both {
        val c = From.corner(rear = true, deg = 36.0, down = 6.0)
        fun lens(text: String, level: Int, m: AylaMaterial) = area(c, flat(text, c), level, m)
        // On the body the tall outer half, with a light guide in the shape of an L; below it the clear part.
        lens(AylaOutlines.TAIL_OUTER, 0, TAIL_DARK)
        lens(AylaOutlines.TAIL_OUTER_RED, 1, TAIL_RED)
        for (t in listOf(AylaOutlines.TAIL_MARK1, AylaOutlines.TAIL_MARK2)) strip(c, stroke(flat(t, c, false), 0.007), 2, TAIL_DARK)
        lens(AylaOutlines.TAIL_L, 2, TAIL_GLOW)
        lens(AylaOutlines.TAIL_CLEAR, 0, REVERSE)
        lens(AylaOutlines.TAIL_CLEAR_AMBER, 1, INDICATOR_RIGHT)
        for (k in 0..4) strip(From.REAR, stroke(listOf(Point(0.540 + 0.024 * k, 0.742 + 0.006 * k), Point(0.540 + 0.024 * k, 0.808)), 0.0022), 2, LAMP_REFLECTOR)
        // On the tail gate the pointed inner half.
        lens(AylaOutlines.TAIL_INNER, 0, TAIL_DARK)
        lens(AylaOutlines.TAIL_INNER_RED, 1, TAIL_RED)
        strip(c, stroke(flat(AylaOutlines.TAIL_INNER_MARK, c, false), 0.006), 1, TAIL_RED)
        strip(c, stroke(flat(AylaOutlines.TAIL_SEAM, c, false), 0.006), 7, GAP)
    }

    // ---- wheels ---------------------------------------------------------------------------------------------------------

    /** Around its own centre: x outwards, y backwards, z up; for the right side of the car. */
    private fun wheel(): Part {
        val w = Part("wheel")
        val n = 72
        fun revolve(profile: List<Pair<Double, Double>>, m: AylaMaterial, smooth: Boolean = true, light: (Double) -> Double = { 1.0 }) {
            fun ring(r: Double, x: Double, nr: Double, nx: Double) = IntArray(n) { i ->
                val a = 2 * PI * i / n
                w.vertex(V3(x, r * cos(a), r * sin(a)), V3(nx, nr * cos(a), nr * sin(a)).normalized(), m.ordinal, light(r))
            }
            fun side(i: Int): Pair<Double, Double> {
                val (r0, x0) = profile[i]
                val (r1, x1) = profile[i + 1]
                val l = hypot(r1 - r0, x1 - x0)
                return (x0 - x1) / l to (r1 - r0) / l
            }
            fun join(a: IntArray, b: IntArray) { for (i in 0 until n) w.quad(a[i], a[(i + 1) % n], b[(i + 1) % n], b[i]) }
            if (smooth) {
                val rings = profile.indices.map { i ->
                    val s = listOfNotNull(if (i > 0) side(i - 1) else null, if (i < profile.size - 1) side(i) else null)
                    ring(profile[i].first, profile[i].second, s.sumOf { it.first }, s.sumOf { it.second })
                }
                for (i in 0 until rings.size - 1) join(rings[i], rings[i + 1])
            } else for (i in 0 until profile.size - 1) side(i).let { (nr, nx) ->
                join(ring(profile[i].first, profile[i].second, nr, nx), ring(profile[i + 1].first, profile[i + 1].second, nr, nx))
            }
        }
        // From the rim outwards, over the tread to the inside; the sign makes the normals point out of the rubber.
        revolve(listOf(0.198 to 0.074, 0.206 to 0.083, 0.225 to 0.089, 0.250 to 0.090, 0.268 to 0.086, 0.281 to 0.076, 0.289 to 0.062, 0.292 to 0.045, 0.292 to -0.050, 0.285 to -0.075, 0.250 to -0.088).map { it }, TYRE)
        revolve(listOf(0.262 to 0.0885, 0.258 to 0.0905, 0.254 to 0.0905, 0.250 to 0.0905), TYRE)
        for (x in listOf(-0.028, 0.0, 0.028)) revolve(listOf(0.2925 to x + 0.004, 0.2925 to x - 0.004), GAP)
        revolve(listOf(0.181 to 0.062, 0.183 to 0.071, 0.190 to 0.073, 0.199 to 0.0745, 0.202 to 0.072), ALLOY)
        revolve(listOf(0.170 to -0.02, 0.178 to 0.030, 0.184 to 0.067), ALLOY_BLACK) { 0.55 }
        revolve(listOf(0.0 to -0.022, 0.172 to -0.022), WELL)
        revolve(listOf(0.055 to 0.000, 0.118 to 0.000), BRAKE) { 0.6 }

        // Eight blades with a machined face that widen into the rim: four from the hub, between them four that start as points.
        val steps = 22
        for (b in 0 until 8) {
            val long = b % 2 == 0
            val r0 = if (long) 0.030 else 0.070
            fun at(t: Double, offset: Double, depth: Double): V3 {
                val r = r0 + (0.186 - r0) * t
                val lag = if (long) 0.62 * (1 - t).pow(2.4) else 0.20 * (1 - t)
                val a = 2 * PI * b / 8 - lag + offset / r
                return V3(0.0715 - 0.006 * sin(PI * t) - depth, r * cos(a), r * sin(a))
            }
            fun wide(t: Double) = if (long) 0.0105 + 0.0125 * t * t + 0.024 * t.pow(9.0) else 0.0025 + 0.0185 * t + 0.024 * t.pow(9.0)
            fun strip(left: (Double) -> Pair<Double, Double>, right: (Double) -> Pair<Double, Double>, m: AylaMaterial) {
                var last: Pair<Int, Int>? = null
                for (k in 0..steps) {
                    val t = k.toDouble() / steps
                    val l = at(t, left(t).first, left(t).second)
                    val r = at(t, right(t).first, right(t).second)
                    val along = at(t + 0.02, left(t).first, left(t).second) - at(t - 0.02, left(t).first, left(t).second)
                    var normal = along.cross(r - l).normalized()
                    if (normal.x < 0) normal = normal * -1.0
                    val now = w.vertex(l, normal, m.ordinal) to w.vertex(r, normal, m.ordinal)
                    last?.let { w.quad(it.first, it.second, now.second, now.first) }
                    last = now
                }
            }
            strip({ -wide(it) to 0.0 }, { wide(it) to 0.0015 }, ALLOY)
            strip({ wide(it) to 0.0018 }, { wide(it) + 0.004 to 0.030 }, ALLOY_BLACK)
            strip({ -wide(it) to 0.0003 }, { -wide(it) - 0.004 to 0.030 }, ALLOY_BLACK)
        }
        revolve(listOf(0.030 to 0.0690, 0.060 to 0.0600, 0.066 to 0.040), ALLOY_BLACK)
        for (k in 0 until 4) {
            val a = 2 * PI * (k + 0.28) / 4
            val c = V3(0.076, 0.050 * cos(a), 0.050 * sin(a))
            val rim = IntArray(12) { val e = 2 * PI * it / 12; w.vertex(c + V3(-0.010, 0.0095 * cos(e), 0.0095 * sin(e)), V3(0.3, cos(e), sin(e)).normalized(), CHROME.ordinal) }
            val mid = w.vertex(c, V3(1.0, 0.0, 0.0), CHROME.ordinal)
            for (i in 0 until 12) w.faces += intArrayOf(mid, rim[i], rim[(i + 1) % 12])
        }
        revolve(listOf(0.0 to 0.0790, 0.022 to 0.0780, 0.028 to 0.0720), ALLOY)
        return w
    }

    // ---- what opens -----------------------------------------------------------------------------------------------------

    /**
     * Doors, tail gate and bonnet as separate leaves, and for each the dark opening it leaves. The side ones are for the
     * right; the app mirrors and turns them.
     */
    private fun doors(): List<Part> {
        fun leaf(name: String, from: From, outline: List<Point>, panes: List<List<Point>>, inwards: V3): Part {
            val p = Part(name)
            p.area(from, outline, 0, PAINT)
            for (g in panes) p.area(from, g, 2, GLASS)
            // The inside, a little deeper, and a rim that catches the eye.
            val inner = Part("")
            body.decal(inner, from, outline, 0, TRIM.ordinal, 0.05)
            for (g in panes) body.decal(inner, from, g, -1, GLASS.ordinal, 0.05)
            val base = p.at.size
            for (i in inner.at.indices) p.vertex(inner.at[i] + inwards * 0.035, inner.normal[i] * -1.0, inner.material[i])
            for (f in inner.faces) p.faces += intArrayOf(f[0] + base, f[1] + base, f[2] + base)
            var last: Pair<Int, Int>? = null
            for (o in outline + outline.first()) {
                val s = body.hit(from, o.u, o.v) ?: run { last = null; null } ?: continue
                val n = body.normal(s)
                val now = p.vertex(s + n * 0.004, n, ALERT.ordinal) to p.vertex(s + inwards * 0.037, n, ALERT.ordinal)
                last?.let { p.quad(it.first, it.second, now.second, now.first) }
                last = now
            }
            return p
        }
        fun opening(name: String, from: From, outline: List<Point>) = Part(name).also { it.area(from, outline, 8, WELL) }

        val front = DOOR_FRONT.dropLast(1) + curve("2.222,1.03* 2.217,1.425* 2.067,1.425 1.847,1.390 1.597,1.300 1.377,1.165 1.247,1.060 1.189,0.98*", false)
        val rear = DOOR_REAR.dropLast(1) + curve("3.067,1.390 2.977,1.400 2.827,1.415 2.447,1.428 2.225,1.428* 2.230,1.03 2.245,0.90 2.277,0.60 2.287,0.333*", false).dropLast(1)
        val gate = GATE + curve("0.585,1.02* 0.625,1.12 0.60,1.25 0.55,1.335* -0.55,1.335* -0.60,1.25 -0.625,1.12 -0.585,1.02*", false)
        val hood = whole(HOOD + " 0.350,0.910,1.030 0.000,0.895,1.030", From.TOP)
        val left = V3(-1.0, 0.0, 0.0)
        return listOf(
            leaf("doorFront", From.RIGHT, front, listOf(FRONT_GLASS), left), opening("openFront", From.RIGHT, front),
            leaf("doorRear", From.RIGHT, rear, listOf(REAR_GLASS), left), opening("openRear", From.RIGHT, rear),
            leaf("gate", From.REAR, gate, listOf(BACK_GLASS), V3(0.0, -1.0, 0.0)), opening("openGate", From.REAR, gate),
            leaf("hood", From.TOP, hood, emptyList(), V3(0.0, 0.0, -1.0)), opening("openHood", From.TOP, hood),
        )
    }
}
