package com.viewer360.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The light of lit lamps: a halo around each, turned towards the viewer, and its shine on the road. Without it the
 * lamps could not be seen from above, where they face sideways.
 */
internal object LampGlow {
    private class Lamp(val at: V3, val facing: V3, val size: Double, val colour: Rgba)

    private val AMBER = Rgba(1f, 0.64f, 0.10f)
    private val WHITE = Rgba(0.95f, 0.97f, 1f)

    /** Brightness by distance from the middle. */
    private val HALO = listOf(0.0 to 1.0, 0.10 to 0.88, 0.20 to 0.56, 0.34 to 0.30, 0.52 to 0.13, 0.75 to 0.04, 1.0 to 0.0)
    private val POOL = listOf(0.0 to 1.0, 0.25 to 0.86, 0.50 to 0.50, 0.75 to 0.16, 1.0 to 0.0)

    private fun lamps(car: CarDimensions, look: CarAppearance): List<Lamp> {
        val real = look.model == CarModel.AYLA
        val body = AylaMesh(car, look.paint, look.opacity)
        // Generic car: where CarMesh draws its lamps.
        fun at(side: Int, ayla: V3, plain: V3) = if (real) body.place(V3(side * ayla.x, ayla.y, ayla.z)) else V3(side * plain.x, plain.y, plain.z)
        val (w, l, h) = Triple(car.halfWidth, car.halfLength, car.height)
        return buildList {
            for ((side, on) in listOf(-1 to look.leftIndicator, 1 to look.rightIndicator)) {
                if (on) {
                    add(Lamp(at(side, V3(0.655, 0.150, 0.684), V3(w * 0.66, l - 0.13, h * 0.45)), V3(side * 0.40, 0.87, 0.30), 0.42, AMBER))
                    add(Lamp(at(side, V3(0.610, 3.595, 0.775), V3(w * 0.67, -l + 0.04, h * 0.54)), V3(side * 0.40, -0.87, 0.30), 0.42, AMBER))
                    add(Lamp(at(side, V3(0.930, 1.200, 1.018), V3(w + 0.12, l - car.mirrorFromFront, h * 0.67)), V3(side * 0.77, 0.56, 0.30), 0.24, AMBER))
                }
                if (look.reversing) {
                    add(Lamp(at(side, V3(0.590, 3.600, 0.765), V3(w * 0.67, -l + 0.04, h * 0.54)), V3(side * 0.30, -0.90, 0.30), 0.46, WHITE))
                }
            }
        }
    }

    /** What the lamps light up on the road, to be drawn before the car. */
    fun road(car: CarDimensions, look: CarAppearance): Mesh {
        val b = ColorMeshBuilder()
        fun pool(x: Double, y: Double, rx: Double, ry: Double, c: Rgba, strength: Double) = b.disc(POOL, c.shaded(strength)) { u, v -> V3(x + rx * u, y + ry * v, 0.006) }
        for ((side, on) in listOf(-1 to look.leftIndicator, 1 to look.rightIndicator)) if (on) {
            pool(side * (car.halfWidth + 0.02), car.halfLength + 0.08, 0.85, 0.75, AMBER, 0.55)
            pool(side * (car.halfWidth + 0.02), -car.halfLength - 0.08, 0.85, 0.75, AMBER, 0.55)
        }
        if (look.reversing) pool(0.0, -car.halfLength - 0.55, 1.35, 1.05, WHITE, 0.42)
        return b.build()
    }

    /** Halos for the viewer at [eye] (see [Draw.eye]), to be added on top. [transform] is that of the car. */
    fun halos(car: CarDimensions, look: CarAppearance, transform: FloatArray, eye: FloatArray, cached: (Any, () -> Mesh) -> Mesh): List<Draw> = lamps(car, look).mapNotNull { lamp ->
        val e = V3(eye[0].toDouble(), eye[1].toDouble(), eye[2].toDouble())
        val v = (if (eye[3] == 0f) e else e - lamp.at).normalized()
        val t = ((v.dot(lamp.facing) + 0.25) / 0.75).coerceIn(0.0, 1.0)
        val r = lamp.size * t * t * (3 - 2 * t)
        if (r < 0.02) return@mapNotNull null
        val right = (if (v.z > 0.99) V3(1.0, 0.0, 0.0) else V3(-v.y, v.x, 0.0).normalized()) * r
        val up = v.cross(right)
        val board = floatArrayOf(
            right.x.toFloat(), right.y.toFloat(), right.z.toFloat(), 0f,
            up.x.toFloat(), up.y.toFloat(), up.z.toFloat(), 0f,
            v.x.toFloat(), v.y.toFloat(), v.z.toFloat(), 0f,
            lamp.at.x.toFloat(), lamp.at.y.toFloat(), lamp.at.z.toFloat(), 1f,
        )
        val mesh = cached("halo" to lamp.colour) { ColorMeshBuilder().also { b -> b.disc(HALO, lamp.colour) { x, y -> V3(x, y, 0.0) } }.build() }
        Draw(mesh, Mat4.multiply(transform, board), Blend.ADD)
    }

    private fun ColorMeshBuilder.disc(profile: List<Pair<Double, Double>>, c: Rgba, place: (Double, Double) -> V3) {
        val n = 32
        val rings = profile.map { (r, bright) ->
            List(n) { val a = 2 * PI * it / n; vertex(place(r * cos(a), r * sin(a)), c.shaded(bright)) }
        }
        for ((inner, outer) in rings.zipWithNext()) for (i in 0 until n) {
            val j = (i + 1) % n
            face(inner[i], outer[i], outer[j])
            face(inner[i], outer[j], inner[j])
        }
    }
}
