package com.viewer360.core

import java.io.DataInputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Daihatsu Ayla 1.2 R, 2017, stretched to the dimensions the calibration was made with.
 *
 * The shape is stored ready-made in ayla.bin; Ayla.kt in the preview module computes it.
 */
internal class AylaMesh(private val car: CarDimensions, private val paint: Rgba, private val opacity: Float) {

    /** In metres on the real car: x to the right, q backwards from the front bumper, z up. */
    private class Part(d: DataInputStream) {
        val name: String = d.readUTF()
        val vertices = d.readInt()
        private val faces = d.readInt()
        val x = column(d)
        val q = column(d)
        val z = column(d)
        val u = column(d)
        val v = column(d)
        val material = ByteArray(vertices).also(d::readFully)
        val light = ByteArray(vertices).also(d::readFully)
        val indices = ShortArray(faces * 3).also { a -> var last = 0; for (i in a.indices) { last += d.readShort(); a[i] = last.toShort() } }

        private fun column(d: DataInputStream) = ShortArray(vertices).also { a -> var last = 0; for (i in a.indices) { last += d.readShort(); a[i] = last.toShort() } }
    }

    private class Target(vertices: Int) {
        val floats = FloatArray(vertices * VertexFormat.LIT.floats)
        var used = 0
    }

    // ---- to the configured car -------------------------------------------------------------------------------------

    private val sx = car.halfWidth / HALF_WIDTH
    private val sz = car.height / HEIGHT

    /** Keeps the wheels in their arches when the configured proportions differ from the real ones. */
    private val stations = doubleArrayOf(0.0, FRONT_AXLE, REAR_AXLE, LENGTH)
    private val targets = doubleArrayOf(car.halfLength, car.frontAxleY, car.rearAxleY, -car.halfLength)
    private val slopes = DoubleArray(3) { (targets[it + 1] - targets[it]) / (stations[it + 1] - stations[it]) }

    private fun section(q: Double) = if (q < FRONT_AXLE) 0 else if (q < REAR_AXLE) 1 else 2

    private fun lengthwise(q: Double) = section(q).let { targets[it] + (q - stations[it]) * slopes[it] }

    /** A point given as x to the right, q backwards from the front bumper and z up on the real car. */
    fun place(p: V3) = V3(p.x * sx, lengthwise(p.y), p.z * sz)

    /** Turns y and another axis about a hinge given on the real car. */
    private class Hinge(val x: Double, val q: Double, val z: Double, val upright: Boolean, deg: Double) {
        val c = cos(Math.toRadians(deg))
        val s = sin(Math.toRadians(deg))
    }

    private fun Target.add(part: Part, look: Array<Surface>, lookLeft: Array<Surface> = look, mirrored: Boolean = false, hinge: Hinge? = null) {
        val side = if (mirrored) -1.0 else 1.0
        val hx = (hinge?.x ?: 0.0) * sx * side
        val hy = lengthwise(hinge?.q ?: 0.0)
        val hz = (hinge?.z ?: 0.0) * sz
        for (i in 0 until part.vertices) {
            val q = part.q[i] / 10000.0 + ORIGIN_Q
            var x = side * part.x[i] / 10000.0 * sx
            var y = lengthwise(q)
            var z = part.z[i] / 10000.0 * sz
            val o = octahedral(part.u[i], part.v[i])
            var nx = side * o.x / sx
            var ny = o.y / slopes[section(q)]
            var nz = o.z / sz
            if (hinge != null) {
                val dy = y - hy
                val my = ny
                if (hinge.upright) {
                    val dx = x - hx
                    val s = hinge.s * side
                    x = hx + dx * hinge.c - dy * s
                    y = hy + dx * s + dy * hinge.c
                    val mx = nx
                    nx = mx * hinge.c - my * s
                    ny = mx * s + my * hinge.c
                } else {
                    val dz = z - hz
                    y = hy + dy * hinge.c - dz * hinge.s
                    z = hz + dy * hinge.s + dz * hinge.c
                    val mz = nz
                    ny = my * hinge.c - mz * hinge.s
                    nz = my * hinge.s + mz * hinge.c
                }
            }
            vertex(x, y, z, nx, ny, nz, (if (x < 0) lookLeft else look)[part.material[i].toInt()], (part.light[i].toInt() and 255) / 255f)
        }
    }

