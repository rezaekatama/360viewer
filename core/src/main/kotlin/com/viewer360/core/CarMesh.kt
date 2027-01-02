package com.viewer360.core

import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class CarModel {
    /** Plain hatchback in whatever proportions the car has. */
    GENERIC,
    AYLA,
}

data class CarAppearance(
    val model: CarModel = CarModel.GENERIC,
    val paint: Rgba = Rgba(0.78f, 0.80f, 0.83f),
    /** 1 = solid, lower values let the ground show through. */
    val opacity: Float = 1f,
    val doors: Doors = Doors(),
    val leftIndicator: Boolean = false,
    val rightIndicator: Boolean = false,
    val reversing: Boolean = false,
    /** Degrees, positive = right. */
    val wheelAngleDeg: Double = 0.0,
    val plate: NumberPlate = NumberPlate(),
)

/** Car bodies generated for the configured dimensions, with light baked into the colours. */
object CarMesh {
    private val GLASS = Rgba(0.10f, 0.13f, 0.17f)
    private val TYRE = Rgba(0.07f, 0.07f, 0.08f)
    private val RIM = Rgba(0.55f, 0.57f, 0.60f)
    private val AMBER = Rgba(1f, 0.62f, 0.05f)
    private val LAMP = Rgba(0.95f, 0.96f, 1f)
    private val TAIL = Rgba(0.62f, 0.06f, 0.07f)
    private val TRIM = Rgba(0.13f, 0.14f, 0.15f)
    private val LIGHT = V3(0.35, 0.45, 0.82).normalized()

    /** Slice across the car: fraction of length from the rear, fraction of half width, shoulder height, fraction of height. */
    private class Slice(val at: Double, val wide: Double, val top: Double)

    private val LOWER = listOf(
        Slice(0.000, 0.74, 0.50), Slice(0.025, 0.86, 0.60), Slice(0.08, 0.95, 0.64), Slice(0.20, 0.99, 0.64),
        Slice(0.50, 1.00, 0.62), Slice(0.70, 0.99, 0.61), Slice(0.86, 0.95, 0.56), Slice(0.95, 0.86, 0.50),
        Slice(0.985, 0.74, 0.44), Slice(1.000, 0.62, 0.36),
    )

    private data class Body(val car: CarDimensions, val paint: Rgba, val opacity: Float)

    /** The detailed body is the same for every state of the car, so it is kept: one for this app, one in the colour of the launcher's car. */
    @Volatile
    private var bodies: List<Pair<Body, List<Mesh>>> = emptyList()
    private var wanted: Body? = null
    private var worker: Thread? = null

    /**
     * Loads and colours the detailed body on a thread of its own. Until it is there, the generic one is shown: when
     * reversing, the picture must not wait for the looks of the car.
     */
    @Synchronized
    fun prepare(car: CarDimensions, model: CarModel, paint: Rgba, opacity: Float): Thread? {
        val key = Body(car, paint, opacity)
        if (model != CarModel.AYLA || bodyFor(key) != null) return null
        wanted = key
        worker?.let { return it }
        return thread(name = "car body", priority = Thread.NORM_PRIORITY - 1) {
            while (true) {
                val next = synchronized(this) { wanted.also { wanted = null; if (it == null) worker = null } } ?: break
                if (bodyFor(next) == null) bodies = (listOf(next to AylaMesh(next.car, next.paint, next.opacity).body()) + bodies).take(2)
            }
        }.also { worker = it }
    }

