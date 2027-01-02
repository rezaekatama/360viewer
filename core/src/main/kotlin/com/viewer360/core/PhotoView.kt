package com.viewer360.core

import kotlin.math.abs
import kotlin.math.hypot

/** Where the surroundings end, in metres beyond the body: solid up to the first number, gone at the second. */
data class Fade(
    /** On the far side of the car. */
    val behind: ClosedFloatingPointRange<Double> = 3.0..8.0,
    /** Towards the viewer, where less fits into the picture. */
    val before: ClosedFloatingPointRange<Double> = 1.0..2.4,
)

/**
 * The surroundings without the car, as the camera of a photo saw it: another app puts its photo of the car on top.
 *
 * [camera] turns places on the road of that photo into clip coordinates, column by column as OpenGL takes it. Its axes
 * are metres from the front axle towards the tail, metres to the right, and metres up. [middle] is where the middle of the
 * car is on the second one, [wheelbase] how far apart its axles are there, null if it is as large as in reality.
 */
class PhotoView(private val camera: FloatArray, private val middle: Double, private val wheelbase: Double? = null, val fade: Fade = Fade()) {
    init {
        require(camera.size == 16 && camera.all { it.isFinite() } && middle.isFinite())
    }

    override fun equals(other: Any?) =
        other is PhotoView && other.camera.contentEquals(camera) && other.middle == middle && other.wheelbase == wheelbase && other.fade == fade

    override fun hashCode() = camera.contentHashCode()

    /** From this app's world to clip coordinates. */
    fun transform(car: CarDimensions): FloatArray {
        val k = if (wheelbase != null) wheelbase / car.wheelbase else 1.0
        val placed = floatArrayOf(
            0f, k.toFloat(), 0f, 0f,
            (-k).toFloat(), 0f, 0f, 0f,
            0f, 0f, k.toFloat(), 0f,
            (k * car.frontAxleY).toFloat(), middle.toFloat(), 0f, 1f,
        )
        return Mat4.multiply(camera, placed)
    }

    /** [surround] with the edges of the picture taken into the weights. */
    fun faded(surround: Mesh, car: CarDimensions): Mesh {
        val eye = Mat4.eye(transform(car))
        val floats = VertexFormat.TEXTURED.floats
        val v = surround.vertices.copyOf()
        for (i in v.indices step floats) v[i + floats - 1] *= weight(v[i].toDouble(), v[i + 1].toDouble(), car, eye).toFloat()
        // Nothing is to be seen of most of the bowl; drawing it would only take time.
        val all = surround.indices
        fun seen(i: Int) = v[(all[i].toInt() and 0xffff) * floats + floats - 1] > 0f
        val kept = ShortArray(all.size)
        var n = 0
        for (i in all.indices step 3) if (seen(i) || seen(i + 1) || seen(i + 2)) for (k in 0..2) kept[n++] = all[i + k]
        return Mesh(surround.format, v, kept.copyOf(n))
    }

    internal fun weight(x: Double, y: Double, car: CarDimensions, eye: V3?): Double {
        val r = hypot(x, y)
        if (r < 1e-6) return 1.0
        val near = if (eye == null) 0.0 else smoothstep((1 + (x * eye.x + y * eye.y) / (r * hypot(eye.x, eye.y))) / 2)
        val from = fade.behind.start + (fade.before.start - fade.behind.start) * near
        val to = fade.behind.endInclusive + (fade.before.endInclusive - fade.behind.endInclusive) * near
        return 1 - smoothstep((SurroundModel.beyondBody(car, x, y) - from) / maxOf(to - from, 0.01))
    }
}

/** Where the camera of a perspective [m] is, null if it has none. */
internal fun Mat4.eye(m: FloatArray): V3? {
    // There, x, y and w are all zero.
    val rows = listOf(0, 1, 3).map { r -> DoubleArray(4) { m[it * 4 + r].toDouble() } }
    fun det(a: Int, b: Int, c: Int): Double {
        val (p, q, r) = rows
        return p[a] * (q[b] * r[c] - q[c] * r[b]) - p[b] * (q[a] * r[c] - q[c] * r[a]) + p[c] * (q[a] * r[b] - q[b] * r[a])
    }
    val d = det(0, 1, 2)
    if (abs(d) < 1e-12) return null
    return V3(-det(3, 1, 2) / d, -det(0, 3, 2) / d, -det(0, 1, 3) / d)
}