    private class Surface(val colour: Rgba, val mirror: Float, val glow: Float, val opacity: Float)

    private fun Target.vertex(x: Double, y: Double, z: Double, nx: Double, ny: Double, nz: Double, s: Surface, light: Float) {
        val l = 1 / Math.sqrt(nx * nx + ny * ny + nz * nz)
        val f = floats
        var o = used
        f[o++] = x.toFloat(); f[o++] = y.toFloat(); f[o++] = z.toFloat()
        f[o++] = (nx * l).toFloat(); f[o++] = (ny * l).toFloat(); f[o++] = (nz * l).toFloat()
        f[o++] = s.colour.r; f[o++] = s.colour.g; f[o++] = s.colour.b; f[o++] = s.opacity
        f[o++] = s.mirror; f[o++] = s.glow; f[o++] = light
        used = o
    }

    private fun octahedral(u: Short, v: Short): V3 {
        val a = u / 32767.0
        val b = v / 32767.0
        val z = 1 - abs(a) - abs(b)
        // The file's q axis points backwards.
        return if (z >= 0) V3(a, b, z) else V3((1 - abs(b)) * (if (a < 0) -1 else 1), (1 - abs(a)) * (if (b < 0) -1 else 1), z)
    }

    private fun surfaces(change: (AylaMaterial) -> Pair<Rgba, Float>? = { null }) = Array(AylaMaterial.entries.size) { i ->
        val m = AylaMaterial.entries[i]
        val (colour, glow) = change(m) ?: ((if (m == AylaMaterial.PAINT) paint else m.colour) to m.glow)
        Surface(colour, m.mirror, glow, if (m == AylaMaterial.GLASS) maxOf(opacity, 0.6f) else opacity)
    }

    // ---- the pieces ---------------------------------------------------------------------------------------------------

    private fun single(name: String, look: Array<Surface>, lookLeft: Array<Surface> = look): Mesh {
        val p = parts.getValue(name)
        return Mesh(VertexFormat.LIT, Target(p.vertices).also { it.add(p, look, lookLeft) }.floats, p.indices)
    }

    /** Everything that never changes. */
    fun body(): List<Mesh> = surfaces().let { listOf(single("skin", it), single("trim", it)) }

    fun lamps(look: CarAppearance): Mesh {
        fun side(indicator: Boolean) = surfaces {
            when (it) {
                AylaMaterial.INDICATOR_LEFT, AylaMaterial.INDICATOR_RIGHT -> if (indicator) AMBER to 1f else null
                // The clear glass at the rear is shared: the turn signal lights up all of it.
                AylaMaterial.REVERSE -> if (look.reversing) WHITE to 1f else if (indicator) AMBER_GLASS to 0.9f else null
                else -> null
            }
        }
        return single("lamps", side(look.rightIndicator), side(look.leftIndicator))
    }

    /** Middles of the number plates, whether at the front, and their size. */
    fun plates() = listOf(
        Triple(place(V3(0.0, 0.0305, 0.490)), true, sx),
        Triple(place(V3(0.0, 3.6815, 0.449)), false, sx),
    )