    /** Separate meshes, so that a change of one state does not rebuild everything. [cached] keeps them by key. */
    fun parts(car: CarDimensions, look: CarAppearance, cached: (Any, () -> Mesh) -> Mesh): List<Mesh> {
        val body = if (look.model == CarModel.AYLA) finished(car, look) else null
        val plates = if (look.plate.blank) emptyList() else listOf(
            cached(Triple(look.plate, look.opacity, body != null)) {
                PlateMesh(look.plate, look.opacity).build(if (body != null) AylaMesh(car, look.paint, look.opacity).plates() else plates(car))
            },
        )
        if (body == null) return listOf(cached(look.copy(model = CarModel.GENERIC, plate = NumberPlate())) { build(car, look) }) + plates
        fun ayla() = AylaMesh(car, look.paint, look.opacity)
        val lamps = look.copy(wheelAngleDeg = 0.0, doors = Doors(), plate = NumberPlate())
        return buildList {
            addAll(body)
            add(cached(lamps) { ayla().lamps(look) })
            add(cached(Triple("wheels", look.wheelAngleDeg, look.opacity)) { ayla().wheels(look.wheelAngleDeg) })
            if (look.doors.anyOpen) {
                add(cached(Triple(look.doors, look.paint, look.opacity)) { ayla().open(look.doors) })
            }
            addAll(plates)
        }
    }

    private fun bodyFor(key: Body) = bodies.firstOrNull { it.first == key }?.second

    private fun finished(car: CarDimensions, look: CarAppearance): List<Mesh>? {
        bodyFor(Body(car, look.paint, look.opacity))?.let { return it }
        prepare(car, look.model, look.paint, look.opacity)
        return null
    }

    /** On the bumpers of the generic car. */
    private fun plates(car: CarDimensions) = listOf(true, false).map { front ->
        Triple(V3(0.0, (if (front) 1 else -1) * (car.halfLength + 0.006), car.height * 0.25), front, 1.0)
    }

    private fun build(car: CarDimensions, look: CarAppearance): Mesh {
        val b = ColorMeshBuilder()
        val paint = look.paint.alpha(look.opacity)
        val h = car.height
        val hw = car.halfWidth
        fun y(f: Double) = -car.halfLength + f * car.length
        fun face(a: V3, p: V3, c: V3, d: V3, col: Rgba, k: Double = 1.0) = b.quad(a, p, c, d, lit(col, a, p, c, h).shaded(k))

        // Lower body: a ring of six points per slice, skinned front to back.
        fun ring(s: Slice): List<V3> {
            val w = s.wide * hw
            val yy = y(s.at)
            return listOf(
                V3(w * 0.90, yy, h * 0.13), V3(w, yy, h * 0.27), V3(w * 0.99, yy, h * s.top * 0.86), V3(w * 0.90, yy, h * s.top),
                V3(-w * 0.90, yy, h * s.top), V3(-w * 0.99, yy, h * s.top * 0.86), V3(-w, yy, h * 0.27), V3(-w * 0.90, yy, h * 0.13),
            )
        }
        for (i in 0 until LOWER.size - 1) {
            val r0 = ring(LOWER[i])
            val r1 = ring(LOWER[i + 1])
            for (k in 0 until 7) {
                val sill = k == 0 || k == 6
                face(r0[k], r0[k + 1], r1[k + 1], r1[k], if (sill) TRIM.alpha(look.opacity) else paint)
            }
        }
        for (r in listOf(ring(LOWER.first()), ring(LOWER.last()))) {
            face(r[0], r[1], r[6], r[7], TRIM.alpha(look.opacity))
            face(r[1], r[2], r[5], r[6], paint)
            face(r[2], r[3], r[4], r[5], paint)
        }

        // Cabin: base on the shoulder line, roof narrower, sloped glass all round.
        val base = h * 0.615
        val glass = GLASS.alpha(maxOf(look.opacity, 0.6f))
        fun low(f: Double, side: Double, wide: Double = 0.88) = V3(side * hw * wide, y(f), base)
        fun roof(f: Double, side: Double, wide: Double = 0.68) = V3(side * hw * wide, y(f), h * (if (f in 0.33..0.52) 1.0 else 0.975))
        face(low(0.70, -1.0, 0.80), low(0.70, 1.0, 0.80), roof(0.555, 1.0), roof(0.555, -1.0), glass)
        face(low(0.13, -1.0, 0.76), low(0.13, 1.0, 0.76), roof(0.25, 1.0, 0.64), roof(0.25, -1.0, 0.64), glass)
        val roofLine = doubleArrayOf(0.25, 0.34, 0.51, 0.555)
        for (i in 0 until 3) face(roof(roofLine[i], -1.0), roof(roofLine[i], 1.0), roof(roofLine[i + 1], 1.0), roof(roofLine[i + 1], -1.0), paint)
        for (side in doubleArrayOf(-1.0, 1.0)) {
            b.triangle(low(0.13, side, 0.76), low(0.25, side), roof(0.25, side, 0.64), lit(glass, low(0.13, side), low(0.25, side), roof(0.25, side), h))
            face(low(0.25, side), low(0.555, side), roof(0.555, side), roof(0.25, side, 0.66), glass)
            b.triangle(low(0.555, side), low(0.70, side, 0.80), roof(0.555, side), lit(glass, low(0.555, side), low(0.70, side), roof(0.555, side), h))
            // Pillar between the doors.
            val e = side * 0.006
            face(low(0.392, side) + V3(e, 0.0, 0.0), low(0.408, side) + V3(e, 0.0, 0.0), roof(0.408, side) + V3(e, 0.0, 0.0), roof(0.392, side) + V3(e, 0.0, 0.0), paint, 0.7)
            // Door mirror.
            val my = car.halfLength - car.mirrorFromFront
            box(b, V3(side * (hw + 0.07), my, h * 0.66), 0.09, 0.05, 0.07, paint, h)
        }

        lamps(b, car, look)
        wheels(b, car, look)
        doors(b, car, look, paint)
        return b.build()
    }

