package com.viewer360.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Daihatsu Ayla 1.2 R, 2017. Own model, measured from photographs.
 *
 * The body is an implicit surface in metres on the real car: x to the right, q backwards from the front bumper,
 * z up. Everything painted onto it (glass, lamps, grille, panel gaps) is a flat outline seen from one side that is
 * projected onto that surface. The result is stretched to the dimensions the calibration was made with.
 */
internal class AylaMesh(private val car: CarDimensions, private val paint: Rgba, private val opacity: Float) {
    private val b = ColorMeshBuilder()

    /** Panel gaps and creases. */
    private val GAP = paint.shaded(0.13)
    private val SHADE = paint.shaded(0.52)

    // ---- shape ---------------------------------------------------------------------------------------------------

    /** Smooth curve through the given points (monotone cubic), constant beyond the ends. */
    private class Curve(vararg p: Double) {
        private val n = p.size / 2
        private val x = DoubleArray(n) { p[2 * it] }
        private val y = DoubleArray(n) { p[2 * it + 1] }
        private val m = DoubleArray(n)

        init {
            val d = DoubleArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
            m[0] = d[0]
            m[n - 1] = d[n - 2]
            for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0) 0.0 else 2 * d[i - 1] * d[i] / (d[i - 1] + d[i])
        }