    fun wheels(angleDeg: Double): Mesh {
        val w = parts.getValue("wheel")
        val look = surfaces()
        val out = Target(w.vertices * 4)
        val indices = ShortArray(w.indices.size * 4)
        var n = 0
        for (front in listOf(true, false)) for (side in intArrayOf(-1, 1)) {
            val turn = if (front) -Math.toRadians(angleDeg.coerceIn(-45.0, 45.0)) else 0.0
            val c = cos(turn)
            val s = sin(turn)
            // The file has them around their own centre, where only the height decides about the size.
            val cx = side * (car.halfWidth - INSET * sx)
            val cy = if (front) car.frontAxleY else car.rearAxleY
            val base = out.used / VertexFormat.LIT.floats
            for (i in 0 until w.vertices) {
                val x = side * w.x[i] / 10000.0 * sz
                // The same wheel on both sides, turned round, not mirrored.
                val y = -side * (w.q[i] / 10000.0 + ORIGIN_Q) * sz
                val z = (w.z[i] / 10000.0 + RADIUS) * sz
                val o = octahedral(w.u[i], w.v[i])
                val nx = side * o.x
                val ny = -side * o.y
                out.vertex(cx + x * c - y * s, cy + x * s + y * c, z, nx * c - ny * s, nx * s + ny * c, o.z, look[w.material[i].toInt()], (w.light[i].toInt() and 255) / 255f)
            }
            for (i in w.indices) indices[n++] = (base + (i.toInt() and 0xffff)).toShort()
        }
        return Mesh(VertexFormat.LIT, out.floats, indices)
    }

    /** Whatever stands open, and the dark holes behind. */
    fun open(d: Doors): Mesh {
        class Leaf(val name: String, val mirrored: Boolean, val hinge: Hinge?)
        val leaves = buildList {
            fun leaf(open: Boolean, name: String, hinge: Hinge, mirrored: Boolean = false) {
                if (!open) return
                add(Leaf("open$name", mirrored, null))
                add(Leaf(if (name.length > 4 || name == "Rear") "door$name" else name.lowercase(), mirrored, hinge))
            }
            val front = Hinge(0.77, 1.17, 0.0, true, 58.0)
            val rear = Hinge(0.77, 2.29, 0.0, true, 58.0)
            leaf(d.frontLeft, "Front", front, true)
            leaf(d.frontRight, "Front", front)
            leaf(d.rearLeft, "Rear", rear, true)
            leaf(d.rearRight, "Rear", rear)
            leaf(d.trunk, "Gate", Hinge(0.0, 3.37, 1.345, false, -72.0))
            leaf(d.hood, "Hood", Hinge(0.0, 0.845, 1.00, false, 48.0))
        }
        val look = surfaces()
        val out = Target(leaves.sumOf { parts.getValue(it.name).vertices })
        val indices = ShortArray(leaves.sumOf { parts.getValue(it.name).indices.size })
        var n = 0
        for (l in leaves) {
            val p = parts.getValue(l.name)
            val base = out.used / VertexFormat.LIT.floats
            out.add(p, look, mirrored = l.mirrored, hinge = l.hinge)
            for (i in p.indices) indices[n++] = (base + (i.toInt() and 0xffff)).toShort()
        }
        return Mesh(VertexFormat.LIT, out.floats, indices)
    }

    companion object {
        const val LENGTH = 3.66
        const val HEIGHT = 1.52
        const val HALF_WIDTH = 0.80
        private const val FRONT_AXLE = 0.75
        private const val REAR_AXLE = 3.20
        private const val RADIUS = 0.292
        private const val ORIGIN_Q = 1.83

        /** Middle of the wheels, inwards from the widest point of the body. */
        private const val INSET = 0.105

        private val AMBER = Rgba(1f, 0.72f, 0.12f)
        private val AMBER_GLASS = Rgba(1f, 0.58f, 0.06f)
        private val WHITE = Rgba(1f, 1f, 0.98f)

        private val parts: Map<String, Part> by lazy {
            val file = AylaMesh::class.java.getResourceAsStream("ayla.bin") ?: error("ayla.bin is missing")
            DataInputStream(file.readBytes().inputStream()).use { d -> List(d.readInt()) { Part(d) }.associateBy { it.name } }
        }
    }
}