    private fun lit(c: Rgba, a: V3, p: V3, q: V3, h: Double): Rgba {
        var n = (p - a).cross(q - a).normalized()
        val centre = (a + p + q) * (1.0 / 3) - V3(0.0, 0.0, h * 0.4)
        if (n.dot(V3(centre.x, centre.y * 0.2, centre.z)) < 0) n = n * -1.0
        return c.shaded(0.42 + 0.62 * maxOf(0.0, n.dot(LIGHT)))
    }

    private fun box(b: ColorMeshBuilder, c: V3, hx: Double, hy: Double, hz: Double, col: Rgba, h: Double) {
        fun p(i: Int, j: Int, k: Int) = V3(c.x + i * hx, c.y + j * hy, c.z + k * hz)
        b.quad(p(-1, -1, 1), p(1, -1, 1), p(1, 1, 1), p(-1, 1, 1), col.shaded(0.95))
        for (s in intArrayOf(-1, 1)) {
            b.quad(p(s, -1, -1), p(s, 1, -1), p(s, 1, 1), p(s, -1, 1), col.shaded(0.62))
            b.quad(p(-1, s, -1), p(1, s, -1), p(1, s, 1), p(-1, s, 1), col.shaded(0.55))
        }
    }

    private fun lamps(b: ColorMeshBuilder, car: CarDimensions, look: CarAppearance) {
        val h = car.height
        val o = look.opacity
        for (side in doubleArrayOf(-1.0, 1.0)) {
            val on = if (side < 0) look.leftIndicator else look.rightIndicator
            val x = side * car.halfWidth
            val f = car.halfLength
            // Drawn a touch proud of the body so they are visible from above as well.
            b.quad(
                V3(x * 0.46, f - 0.045, h * 0.40), V3(x * 0.80, f - 0.17, h * 0.42),
                V3(x * 0.84, f - 0.30, h * 0.51), V3(x * 0.50, f - 0.16, h * 0.47), (if (on) AMBER else LAMP).alpha(o),
            )
            b.quad(
                V3(x * 0.50, -f - 0.012, h * 0.47), V3(x * 0.80, -f + 0.08, h * 0.47),
                V3(x * 0.84, -f + 0.14, h * 0.62), V3(x * 0.54, -f + 0.10, h * 0.61), (if (on) AMBER else if (look.reversing) LAMP else TAIL).alpha(o),
            )
            if (on) box(b, V3(side * (car.halfWidth + 0.10), car.halfLength - car.mirrorFromFront + 0.05, h * 0.67), 0.07, 0.02, 0.05, AMBER, h)
        }
    }

