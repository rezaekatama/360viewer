package com.viewer360.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class BowlShape(
    /** Flat ground continues this far beyond the car body before the wall starts to rise. */
    val flat: Double = 3.2,
    /** Total distance covered beyond the car body. */
    val reach: Double = 11.0,
    /** Curvature of the wall: height = curve * (distance - flat)^2. */
    val curve: Double = 0.055,
    /** Direction of the seam between neighbours, measured from the side of the car (45 = diagonal). */
    val seamDeg: Double = 45.0,
    /** Angular width over which neighbours are blended. */
    val blendDeg: Double = 24.0,
)

/**
 * The surface the four pictures are projected on: flat ground around the car that bends up into a
 * bowl. Seen straight from above it is the bird's-eye view, from any other direction the 3D view.
 *
 * Each camera gets its own mesh with its own texture coordinates and a blend weight. Drawing all
 * four additively yields the stitched picture, because the weights of a point add up to one.
 */
object SurroundModel {
    private const val SECTORS = 160
    private const val RINGS = 44

    fun build(rig: CameraRig, shape: BowlShape = BowlShape()): Map<CameraId, Mesh> {
        val points = Array((RINGS + 1) * (SECTORS + 1)) { i ->
            surfacePoint(rig.car, shape, (i % (SECTORS + 1)).toDouble() / SECTORS, (i / (SECTORS + 1)).toDouble() / RINGS)
        }
        val weights = Array(points.size) { blendWeights(points[it], rig, shape) }
        return CameraId.entries.associateWith { id -> cameraMesh(rig[id], id, points, weights) }
    }

    private fun surfacePoint(car: CarDimensions, shape: BowlShape, around: Double, outward: Double): V3 {
        val a = around * 2 * Math.PI
        val dir = V3(sin(a), cos(a), 0.0)
        val toBody = toBody(car, dir.x, dir.y)
        // Finer rings close to the car, where the driver looks and where perspective is strongest.
        val d = shape.reach * outward * (0.45 + 0.55 * outward)
        val rise = maxOf(0.0, d - shape.flat)
        return V3(dir.x * (toBody + d), dir.y * (toBody + d), shape.curve * rise * rise)
    }

    /** How far the surface begins from the middle of the car in a direction of length 1. */
    private fun toBody(car: CarDimensions, x: Double, y: Double): Double {
        // Start slightly inside the body so that no gap shows between car and ground.
        val hw = car.halfWidth - 0.08
        val hl = car.halfLength - 0.08
        return minOf(
            if (abs(x) < 1e-9) Double.MAX_VALUE else hw / abs(x),
            if (abs(y) < 1e-9) Double.MAX_VALUE else hl / abs(y),
        )
    }

    /** How far a point of the surface is from its beginning, along the line from the middle of the car. */
    internal fun beyondBody(car: CarDimensions, x: Double, y: Double): Double {
        val r = hypot(x, y)
        return if (r < 1e-9) 0.0 else r - toBody(car, x / r, y / r)
    }

    /** Weights in [CameraId] order; they add up to 1 wherever at least one camera sees the point. */
    internal fun blendWeights(p: V3, rig: CameraRig, shape: BowlShape): DoubleArray {
        val car = rig.car
        val w = DoubleArray(4)
        val longitudinal = if (p.y >= 0) CameraId.FRONT else CameraId.REAR
        val lateral = if (p.x >= 0) CameraId.RIGHT else CameraId.LEFT
        val dx = abs(p.x) - car.halfWidth
        val dy = abs(p.y) - car.halfLength
        val share = when {
            dy <= 0 -> 0.0
            dx <= 0 -> 1.0
            else -> {
                val angle = Math.toDegrees(atan2(dy, dx))
                smoothstep((angle - shape.seamDeg) / shape.blendDeg + 0.5)
            }
        }
        val sees = { id: CameraId -> rig[id].let { c -> c.project(p)?.let { c.coverage(it[0], it[1]) } ?: 0.0 } }
        val a = share * sees(longitudinal)
        val b = (1 - share) * sees(lateral)
        // Where the preferred camera is blind, let the neighbour fill in completely.
        val total = a + b
        if (total > 1e-3) {
            w[longitudinal.ordinal] = a / total
            w[lateral.ordinal] = b / total
        } else {
            val fa = sees(longitudinal)
            val fb = sees(lateral)
            if (fa + fb > 1e-3) {
                w[longitudinal.ordinal] = fa / (fa + fb)
                w[lateral.ordinal] = fb / (fa + fb)
            }
        }
        return w
    }

    private fun cameraMesh(cam: FisheyeCamera, id: CameraId, points: Array<V3>, weights: Array<DoubleArray>): Mesh {
        val remap = IntArray(points.size) { -1 }
        val verts = ArrayList<Float>()
        val idx = ArrayList<Short>()
        fun use(i: Int): Int {
            if (remap[i] >= 0) return remap[i]
            val uv = cam.project(points[i]) ?: return -1
            val p = points[i]
            verts.add(p.x.toFloat()); verts.add(p.y.toFloat()); verts.add(p.z.toFloat())
            verts.add((uv[0] / cam.imageWidth).toFloat()); verts.add((uv[1] / cam.imageHeight).toFloat())
            verts.add(weights[i][id.ordinal].toFloat())
            remap[i] = verts.size / VertexFormat.TEXTURED.floats - 1
            return remap[i]
        }
        fun triangle(a: Int, b: Int, c: Int) {
            if (weights[a][id.ordinal] + weights[b][id.ordinal] + weights[c][id.ordinal] <= 0.0) return
            val ia = use(a); val ib = use(b); val ic = use(c)
            if (ia < 0 || ib < 0 || ic < 0) return
            idx.add(ia.toShort()); idx.add(ib.toShort()); idx.add(ic.toShort())
        }
        val row = SECTORS + 1
        for (r in 0 until RINGS) for (s in 0 until SECTORS) {
            val i = r * row + s
            // Counter-clockwise seen from above / from inside the bowl.
            triangle(i, i + 1, i + row)
            triangle(i + 1, i + row + 1, i + row)
        }
        return Mesh(VertexFormat.TEXTURED, verts.toFloatArray(), idx.toShortArray())
    }

    /** Largest horizontal extent of the model; used to place clipping planes. */
    fun radius(car: CarDimensions, shape: BowlShape = BowlShape()) = hypot(car.halfLength, car.halfWidth) + shape.reach
}