        operator fun invoke(v: Double): Double {
            if (v <= x[0]) return y[0]
            if (v >= x[n - 1]) return y[n - 1]
            var i = 0
            while (v > x[i + 1]) i++
            val h = x[i + 1] - x[i]
            val t = (v - x[i]) / h
            val u = 1 - t
            return u * u * ((1 + 2 * t) * y[i] + t * h * m[i]) + t * t * ((3 - 2 * t) * y[i + 1] - u * h * m[i + 1])
        }
    }

    private fun smoothMax(a: Double, c: Double, k: Double): Double {
        val h = maxOf(k - abs(a - c), 0.0) / k
        return maxOf(a, c) + h * h * k * 0.25
    }

    private fun smoothMin(a: Double, c: Double, k: Double) = -smoothMax(-a, -c, k)

    /** Negative inside the body, roughly the distance in metres near its surface. */
    private fun field(px: Double, q: Double, z: Double): Double {
        val x = abs(px)
        val r = x / HALF_WIDTH
        val r2 = r * r

        var lower = x - SIDE(z)
        lower = smoothMax(lower, (NOSE(z) + 0.42 * r2 * r2 - q) * 0.9, 0.09)
        lower = smoothMax(lower, (q - TAIL(z) + 0.24 * r2 * r2 * r2) * 0.9, 0.09)
        lower = smoothMax(lower, z - DECK(q) + 0.10 * r2, 0.07)
        lower = smoothMax(lower, BOTTOM - z, 0.05)

        val c = x / 0.7
        var cabin = (x - CABIN(z) + 0.045 * square(maxOf(0.0, q - 2.2))) * 0.95
        cabin = smoothMax(cabin, (0.93 + (z - 1.0) * 1.40 + 0.20 * c * c - q) * 0.58, 0.07)
        cabin = smoothMax(cabin, (q - 3.43 + (z - 1.05) * 0.60 + 0.12 * c * c * c) * 0.85, 0.07)
        cabin = smoothMax(cabin, z - ROOF(q) + 0.06 * c * c, 0.08)
        cabin = smoothMax(cabin, 0.85 - z, 0.05)
        val well = minOf(x - WELL_INSIDE, ARCH - toAxle(q, z))
        return smoothMax(smoothMin(lower, cabin, 0.05), well, 0.01)
    }

    private fun toAxle(q: Double, z: Double) = hypot(q - if (q < LENGTH / 2) FRONT_AXLE else REAR_AXLE, z - RADIUS)

    private fun square(v: Double) = v * v

    /** Unnormalised gradient. */
    private fun gradient(p: V3): V3 {
        val e = 0.004
        return V3(
            field(p.x + e, p.y, p.z) - field(p.x - e, p.y, p.z),
            field(p.x, p.y + e, p.z) - field(p.x, p.y - e, p.z),
            field(p.x, p.y, p.z + e) - field(p.x, p.y, p.z - e),
        ) * (0.5 / e)
    }

    // ---- to the configured car -------------------------------------------------------------------------------------

    private val sx = car.halfWidth / HALF_WIDTH
    private val sz = car.height / HEIGHT
    private val stations = doubleArrayOf(0.0, FRONT_AXLE, REAR_AXLE, LENGTH)
    private val targets = doubleArrayOf(car.halfLength, car.frontAxleY, car.rearAxleY, -car.halfLength)

    /** Keeps the wheels in their arches when the configured proportions differ from the real ones. */
    private fun lengthwise(q: Double): Double {
        val i = if (q < FRONT_AXLE) 0 else if (q < REAR_AXLE) 1 else 2
        return targets[i] + (q - stations[i]) * (targets[i + 1] - targets[i]) / (stations[i + 1] - stations[i])
    }

    private fun place(p: V3) = V3(p.x * sx, lengthwise(p.y), p.z * sz)

    // ---- light, baked into the colours -------------------------------------------------------------------------------

    /** [n] in body coordinates. Metallic paint: strong falloff towards the edges plus a broad and a narrow highlight. */
    private fun lacquer(c: Rgba, n: V3, gloss: Double = 1.0): Rgba {
        val d = maxOf(0.0, n.dot(SUN))
        // The flanks mirror the horizon: brightest where they lean slightly upwards, dark where they turn to the road.
        val horizon = exp(-square((n.z - 0.12) / 0.16))
        val k = 0.50 + 0.36 * d + 0.12 * n.z + 0.16 * horizon
        val sheen = gloss * (0.05 * horizon + 0.05 * d.pow(4) + 0.22 * d.pow(70))
        fun ch(v: Float) = (v * k + sheen).toFloat().coerceIn(0f, 1f)
        return Rgba(ch(c.r), ch(c.g), ch(c.b), opacity)
    }

    private fun glass(n: V3): Rgba {
        val sky = 0.5 + 0.5 * n.z
        val k = 0.05 + 0.13 * sky * sky + 0.35 * maxOf(0.0, n.dot(SUN)).pow(40)
        return Rgba((k * 0.85).toFloat(), (k * 0.97).toFloat(), (k * 1.12).toFloat(), maxOf(opacity, 0.6f))
    }

    private fun matt(c: Rgba, n: V3) = c.shaded(0.65 + 0.35 * maxOf(0.0, n.dot(SUN))).alpha(opacity)

    // ---- body ---------------------------------------------------------------------------------------------------------

    /** Surface nets: one vertex per grid cell the surface passes through, then moved exactly onto the surface. */
    private fun skin() {
        val nx = ceil(0.88 / CELL).toInt()
        val ny = ceil((LENGTH + 0.2) / CELL).toInt()
        val nz = ceil((HEIGHT + 0.1) / CELL).toInt()
        val q0 = -0.1
        val z0 = 0.08
        // Symmetric, so one half is enough.
        val values = FloatArray((nx + 1) * (ny + 1) * (nz + 1))
        fun at(i: Int, j: Int, k: Int) = (abs(i) * (ny + 1) + j) * (nz + 1) + k
        for (i in 0..nx) for (j in 0..ny) for (k in 0..nz) values[at(i, j, k)] = field(i * CELL, q0 + j * CELL, z0 + k * CELL).toFloat()

        val width = 2 * nx
        val index = IntArray(width * ny * nz) { -1 }
        fun cell(i: Int, j: Int, k: Int) = ((i + nx) * ny + j) * nz + k
        for (i in -nx until nx) for (j in 0 until ny) for (k in 0 until nz) {
            if (abs(values[at(i, j, k)]) > 4 * CELL) continue // nowhere near the surface
            var x = 0.0
            var y = 0.0
            var z = 0.0
            var n = 0
            for (e in EDGES) {
                val v0 = values[at(i + e[0], j + e[1], k + e[2])]
                val v1 = values[at(i + e[3], j + e[4], k + e[5])]
                if ((v0 < 0) == (v1 < 0)) continue
                val t = (v0 / (v0 - v1)).toDouble()
                x += e[0] + t * (e[3] - e[0])
                y += e[1] + t * (e[4] - e[1])
                z += e[2] + t * (e[5] - e[2])
                n++
            }
            if (n == 0) continue
            var p = V3((i + x / n) * CELL, q0 + (j + y / n) * CELL, z0 + (k + z / n) * CELL)
            var g = gradient(p)
            repeat(2) {
                p -= g * (field(p.x, p.y, p.z) / g.dot(g))
                g = gradient(p)
            }
            val normal = g.normalized()
            // In the wheel wells the surface faces the axle or lies on their inner wall.
            val well = toAxle(p.y, p.z) < ARCH + 0.004 && abs(p.x) > WELL_INSIDE - 0.02
            index[cell(i, j, k)] = b.vertex(
                place(p),
                if (well) WELL.alpha(opacity) else if (p.z < 0.21 && normal.z < -0.3) matt(TRIM, normal) else lacquer(paint, normal),
            )
        }
        fun quad(a: Int, c: Int, d: Int, e: Int) {
            b.face(index[a], index[c], index[d])
            b.face(index[a], index[d], index[e])
        }
        for (i in -nx + 1 until nx) for (j in 1 until ny) for (k in 1 until nz) {
            val inside = values[at(i, j, k)] < 0
            if (inside != values[at(i + 1, j, k)] < 0) quad(cell(i, j - 1, k - 1), cell(i, j, k - 1), cell(i, j, k), cell(i, j - 1, k))
            if (inside != values[at(i, j + 1, k)] < 0) quad(cell(i - 1, j, k - 1), cell(i, j, k - 1), cell(i, j, k), cell(i - 1, j, k))
            if (inside != values[at(i, j, k + 1)] < 0) quad(cell(i - 1, j - 1, k), cell(i, j - 1, k), cell(i, j, k), cell(i - 1, j, k))
        }
    }

    // ---- painting onto the body -----------------------------------------------------------------------------------------

    /** Where an outline is drawn. The first coordinate is q from the side, x otherwise; the second z, or q from above. */
    enum class From { LEFT, RIGHT, FRONT, REAR, TOP }

    /** Walks towards the car in steps as long as the distance to the surface allows. */
    private fun hit(from: From, u: Double, v: Double): V3? {
        var x = u
        var q = v
        var z = v
        var t = 0.0
        while (t < 1.3) {
            when (from) {
                From.LEFT -> { x = t - 1.0; q = u }
                From.RIGHT -> { x = 1.0 - t; q = u }
                From.FRONT -> q = t - 0.1
                From.REAR -> q = LENGTH + 0.1 - t
                From.TOP -> z = HEIGHT + 0.1 - t
            }
            val f = field(x, q, z)
            if (f < 0.0004) return V3(x, q, z)
            t += maxOf(0.6 * f, 0.0003)
        }
        return null
    }

    /** [level] orders decals that overlap. */
    private fun decal(from: From, outline: DoubleArray, level: Int, colour: (V3) -> Rgba) {
        val pts = List(outline.size / 2) { doubleArrayOf(outline[2 * it], outline[2 * it + 1]) }
        val made = HashMap<Long, Int>()
        fun vertex(p: DoubleArray): Int = made.getOrPut(Math.round(p[0] * 20000) * 1000003L + Math.round(p[1] * 20000)) {
            val s = hit(from, p[0], p[1]) ?: return@getOrPut -1
            val n = gradient(s).normalized()
            b.vertex(place(s + n * (0.006 + 0.005 * level)), colour(n))
        }
        // Edges longer than the limit are halved on both of their sides, so no cracks appear.
        fun fill(p: DoubleArray, q: DoubleArray, r: DoubleArray) {
            val l = doubleArrayOf(hypot(p[0] - q[0], p[1] - q[1]), hypot(q[0] - r[0], q[1] - r[1]), hypot(r[0] - p[0], r[1] - p[1]))
            if (maxOf(l[0], l[1], l[2]) <= DECAL_EDGE) {
                val i = vertex(p)
                val j = vertex(q)
                val k = vertex(r)
                if (i >= 0 && j >= 0 && k >= 0) b.face(i, j, k)
                return
            }
            fun mid(a: DoubleArray, c: DoubleArray) = doubleArrayOf((a[0] + c[0]) / 2, (a[1] + c[1]) / 2)
            when {
                l[0] >= l[1] && l[0] >= l[2] -> mid(p, q).let { fill(p, it, r); fill(it, q, r) }
                l[1] >= l[2] -> mid(q, r).let { fill(p, q, it); fill(p, it, r) }
                else -> mid(r, p).let { fill(p, q, it); fill(it, q, r) }
            }
        }
        for ((i, j, k) in triangulate(pts)) fill(pts[i], pts[j], pts[k])
    }

    /** Ear clipping; the outlines are small and simple. */
    private fun triangulate(p: List<DoubleArray>): List<Triple<Int, Int, Int>> {
        fun cross(a: DoubleArray, c: DoubleArray, d: DoubleArray) = (c[0] - a[0]) * (d[1] - a[1]) - (c[1] - a[1]) * (d[0] - a[0])
        val area = p.indices.sumOf { i -> val a = p[i]; val c = p[(i + 1) % p.size]; a[0] * c[1] - a[1] * c[0] }
        val left = (if (area > 0) p.indices else p.indices.reversed()).toMutableList()
        val out = ArrayList<Triple<Int, Int, Int>>()
        while (left.size > 3) {
            val ear = left.indices.firstOrNull { n ->
                val i = left[(n + left.size - 1) % left.size]
                val j = left[n]
                val k = left[(n + 1) % left.size]
                cross(p[i], p[j], p[k]) > 0 && left.none { m ->
                    m != i && m != j && m != k && cross(p[i], p[j], p[m]) >= 0 && cross(p[j], p[k], p[m]) >= 0 && cross(p[k], p[i], p[m]) >= 0
                }
            } ?: 0
            out += Triple(left[(ear + left.size - 1) % left.size], left[ear], left[(ear + 1) % left.size])
            left.removeAt(ear)
        }
        out += Triple(left[0], left[1], left[2])
        return out
    }

    /** The same outline on both sides of the car. From front, rear and top the mirror image has negative x. */
    private fun both(from: From, outline: DoubleArray, level: Int, colour: (V3) -> Rgba) {
        if (from == From.RIGHT) {
            decal(From.RIGHT, outline, level, colour)
            decal(From.LEFT, outline, level, colour)
        } else {
            decal(from, outline, level, colour)
            decal(from, DoubleArray(outline.size) { if (it % 2 == 0) -outline[it] else outline[it] }, level, colour)
        }
    }

    /** Line of constant width through the given points. */
    private fun line(from: From, width: Double, level: Int, colour: Rgba, vararg p: Double, mirror: Boolean = true) {
        for (i in 0 until p.size / 2 - 1) {
            val dx = p[2 * i + 2] - p[2 * i]
            val dy = p[2 * i + 3] - p[2 * i + 1]
            val s = width / 2 / hypot(dx, dy)
            val o = doubleArrayOf(
                p[2 * i] - dy * s, p[2 * i + 1] + dx * s, p[2 * i] + dy * s, p[2 * i + 1] - dx * s,
                p[2 * i + 2] + dy * s, p[2 * i + 3] - dx * s, p[2 * i + 2] - dy * s, p[2 * i + 3] + dx * s,
            )
            if (mirror) both(from, o, level) { matt(colour, it) } else decal(from, o, level) { matt(colour, it) }
        }
    }

    private fun disc(from: From, u: Double, v: Double, r: Double, level: Int, mirror: Boolean = true, colour: (V3) -> Rgba) {
        val o = DoubleArray(24) { val a = 2 * PI * (it / 2) / 12; if (it % 2 == 0) u + r * cos(a) else v + r * sin(a) }
        if (mirror) both(from, o, level, colour) else decal(from, o, level, colour)
    }

    private fun d(vararg v: Double) = v

    /** Everything that does not depend on the vehicle signals. */
    fun body(): Mesh {
        skin()
        glazing()
        front()
        rear()
        sides()
        spoiler()
        return b.build()
    }

    private fun glazing() {
        // Windscreen: black border, then glass.
        fun screen(e: Double) = d(
            0.0, 0.985 + e, 0.35, 1.02 + e, 0.60 - e, 1.135 + e, 0.615 - e, 1.19 + e, 0.50 - e, 1.60 - e, 0.44 - e, 1.625 - e, 0.0, 1.575 - e,
            -0.44 + e, 1.625 - e, -0.50 + e, 1.60 - e, -0.615 + e, 1.19 + e, -0.60 + e, 1.135 + e, -0.35, 1.02 + e,
        )
        decal(From.TOP, screen(0.0), 0) { matt(BLACK, it) }
        decal(From.TOP, screen(0.03), 1, ::glass)

        // Side windows with the black rain guards above them.
        both(From.RIGHT, d(1.03, 0.90, 1.12, 0.885, 1.35, 0.905, 2.10, 1.015, 2.72, 1.105, 2.98, 1.17, 3.05, 1.235, 2.99, 1.395, 2.88, 1.425, 2.15, 1.445, 1.78, 1.415, 1.50, 1.30, 1.27, 1.125), 0) { matt(BLACK, it) }
        both(From.RIGHT, d(1.37, 0.945, 2.08, 1.045, 2.08, 1.375, 1.86, 1.365, 1.60, 1.265, 1.36, 1.115), 1, ::glass)
        both(From.RIGHT, d(2.24, 1.07, 2.70, 1.13, 2.70, 1.365, 2.24, 1.38), 1, ::glass)
        both(From.RIGHT, d(2.735, 1.14, 2.95, 1.19, 3.01, 1.24, 2.95, 1.345, 2.735, 1.36), 1, ::glass)

        fun back(e: Double) = d(
            -0.60 + e, 1.075 + e, -0.30, 1.045 + e, 0.30, 1.045 + e, 0.60 - e, 1.075 + e, 0.605 - e, 1.12 + e, 0.535 - e, 1.375 - e / 2,
            -0.535 + e, 1.375 - e / 2, -0.605 + e, 1.12 + e,
        )
        decal(From.REAR, back(0.0), 0) { matt(BLACK, it) }
        decal(From.REAR, back(0.045), 1, ::glass)
        line(From.REAR, 0.014, 2, CHROME, -0.58, 1.07, -0.30, 1.04, 0.30, 1.04, 0.58, 1.07, mirror = false)
        line(From.REAR, 0.022, 4, TRIM, -0.05, 1.03, -0.42, 1.115, mirror = false)
    }

    private fun front() {
        // Upper grille between the head lamps, the frame running down into the lower one.
        decal(From.FRONT, d(-0.43, 0.765, 0.0, 0.79, 0.43, 0.765, 0.45, 0.70, 0.36, 0.56, 0.40, 0.37, 0.33, 0.30, -0.33, 0.30, -0.40, 0.37, -0.36, 0.56, -0.45, 0.70), 0) { matt(BLACK, it) }
        for (z in listOf(0.655, 0.625, 0.595)) line(From.FRONT, 0.010, 1, SLAT, -0.36, z, 0.36, z, mirror = false)
        for (z in listOf(0.43, 0.39, 0.35)) line(From.FRONT, 0.010, 1, SLAT, -0.34, z, 0.34, z, mirror = false)
        line(From.FRONT, 0.018, 1, CHROME, 0.07, 0.715, 0.43, 0.71)
        // Chrome wings below the lamps.
        both(From.FRONT, d(0.46, 0.665, 0.43, 0.61, 0.33, 0.50, 0.17, 0.50, 0.17, 0.555, 0.31, 0.565), 2) { matt(CHROME, it) }
        disc(From.FRONT, 0.0, 0.72, 0.045, 2, mirror = false) { matt(CHROME, it) }
        disc(From.FRONT, 0.0, 0.72, 0.028, 3, mirror = false) { matt(SLAT, it) }
        // Number plate.
        decal(From.FRONT, d(-0.21, 0.455, 0.21, 0.455, 0.21, 0.57, -0.21, 0.57), 3) { matt(PLATE, it) }

        // Fog lamps in their dark corners, daytime running lights.
        both(From.FRONT, d(0.42, 0.33, 0.60, 0.34, 0.735, 0.37, 0.745, 0.44, 0.735, 0.50, 0.60, 0.475, 0.50, 0.40), 0) { matt(TRIM, it) }
        disc(From.FRONT, 0.655, 0.415, 0.035, 1) { matt(LAMP, it) }
        both(From.FRONT, d(0.22, 0.315, 0.34, 0.325, 0.34, 0.345, 0.22, 0.335), 2) { LAMP.alpha(opacity) }
        // Dark stripe above the front lip.
        line(From.FRONT, 0.020, 0, TRIM, 0.0, 0.245, 0.36, 0.245, 0.52, 0.262, 0.66, 0.245)
        // Bonnet.
        line(From.TOP, 0.009, 0, GAP, 0.0, 0.275, 0.25, 0.30, 0.44, 0.38, 0.545, 0.56, 0.60, 0.80, 0.62, 1.02)
        line(From.TOP, 0.012, 0, SHADE, 0.25, 0.36, 0.33, 0.60, 0.39, 0.93)
    }

    private fun rear() {
        // Tail gate and bumper.
        line(From.REAR, 0.009, 0, GAP, 0.0, 0.60, 0.40, 0.605, 0.50, 0.66, 0.56, 0.80, 0.60, 0.86)
        decal(From.REAR, d(-0.10, 0.895, 0.10, 0.895, 0.10, 0.90, -0.10, 0.90), 1) { matt(GAP, it) }
        disc(From.REAR, 0.0, 0.94, 0.042, 1, mirror = false) { matt(CHROME, it) }
        disc(From.REAR, 0.0, 0.94, 0.027, 2, mirror = false) { matt(SLAT, it) }
        decal(From.REAR, d(-0.46, 0.27, 0.46, 0.27, 0.40, 0.44, 0.36, 0.475, -0.36, 0.475, -0.40, 0.44), 0) { matt(TRIM, it) }
        decal(From.REAR, d(-0.24, 0.32, 0.24, 0.32, 0.24, 0.45, -0.24, 0.45), 1) { matt(PLATE, it) }
        both(From.REAR, d(0.51, 0.485, 0.735, 0.485, 0.735, 0.36, 0.67, 0.35, 0.60, 0.40, 0.72, 0.41, 0.72, 0.445, 0.56, 0.445), 0) { matt(TRIM, it) }
        both(From.REAR, d(0.51, 0.415, 0.70, 0.425, 0.70, 0.445, 0.51, 0.437), 1) { matt(REFLECTOR, it) }
    }

    private fun sides() {
        val s = From.RIGHT
        for (axle in doubleArrayOf(FRONT_AXLE, REAR_AXLE)) {
            // Edge of the wheel arch, down to the sill.
            val steps = 28
            fun edge(r: Double, i: Int): List<Double> { val a = PI * (i * 1.20 / steps - 0.10); return listOf(axle + r * cos(a), RADIUS + r * sin(a)) }
            val ring = (0..steps).flatMap { edge(ARCH + 0.046, it) } + (steps downTo 0).flatMap { edge(ARCH + 0.004, it) }
            both(s, ring.toDoubleArray(), 0) { matt(BLACK, it) }
        }
        line(s, 0.009, 0, GAP, 1.145, 0.90, 1.135, 0.70, 1.15, 0.42, 1.20, 0.34, 2.70, 0.34, 2.86, 0.50, 3.03, 0.80, 3.09, 1.02, 3.05, 1.25)
        line(s, 0.009, 0, GAP, 2.17, 1.02, 2.20, 0.34)
        line(s, 0.028, 1, TRIM, 1.22, 0.305, 2.45, 0.305, 2.72, 0.335)
        // Crease along the doors, and the edge of the side skirt.
        line(s, 0.014, 0, SHADE, 1.20, 0.735, 2.10, 0.795, 2.95, 0.865)
        line(s, 0.010, 0, SHADE, 1.12, 0.255, 2.86, 0.265)
        for ((q, z) in listOf(2.03 to 0.865, 2.88 to 0.935)) {
            both(s, d(q - 0.085, z - 0.022, q + 0.085, z - 0.012, q + 0.085, z + 0.022, q - 0.085, z + 0.012), 1) { matt(SHADE, it) }
            both(s, d(q - 0.075, z - 0.010, q + 0.075, z, q + 0.075, z + 0.020, q - 0.075, z + 0.010), 2) { lacquer(paint, it, 2.0) }
        }
    }

    /** Roof spoiler; thin, so it is built directly rather than as part of the implicit surface. */
    private fun spoiler() {
        val n = 14
        class Row(val a: V3, val top: V3, val tip: V3, val under: V3)
        val rows = (0..n).map {
            val x = -0.575 + 1.15 * it / n
            val r = square(x / 0.575)
            val e = r * r * r
            val drop = 0.045 * r
            Row(
                V3(x, 3.05, minOf(ROOF(3.05) - 0.06 * square(x / 0.7) + 0.004, 1.47)),
                V3(x, 3.29 - 0.10 * e, 1.462 - drop), V3(x, 3.345 - 0.12 * e, 1.435 - drop), V3(x, 3.25 - 0.06 * e, 1.395 - drop),
            )
        }
        for (i in 0 until n) {
            val p = rows[i]
            val r = rows[i + 1]
            fun strip(a: V3, c: V3, e: V3, f: V3, normal: V3) = b.quad(place(a), place(c), place(e), place(f), lacquer(paint, normal.normalized()))
            strip(p.a, r.a, r.top, p.top, V3(p.a.x * 0.15, 0.05, 1.0))
            strip(p.top, r.top, r.tip, p.tip, V3(p.a.x * 0.2, 0.7, 1.0))
            strip(p.tip, r.tip, r.under, p.under, V3(0.0, 0.8, -0.7))
        }
        for (p in listOf(rows.first(), rows.last())) b.quad(place(p.a), place(p.top), place(p.tip), place(p.under), lacquer(paint, V3(if (p.a.x < 0) -1.0 else 1.0, 0.2, 0.3)))
        val t = V3(0.0, 0.004, 0.004)
        b.quad(place(V3(-0.13, 3.29, 1.462) + t), place(V3(0.13, 3.29, 1.462) + t), place(V3(0.13, 3.345, 1.435) + t), place(V3(-0.13, 3.345, 1.435) + t), TAIL_RED.alpha(opacity))
    }

    /** Whatever changes with the lamps. */
    fun lamps(look: CarAppearance): Mesh {
        headLamps(look)
        tailLamps(look)
        for (side in doubleArrayOf(-1.0, 1.0)) mirror(side, lit(side, look))
        return b.build()
    }

    fun wheels(angleDeg: Double): Mesh {
        for (side in doubleArrayOf(-1.0, 1.0)) {
            wheel(side, REAR_AXLE, 0.0)
            wheel(side, FRONT_AXLE, angleDeg)
        }
        return b.build()
    }

    private fun lit(side: Double, look: CarAppearance) = if (side < 0) look.leftIndicator else look.rightIndicator

    private fun mirrored(side: Double, o: DoubleArray) = DoubleArray(o.size) { if (it % 2 == 0) side * o[it] else o[it] }

    private fun headLamps(look: CarAppearance) {
        for (side in doubleArrayOf(-1.0, 1.0)) {
            val on = lit(side, look)
            // Swept back over the corner, so the parts seen from the front and from above meet.
            decal(From.FRONT, mirrored(side, d(0.40, 0.70, 0.47, 0.665, 0.62, 0.655, 0.725, 0.70, 0.745, 0.79, 0.66, 0.815, 0.52, 0.775)), 3) { matt(HOUSING, it) }
            decal(From.FRONT, mirrored(side, d(0.44, 0.695, 0.60, 0.672, 0.71, 0.715, 0.69, 0.735, 0.60, 0.70, 0.46, 0.715)), 4) { (if (on) AMBER else LAMP).alpha(opacity) }
            disc(From.FRONT, side * 0.625, 0.752, 0.040, 4, mirror = false) { matt(LAMP, it) }
            disc(From.FRONT, side * 0.625, 0.752, 0.022, 5, mirror = false) { matt(SLAT, it) }
            disc(From.FRONT, side * 0.54, 0.742, 0.027, 4, mirror = false) { matt(CHROME, it) }
            val flank = if (side < 0) From.LEFT else From.RIGHT
            decal(flank, d(0.29, 0.70, 0.36, 0.71, 0.60, 0.845, 0.615, 0.875, 0.50, 0.865, 0.36, 0.81), 3) { matt(HOUSING, it) }
            decal(flank, d(0.30, 0.715, 0.36, 0.735, 0.55, 0.84, 0.50, 0.845, 0.35, 0.775), 4) { (if (on) AMBER else LAMP).alpha(opacity) }
        }
    }

    private fun tailLamps(look: CarAppearance) {
        for (side in doubleArrayOf(-1.0, 1.0)) {
            val on = lit(side, look)
            val flank = if (side < 0) From.LEFT else From.RIGHT
            decal(From.REAR, mirrored(side, d(0.515, 0.90, 0.63, 0.89, 0.72, 0.90, 0.715, 1.02, 0.665, 1.115, 0.60, 1.055, 0.535, 1.02)), 2) { matt(TAIL_DARK, it) }
            decal(From.REAR, mirrored(side, d(0.61, 0.915, 0.71, 0.915, 0.705, 1.02, 0.675, 1.06, 0.665, 0.955, 0.61, 0.95)), 3) { TAIL_RED.alpha(opacity) }
            decal(From.REAR, mirrored(side, d(0.535, 0.92, 0.59, 0.915, 0.59, 1.0, 0.55, 0.985)), 3) { TAIL_RED.shaded(0.75).alpha(opacity) }
            decal(From.REAR, mirrored(side, d(0.605, 0.885, 0.64, 0.79, 0.715, 0.83, 0.72, 0.895)), 2) {
                if (on) AMBER.alpha(opacity) else if (look.reversing) LAMP.alpha(opacity) else matt(CLEAR, it)
            }
            decal(flank, d(3.29, 1.10, 3.36, 1.105, 3.42, 1.02, 3.42, 0.905, 3.36, 0.92, 3.33, 1.0), 1) { matt(TAIL_DARK, it) }
            decal(flank, d(3.36, 0.915, 3.42, 0.90, 3.42, 0.82, 3.39, 0.83), 1) { (if (on) AMBER else CLEAR).alpha(opacity) }
        }
    }

    /** Ellipsoid: upper part painted, lower part black. */
    private fun mirror(side: Double, on: Boolean) {
        val c = V3(side * (car.halfWidth + 0.085), car.halfLength - car.mirrorFromFront, car.height * 0.675)
        val nu = 14
        val nv = 8
        val id = Array(nv + 1) { v ->
            val t = PI * v / nv - PI / 2
            IntArray(nu) { u ->
                val a = 2 * PI * u / nu
                // Flattened towards a rounded box.
                fun box(w: Double) = Math.signum(w) * sqrt(abs(w))
                val dir = V3(box(cos(a)) * sqrt(cos(t)), box(sin(a)) * sqrt(cos(t)), sin(t))
                val n = V3(cos(a) * cos(t), -sin(a) * cos(t), sin(t))
                b.vertex(c + V3(dir.x * 0.105, dir.y * 0.055, dir.z * 0.075), if (v < 3) matt(TRIM, n) else lacquer(paint, n))
            }
        }
        for (v in 0 until nv) for (u in 0 until nu) {
            val w = (u + 1) % nu
            b.face(id[v][u], id[v][w], id[v + 1][w])
            b.face(id[v][u], id[v + 1][w], id[v + 1][u])
        }
        val col = (if (on) AMBER else CHROME).alpha(opacity)
        fun p(x: Double, y: Double, z: Double) = c + V3(side * x, y, z)
        b.quad(p(-0.02, 0.058, -0.004), p(0.09, 0.050, -0.004), p(0.09, 0.050, 0.012), p(-0.02, 0.058, 0.012), col)
        b.quad(p(0.107, 0.045, -0.004), p(0.107, -0.02, -0.004), p(0.107, -0.02, 0.012), p(0.107, 0.045, 0.012), col)
        // Foot.
        b.quad(p(-0.19, 0.03, -0.04), p(-0.06, 0.03, -0.045), p(-0.06, -0.03, -0.045), p(-0.19, -0.03, -0.04), TRIM.alpha(opacity))
        if (on) b.quad(p(-0.02, 0.055, 0.078), p(0.10, 0.045, 0.078), p(0.10, 0.02, 0.080), p(-0.02, 0.025, 0.080), AMBER.alpha(opacity))
    }

    private fun wheel(side: Double, axle: Double, angleDeg: Double) {
        val r = RADIUS * sz
        val c = V3(side * (car.halfWidth - 0.097), lengthwise(axle), r)
        val turn = -Math.toRadians(angleDeg.coerceIn(-45.0, 45.0))
        val half = 0.088
        val n = 32
        fun p(a: Double, radius: Double, x: Double) = rotateAbout(V3(c.x + side * x, c.y + cos(a) * radius, c.z + sin(a) * radius), c, turn)
        fun ring(r0: Double, x0: Double, r1: Double, x1: Double, col: (Double) -> Rgba) {
            for (i in 0 until n) {
                val a = 2 * PI * i / n
                val e = 2 * PI * (i + 1) / n
                b.quad(p(a, r0, x0), p(e, r0, x0), p(e, r1, x1), p(a, r1, x1), col((a + e) / 2).alpha(opacity))
            }
        }
        ring(r, -half, r, half * 0.85) { TYRE.shaded(0.8 + 0.7 * maxOf(0.0, sin(it))) }
        ring(r, half * 0.85, r * 0.93, half) { TYRE.shaded(1.3 + 0.5 * maxOf(0.0, sin(it))) }
        ring(r * 0.93, half, r * 0.70, half) { TYRE.shaded(1.15) }
        ring(r * 0.70, half * 1.03, r * 0.66, half * 1.03) { CHROME.shaded(0.75) }
        ring(r * 0.66, half * 1.0, 0.0, half * 1.0) { WELL }
        // Eight swept spokes, bright on one flank and black on the other.
        for (i in 0 until 8) {
            val a = 2 * PI * i / 8
            fun spoke(from: Double, to: Double, col: Rgba) = b.quad(
                p(a + from * 2.2, r * 0.13, half * 1.06), p(a + to * 2.2, r * 0.13, half * 1.06),
                p(a + 0.30 + to, r * 0.675, half * 1.06), p(a + 0.30 + from, r * 0.675, half * 1.06), col.alpha(opacity),
            )
            spoke(-0.10, 0.10, CHROME.shaded(0.80 + 0.25 * maxOf(0.0, sin(a))))
            spoke(0.10, 0.20, SLAT)
        }
        ring(r * 0.15, half * 1.08, 0.0, half * 1.08) { CHROME.shaded(0.7) }
    }

    companion object {
        const val LENGTH = 3.66
        const val HEIGHT = 1.52
        const val HALF_WIDTH = 0.80
        private const val FRONT_AXLE = 0.75
        private const val REAR_AXLE = 3.20
        private const val RADIUS = 0.292
        private const val ARCH = 0.312
        private const val WELL_INSIDE = 0.53
        private const val BOTTOM = 0.18
        private const val CELL = 0.04
        private const val DECAL_EDGE = 0.055

        /** Half width of the lower body at a height. */
        private val SIDE = Curve(0.18, 0.77, 0.24, 0.798, 0.32, 0.782, 0.50, 0.796, 0.68, 0.800, 0.80, 0.785, 0.95, 0.768, 1.10, 0.735)

        /** Front end in the middle of the car at a height. */
        private val NOSE = Curve(0.18, 0.05, 0.225, 0.0, 0.27, 0.03, 0.40, 0.035, 0.55, 0.045, 0.70, 0.085, 0.78, 0.16, 0.86, 0.30)
        private val TAIL = Curve(0.18, 3.60, 0.30, 3.65, 0.46, 3.66, 0.55, 3.64, 0.66, 3.59, 0.80, 3.565, 0.95, 3.52, 1.10, 3.44, 1.20, 3.38)

        /** Bonnet, then the shoulder underneath the cabin. */
        private val DECK = Curve(0.10, 0.775, 0.25, 0.855, 0.45, 0.915, 0.70, 0.965, 0.98, 1.005, 1.40, 1.02, 2.40, 1.08, 3.10, 1.16, 3.60, 1.14)
        private val CABIN = Curve(0.85, 0.775, 1.00, 0.755, 1.20, 0.695, 1.40, 0.62, 1.52, 0.56)
        private val ROOF = Curve(1.45, 1.445, 1.70, 1.490, 2.10, 1.52, 2.55, 1.515, 3.00, 1.485, 3.30, 1.445)

        private val SUN = V3(0.30, -0.38, 0.87).normalized()

        private val BLACK = Rgba(0.055f, 0.058f, 0.065f)
        private val TRIM = Rgba(0.12f, 0.12f, 0.13f)
        private val SLAT = Rgba(0.17f, 0.175f, 0.185f)
        private val WELL = Rgba(0.025f, 0.025f, 0.028f)
        private val TYRE = Rgba(0.075f, 0.075f, 0.080f)
        private val CHROME = Rgba(0.80f, 0.82f, 0.85f)
        private val PLATE = Rgba(0.09f, 0.09f, 0.10f)
        private val HOUSING = Rgba(0.34f, 0.36f, 0.39f)
        private val LAMP = Rgba(0.95f, 0.97f, 1f)
        private val CLEAR = Rgba(0.72f, 0.70f, 0.70f)
        private val AMBER = Rgba(1f, 0.70f, 0.05f)
        private val TAIL_DARK = Rgba(0.33f, 0.03f, 0.05f)
        private val TAIL_RED = Rgba(0.88f, 0.08f, 0.07f)
        private val REFLECTOR = Rgba(0.62f, 0.07f, 0.07f)

        /** The twelve edges of a cell as pairs of corners. */
        private val EDGES: List<IntArray> = buildList {
            for (p in 0..1) for (q in 0..1) {
                add(intArrayOf(0, p, q, 1, p, q))
                add(intArrayOf(p, 0, q, p, 1, q))
                add(intArrayOf(p, q, 0, p, q, 1))
            }
        }
    }
}