    private fun wheels(b: ColorMeshBuilder, car: CarDimensions, look: CarAppearance) {
        val r = car.height * 0.215
        val half = 0.11
        for (front in listOf(true, false)) for (side in doubleArrayOf(-1.0, 1.0)) {
            val c = V3(side * (car.halfWidth - 0.10), if (front) car.frontAxleY else car.rearAxleY, r)
            val turn = if (front) -Math.toRadians(look.wheelAngleDeg.coerceIn(-45.0, 45.0)) else 0.0
            val n = 16
            fun rim(i: Int, x: Double, radius: Double): V3 {
                val a = 2 * PI * i / n
                return rotateAbout(V3(c.x + x, c.y + cos(a) * radius, c.z + sin(a) * radius), c, turn)
            }
            for (i in 0 until n) {
                val k = 0.7 + 0.6 * maxOf(0.0, sin(2 * PI * (i + 0.5) / n))
                b.quad(rim(i, -half, r), rim(i, half, r), rim(i + 1, half, r), rim(i + 1, -half, r), TYRE.shaded(k).alpha(look.opacity))
                val out = side * half
                b.triangle(rim(0, out, 0.0), rim(i, out, r), rim(i + 1, out, r), TYRE.alpha(look.opacity))
                b.triangle(rim(0, out * 1.03, 0.0), rim(i, out * 1.03, r * 0.66), rim(i + 1, out * 1.03, r * 0.66), RIM.shaded(if (i % 2 == 0) 0.9 else 0.6).alpha(look.opacity))
            }
        }
    }

    private fun doors(b: ColorMeshBuilder, car: CarDimensions, look: CarAppearance, paint: Rgba) {
        val h = car.height
        fun y(f: Double) = -car.halfLength + f * car.length
        fun leaf(side: Double, hinge: Double, end: Double) {
            val pivot = V3(side * car.halfWidth, y(hinge), 0.0)
            val turn = side * Math.toRadians(58.0)
            fun p(f: Double, z: Double, x: Double = 0.0) = rotateAbout(V3(side * (car.halfWidth + x), y(f), z * h), pivot, turn)
            val alert = Rgba(0.95f, 0.22f, 0.18f)
            b.quad(p(hinge, 0.20), p(end, 0.20), p(end, 0.60), p(hinge, 0.60), alert.shaded(0.8))
            b.quad(p(hinge, 0.60), p(end, 0.60), p(end, 0.60, -0.09), p(hinge, 0.60, -0.09), alert)
            b.quad(p(hinge - 0.02, 0.60), p(end, 0.60), p(end, 0.93, -0.18), p(hinge - 0.06, 0.93, -0.18), GLASS.alpha(0.8f))
        }
        val d = look.doors
        if (d.frontLeft) leaf(-1.0, 0.615, 0.41)
        if (d.frontRight) leaf(1.0, 0.615, 0.41)
        if (d.rearLeft) leaf(-1.0, 0.40, 0.22)
        if (d.rearRight) leaf(1.0, 0.40, 0.22)
        val w = car.halfWidth * 0.84
        if (d.hood) b.quad(V3(-w, y(0.72), h * 0.62), V3(w, y(0.72), h * 0.62), V3(w * 0.9, y(0.90), h * 1.02), V3(-w * 0.9, y(0.90), h * 1.02), paint.shaded(0.8))
        if (d.trunk) b.quad(V3(-w * 0.9, y(0.15), h * 0.66), V3(w * 0.9, y(0.15), h * 0.66), V3(w * 0.85, y(0.02), h * 1.05), V3(-w * 0.85, y(0.02), h * 1.05), paint.shaded(0.8))
    }
}
