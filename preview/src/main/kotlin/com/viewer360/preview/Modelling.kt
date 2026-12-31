package com.viewer360.preview

import com.viewer360.core.V3
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/** Tools for turning formulas and outlines into triangle meshes. Nothing here runs in the car. */

/**
 * Curve near the given points, constant beyond the ends. A monotone cubic, averaged over [soft] metres so that its
 * curvature has no jumps: those would show as kinks in reflections.
 */
class Curve(soft: Double, vararg p: Double) {
    private val lo = p[0] - 4 * soft
    private val hi = p[p.size - 2] + 4 * soft
    private val table: DoubleArray

    init {
        val n = p.size / 2
        val x = DoubleArray(n) { p[2 * it] }
        val y = DoubleArray(n) { p[2 * it + 1] }
        val d = DoubleArray(n - 1) { (y[it + 1] - y[it]) / (x[it + 1] - x[it]) }
        val m = DoubleArray(n)
        m[0] = d[0]
        m[n - 1] = d[n - 2]
        for (i in 1 until n - 1) m[i] = if (d[i - 1] * d[i] <= 0) 0.0 else 2 * d[i - 1] * d[i] / (d[i - 1] + d[i])
        fun exact(v: Double): Double {
            if (v <= x[0]) return y[0]
            if (v >= x[n - 1]) return y[n - 1]
            var i = 0
            while (v > x[i + 1]) i++
            val h = x[i + 1] - x[i]
            val t = (v - x[i]) / h
            val u = 1 - t
            return u * u * ((1 + 2 * t) * y[i] + t * h * m[i]) + t * t * ((3 - 2 * t) * y[i + 1] - u * h * m[i + 1])
        }
        table = DoubleArray(SIZE + 1) { i ->
            val v = lo + (hi - lo) * i / SIZE
            var sum = 0.0
            var all = 0.0
            for (k in -30..30) { val w = exp(-square(k / 10.0) / 2); sum += w * exact(v + soft * k / 10.0); all += w }
            sum / all
        }
    }

    operator fun invoke(v: Double): Double {
        val t = ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0) * SIZE
        val i = minOf(t.toInt(), SIZE - 1)
        return table[i] + (t - i) * (table[i + 1] - table[i])
    }

    private companion object { const val SIZE = 3000 }
}

fun square(v: Double) = v * v

fun smoothMax(a: Double, c: Double, k: Double): Double {
    val h = maxOf(k - abs(a - c), 0.0) / k
    return maxOf(a, c) + h * h * k * 0.25
}

fun smoothMin(a: Double, c: Double, k: Double) = -smoothMax(-a, -c, k)

/** 0 below [a], 1 above [b]. */
fun step(v: Double, a: Double, b: Double): Double {
    val t = ((v - a) / (b - a)).coerceIn(0.0, 1.0)
    return t * t * (3 - 2 * t)
}

class Point(val u: Double, val v: Double)

/**
 * A closed or open curve written as "u,v u,v* ...". It runs smoothly through the points and has a corner where there is
 * an asterisk.
 */
fun curve(text: String, closed: Boolean): List<Point> {
    val sharp = ArrayList<Boolean>()
    val p = text.trim().split(Regex("\\s+")).map {
        sharp += it.endsWith("*")
        it.trimEnd('*').split(",").let { (u, v) -> Point(u.toDouble(), v.toDouble()) }
    }
    return through(p, sharp, closed)
}

fun through(p: List<Point>, sharp: List<Boolean>, closed: Boolean): List<Point> {
    val n = p.size
    val out = ArrayList<Point>()
    fun tangent(i: Int, other: Int): Point {
        val a = p[i]
        val end = !closed && (i == 0 || i == n - 1)
        val (f, t) = if (sharp[i] || end) (if (other > 0) a to p[(i + 1) % n] else p[(i + n - 1) % n] to a) else p[(i + n - 1) % n] to p[(i + 1) % n]
        val l = hypot(t.u - f.u, t.v - f.v)
        return Point((t.u - f.u) / l, (t.v - f.v) / l)
    }
    for (i in 0 until if (closed) n else n - 1) {
        val a = p[i]
        val b = p[(i + 1) % n]
        val l = hypot(b.u - a.u, b.v - a.v)
        val s = tangent(i, 1)
        val e = tangent((i + 1) % n, -1)
        val steps = if (sharp[i] && sharp[(i + 1) % n]) 1 else ceil(l / 0.012).toInt().coerceIn(4, 40)
        for (k in 0 until steps) {
            val t = k.toDouble() / steps
            val w = 1 - t
            val h = l * 0.36
            fun mix(a0: Double, d0: Double, a1: Double, d1: Double) =
                w * w * w * a0 + 3 * w * w * t * (a0 + d0 * h) + 3 * w * t * t * (a1 - d1 * h) + t * t * t * a1
            out += Point(mix(a.u, s.u, b.u, e.u), mix(a.v, s.v, b.v, e.v))
        }
    }
    if (!closed) out += p.last()
    return out
}

/** A line of the given width as a row of quadrilaterals; [taper] is the width at the end. */
fun stroke(line: List<Point>, width: Double, taper: Double = width): List<List<Point>> {
    val p = line.filterIndexed { i, a -> i == 0 || hypot(a.u - line[i - 1].u, a.v - line[i - 1].v) > 1e-6 }
    val closed = p.size > 3 && hypot(p[0].u - p.last().u, p[0].v - p.last().v) < 1e-6
    val sides = p.indices.map { i ->
        val a = if (i > 0) p[i - 1] else if (closed) p[p.size - 2] else p[0]
        val b = if (i < p.size - 1) p[i + 1] else if (closed) p[1] else p[i]
        val l = hypot(b.u - a.u, b.v - a.v)
        val w = (width + (taper - width) * i / (p.size - 1)) / 2
        Point(p[i].u - (b.v - a.v) / l * w, p[i].v + (b.u - a.u) / l * w) to Point(p[i].u + (b.v - a.v) / l * w, p[i].v - (b.u - a.u) / l * w)
    }
    return (0 until sides.size - 1).map { listOf(sides[it].first, sides[it].second, sides[it + 1].second, sides[it + 1].first) }
}

fun ellipse(u: Double, v: Double, ru: Double, rv: Double = ru, n: Int = 40) =
    List(n) { val a = 2 * PI * it / n; Point(u + ru * cos(a), v + rv * sin(a)) }

/** Distance to the outline, positive inside. */
class Region(private val p: List<Point>) {
    private val u0 = p.minOf { it.u } - 0.05
    private val u1 = p.maxOf { it.u } + 0.05
    private val v0 = p.minOf { it.v } - 0.05
    private val v1 = p.maxOf { it.v } + 0.05

    fun depth(u: Double, v: Double): Double {
        if (u < u0 || u > u1 || v < v0 || v > v1) return -0.05
        var best = 1e9
        var inside = false
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            val du = b.u - a.u
            val dv = b.v - a.v
            val t = (((u - a.u) * du + (v - a.v) * dv) / (du * du + dv * dv + 1e-18)).coerceIn(0.0, 1.0)
            best = minOf(best, square(a.u + t * du - u) + square(a.v + t * dv - v))
            if ((a.v > v) != (b.v > v) && u < a.u + (v - a.v) / dv * du) inside = !inside
        }
        return if (inside) sqrt(best) else -sqrt(best)
    }
}

class Part(val name: String) {
    val at = ArrayList<V3>()
    val normal = ArrayList<V3>()
    val material = ArrayList<Int>()
    val light = ArrayList<Double>()
    val faces = ArrayList<IntArray>()

    fun vertex(p: V3, n: V3, m: Int, ao: Double = 1.0): Int {
        at += p; normal += n; material += m; light += ao
        return at.size - 1
    }

    fun quad(a: Int, b: Int, c: Int, d: Int) {
        faces += intArrayOf(a, b, c)
        faces += intArrayOf(a, c, d)
    }

    /** Adds the mirror image; [swap] exchanges materials that belong to a side. */
    fun mirror(from: Int, fromFace: Int, swap: (Int) -> Int = { it }) {
        val n = at.size
        for (i in from until n) vertex(at[i].let { V3(-it.x, it.y, it.z) }, normal[i].let { V3(-it.x, it.y, it.z) }, swap(material[i]), light[i])
        for (i in fromFace until faces.size) faces += faces[i].let { f -> intArrayOf(f[0] - from + n, f[2] - from + n, f[1] - from + n) }
    }

    /** Moves every point by [to] and turns the normals along. */
    fun bend(to: (V3) -> V3) {
        val h = 1e-4
        for (i in at.indices) {
            val p = at[i]
            val a = (to(p + V3(h, 0.0, 0.0)) - to(p - V3(h, 0.0, 0.0))) * (0.5 / h)
            val b = (to(p + V3(0.0, h, 0.0)) - to(p - V3(0.0, h, 0.0))) * (0.5 / h)
            val c = (to(p + V3(0.0, 0.0, h)) - to(p - V3(0.0, 0.0, h))) * (0.5 / h)
            val n = normal[i]
            normal[i] = (b.cross(c) * n.x + c.cross(a) * n.y + a.cross(b) * n.z).normalized()
            at[i] = to(p)
        }
    }

    /** Vertices as columns of differences, which the APK's compression likes. */
    fun write(out: DataOutputStream) {
        check(at.size < 65536) { "$name has ${at.size} vertices" }
        out.writeUTF(name)
        out.writeInt(at.size)
        out.writeInt(faces.size)
        fun column(v: (Int) -> Int) {
            var last = 0
            for (i in at.indices) { val c = v(i); out.writeShort(c - last); last = c }
        }
        fun tenthsOfMm(v: Double) = Math.round(v * 10000).toInt().also { check(abs(it) < 32768) }
        column { tenthsOfMm(at[it].x) }
        column { tenthsOfMm(at[it].y - ORIGIN_Q) }
        column { tenthsOfMm(at[it].z) }
        // Octahedral normals.
        val oct = normal.map { n ->
            val s = abs(n.x) + abs(n.y) + abs(n.z)
            val a = n.x / s
            val b = n.y / s
            if (n.z >= 0) a to b else (1 - abs(b)) * (if (a < 0) -1 else 1) to (1 - abs(a)) * (if (b < 0) -1 else 1)
        }
        column { Math.round(oct[it].first * 32767).toInt() }
        column { Math.round(oct[it].second * 32767).toInt() }
        for (m in material) out.writeByte(m)
        for (l in light) out.writeByte(Math.round(l.coerceIn(0.0, 1.0) * 255).toInt())
        var last = 0
        for (f in faces) for (i in f) { out.writeShort(i - last); last = i }
    }

    companion object {
        const val ORIGIN_Q = 1.83
    }
}

fun pack(parts: List<Part>): ByteArray = ByteArrayOutputStream().also { bytes ->
    DataOutputStream(bytes).use { out ->
        out.writeInt(parts.size)
        parts.forEach { it.write(out) }
    }
}.toByteArray()

/** Direction from which an outline is drawn: u and v span the drawing, the third axis points into the car. */
class From(val origin: V3, val u: V3, val v: V3, val into: V3) {
    fun u(p: V3) = (p - origin).dot(u)
    fun v(p: V3) = (p - origin).dot(v)

    companion object {
        val RIGHT = From(V3(1.1, 0.0, 0.0), V3(0.0, 1.0, 0.0), V3(0.0, 0.0, 1.0), V3(-1.0, 0.0, 0.0))
        val FRONT = From(V3(0.0, -0.1, 0.0), V3(1.0, 0.0, 0.0), V3(0.0, 0.0, 1.0), V3(0.0, 1.0, 0.0))
        val REAR = From(V3(0.0, 3.8, 0.0), V3(1.0, 0.0, 0.0), V3(0.0, 0.0, 1.0), V3(0.0, -1.0, 0.0))
        val TOP = From(V3(0.0, 0.0, 1.7), V3(1.0, 0.0, 0.0), V3(0.0, 1.0, 0.0), V3(0.0, 0.0, -1.0))

        /** Looking at a corner of the car; u grows towards the side. [deg] is 0 for front or rear, 90 for the side. */
        fun corner(rear: Boolean, deg: Double, down: Double): From {
            val a = Math.toRadians(deg)
            val d = if (rear) -1.0 else 1.0
            val e = Math.toRadians(down)
            val level = V3(-sin(a), d * cos(a), 0.0)
            val into = level * cos(e) - V3(0.0, 0.0, sin(e))
            val v = level * sin(e) + V3(0.0, 0.0, cos(e))
            return From(V3(0.0, if (rear) 3.66 else 0.0, 0.0) - into * 1.5, V3(cos(a), d * sin(a), 0.0), v, into)
        }
    }
}

/** A rectangle with round corners. */
fun panel(u0: Double, v0: Double, u1: Double, v1: Double, r: Double, lean: Double = 0.0) = listOf(
    Triple(u1 - r, v1 - r, 0), Triple(u0 + r, v1 - r, 1), Triple(u0 + r, v0 + r, 2), Triple(u1 - r, v0 + r, 3),
).flatMap { (u, v, k) ->
    List(7) { val a = PI / 2 * (k + it / 6.0); val x = u + r * cos(a); Point(x, v + r * sin(a) + lean * (x - (u0 + u1) / 2)) }
}

/** The surface where [f] is zero. [f] is negative inside and about as large as the distance. */
class Surface(val f: (Double, Double, Double) -> Double) {
    private fun at(p: V3) = f(p.x, p.y, p.z)

    fun gradient(p: V3, e: Double = 0.002) = V3(
        f(p.x + e, p.y, p.z) - f(p.x - e, p.y, p.z),
        f(p.x, p.y + e, p.z) - f(p.x, p.y - e, p.z),
        f(p.x, p.y, p.z + e) - f(p.x, p.y, p.z - e),
    ) * (0.5 / e)

    /** Normal averaged over a few millimetres, so that creases catch the light instead of flickering. */
    fun normal(p: V3) = gradient(p, 0.006).normalized()

    /** How much of the surroundings is hidden by the car itself and the road: 1 is open. */
    fun openness(p: V3, n: V3): Double {
        val t = (if (abs(n.z) < 0.9) V3(0.0, 0.0, 1.0) else V3(1.0, 0.0, 0.0)).let { it - n * it.dot(n) }.normalized()
        val s = n.cross(t)
        var free = 0.0
        var all = 0.0
        for (ring in 0 until 3) for (k in 0 until 10) {
            val a = 2 * PI * (k + ring * 0.33) / 10
            val tilt = 0.28 + 0.42 * ring
            val d = n * cos(tilt) + t * (sin(tilt) * cos(a)) + s * (sin(tilt) * sin(a))
            val w = cos(tilt)
            all += w
            var open = 1.0
            for (r in doubleArrayOf(0.02, 0.045, 0.09, 0.17, 0.3, 0.5)) {
                val q = p + d * r + n * 0.004
                if (at(q) < 0) { open = minOf(1.0, 0.15 + r * 1.2); break }
                if (q.z < 0) { open = 0.45; break }
            }
            free += w * open
        }
        return free / all
    }

    fun hit(from: From, u: Double, v: Double, reach: Double = 1.6): V3? {
        val o = from.origin + from.u * u + from.v * v
        var t = 0.0
        while (t < reach) {
            val p = o + from.into * t
            val d = at(p)
            if (d < 0.0003) return p
            t += maxOf(0.55 * d, 0.0003)
        }
        return null
    }

    /** Surface nets: one vertex per grid cell the surface passes through, then moved exactly onto the surface. */
    fun skin(part: Part, lo: V3, hi: V3, cell: Double, keep: (V3) -> Boolean = { true }, material: (V3, V3) -> Int) {
        val nx = ceil((hi.x - lo.x) / cell).toInt()
        val ny = ceil((hi.y - lo.y) / cell).toInt()
        val nz = ceil((hi.z - lo.z) / cell).toInt()
        fun node(i: Int, j: Int, k: Int) = (i * (ny + 1) + j) * (nz + 1) + k
        val values = FloatArray((nx + 1) * (ny + 1) * (nz + 1))
        java.util.stream.IntStream.rangeClosed(0, nx).parallel().forEach { i ->
            for (j in 0..ny) for (k in 0..nz) values[node(i, j, k)] = f(lo.x + i * cell, lo.y + j * cell, lo.z + k * cell).toFloat()
        }
        class Found(val key: Int, val p: V3, val n: V3, val m: Int, val ao: Double)
        val found = java.util.stream.IntStream.range(0, nx).parallel().boxed().flatMap { i ->
            val out = ArrayList<Found>()
            for (j in 0 until ny) for (k in 0 until nz) {
                var x = 0.0
                var y = 0.0
                var z = 0.0
                var n = 0
                for (e in EDGES) {
                    val v0 = values[node(i + e[0], j + e[1], k + e[2])]
                    val v1 = values[node(i + e[3], j + e[4], k + e[5])]
                    if ((v0 < 0) == (v1 < 0)) continue
                    val t = (v0 / (v0 - v1)).toDouble()
                    x += e[0] + t * (e[3] - e[0]); y += e[1] + t * (e[4] - e[1]); z += e[2] + t * (e[5] - e[2]); n++
                }
                if (n == 0) continue
                var p = V3(lo.x + (i + x / n) * cell, lo.y + (j + y / n) * cell, lo.z + (k + z / n) * cell)
                p = settle(p)
                val normal = normal(p)
                out += Found(node(i, j, k), p, normal, material(p, normal), openness(p, normal))
            }
            out.stream()
        }.toList()
        val index = HashMap<Int, Int>()
        val first = part.faces.size
        for (v in found) if (keep(v.p)) index[v.key] = part.vertex(v.p, v.n, v.m, v.ao)
        fun quad(flip: Boolean, a: Int, b: Int, c: Int, d: Int) {
            val i = index[a] ?: return
            val j = index[b] ?: return
            val k = index[c] ?: return
            val l = index[d] ?: return
            // The shorter diagonal follows the shape better.
            val along = (part.at[i] - part.at[k]).length() <= (part.at[j] - part.at[l]).length()
            val q = if (along) intArrayOf(i, j, k, l) else intArrayOf(j, k, l, i)
            if (flip) part.quad(q[3], q[2], q[1], q[0]) else part.quad(q[0], q[1], q[2], q[3])
        }
        for (i in 0 until nx) for (j in 0 until ny) for (k in 0 until nz) {
            val inside = values[node(i, j, k)] < 0
            if (j > 0 && k > 0 && inside != values[node(i + 1, j, k)] < 0) quad(!inside, node(i, j - 1, k - 1), node(i, j, k - 1), node(i, j, k), node(i, j - 1, k))
            if (i > 0 && k > 0 && inside != values[node(i, j + 1, k)] < 0) quad(inside, node(i - 1, j, k - 1), node(i, j, k - 1), node(i, j, k), node(i - 1, j, k))
            if (i > 0 && j > 0 && inside != values[node(i, j, k + 1)] < 0) quad(!inside, node(i - 1, j - 1, k), node(i, j - 1, k), node(i, j, k), node(i - 1, j, k))
        }
        refine(part, first, 3, material)
    }

    /**
     * Splits triangles from [first] on until they follow the surface to within a millimetre. Whether an edge is split
     * depends on that edge alone, so neighbours always agree.
     */
    private fun refine(part: Part, first: Int, rounds: Int, material: (V3, V3) -> Int) {
        repeat(rounds) {
            val edges = HashMap<Long, Int>()
            fun key(a: Int, b: Int) = minOf(a, b).toLong() * 1_000_000 + maxOf(a, b)
            for (f in first until part.faces.size) part.faces[f].let { t -> for (k in 0..2) edges[key(t[k], t[(k + 1) % 3])] = -1 }
            class Middle(val key: Long, val p: V3, val n: V3, val ao: Double)
            val split = edges.keys.toList().parallelStream().map { e ->
                val a = (e / 1_000_000).toInt()
                val b = (e % 1_000_000).toInt()
                val length = (part.at[a] - part.at[b]).length()
                val m = (part.at[a] + part.at[b]) * 0.5
                if (length < 0.007) null else {
                    val p = settle(m)
                    val n = normal(p)
                    val turned = n.dot((part.normal[a] + part.normal[b]).normalized())
                    if ((p - m).length() > 0.0007 || turned < 0.9985 && length > 0.010) Middle(e, p, n, openness(p, n)) else null
                }
            }.toList().filterNotNull()
            if (split.isEmpty()) return
            for (m in split) edges[m.key] = part.vertex(m.p, m.n, material(m.p, m.n), m.ao)
            val old = part.faces.subList(first, part.faces.size).toList()
            while (part.faces.size > first) part.faces.removeAt(part.faces.size - 1)
            for (t in old) {
                val m = IntArray(3) { edges.getValue(key(t[it], t[(it + 1) % 3])) }
                when (m.count { it >= 0 }) {
                    0 -> part.faces += t
                    3 -> {
                        part.faces += intArrayOf(t[0], m[0], m[2]); part.faces += intArrayOf(m[0], t[1], m[1])
                        part.faces += intArrayOf(m[2], m[1], t[2]); part.faces += intArrayOf(m[0], m[1], m[2])
                    }
                    1 -> {
                        val k = m.indexOfFirst { it >= 0 }
                        part.faces += intArrayOf(t[k], m[k], t[(k + 2) % 3]); part.faces += intArrayOf(m[k], t[(k + 1) % 3], t[(k + 2) % 3])
                    }
                    else -> {
                        // k is the edge that stays whole.
                        val k = m.indexOfFirst { it < 0 }
                        val a = t[k]
                        val b = t[(k + 1) % 3]
                        val c = t[(k + 2) % 3]
                        val p = m[(k + 1) % 3]
                        val q = m[(k + 2) % 3]
                        part.faces += intArrayOf(p, c, q); part.faces += intArrayOf(a, b, p); part.faces += intArrayOf(a, p, q)
                    }
                }
            }
        }
    }

    private fun settle(from: V3): V3 {
        var p = from
        repeat(4) { val g = gradient(p); p -= g * (at(p) / maxOf(g.dot(g), 0.2)) }
        return p
    }

    /** Lays the area inside [outline] onto the surface, [level] steps above it. */
    fun decal(part: Part, from: From, outline: List<Point>, level: Int, material: Int, cell: Double = 0.03, lift: Double = 0.0025 + 0.0016 * level) =
        decals(part, from, listOf(outline), material, cell, lift)

    fun decals(part: Part, from: From, outlines: List<List<Point>>, material: Int, cell: Double, lift: Double) {
        val made = HashMap<Pair<Long, Long>, Int?>()
        val first = part.faces.size
        val base = part.at.size
        fun vertex(p: Point) = made.getOrPut(Math.round(p.u * 1e5) to Math.round(p.v * 1e5)) {
            hit(from, p.u, p.v)?.let { s -> normal(s).let { n -> part.vertex(s, n, material, openness(s, n)) } }
        }
        for (outline in outlines) {
            val i0 = floor(outline.minOf { it.u } / cell).toInt()
            val i1 = floor(outline.maxOf { it.u } / cell).toInt()
            val j0 = floor(outline.minOf { it.v } / cell).toInt()
            val j1 = floor(outline.maxOf { it.v } / cell).toInt()
            for (i in i0..i1) {
                val column = clip(clip(outline, 1.0, 0.0, i * cell), -1.0, 0.0, -(i + 1) * cell)
                if (column.size < 3) continue
                for (j in j0..j1) {
                    val piece = clip(clip(column, 0.0, 1.0, j * cell), 0.0, -1.0, -(j + 1) * cell)
                    for ((a, b, c) in triangulate(piece)) {
                        val x = vertex(a) ?: continue
                        val y = vertex(b) ?: continue
                        val z = vertex(c) ?: continue
                        if (x != y && y != z && x != z) part.faces += intArrayOf(x, y, z)
                    }
                }
            }
        }
        refine(part, first, 3) { _, _ -> material }
        for (i in base until part.at.size) part.at[i] += part.normal[i] * lift
    }

    companion object {
        /** The twelve edges of a cell as pairs of corners. */
        private val EDGES: List<IntArray> = buildList {
            for (p in 0..1) for (q in 0..1) {
                add(intArrayOf(0, p, q, 1, p, q))
                add(intArrayOf(p, 0, q, p, 1, q))
                add(intArrayOf(p, q, 0, p, q, 1))
            }
        }

        /** The part of a polygon where a*u + b*v >= c. */
        private fun clip(p: List<Point>, a: Double, b: Double, c: Double): List<Point> {
            val out = ArrayList<Point>()
            for (i in p.indices) {
                val s = p[i]
                val e = p[(i + 1) % p.size]
                val ds = a * s.u + b * s.v - c
                val de = a * e.u + b * e.v - c
                if (ds >= 0) out += s
                if ((ds >= 0) != (de >= 0)) (ds / (ds - de)).let { t -> out += Point(s.u + t * (e.u - s.u), s.v + t * (e.v - s.v)) }
            }
            return out
        }

        private fun triangulate(raw: List<Point>): List<Triple<Point, Point, Point>> {
            val p = raw.filterIndexed { i, a -> raw[(i + 1) % raw.size].let { hypot(it.u - a.u, it.v - a.v) > 1e-6 } }
            if (p.size < 3) return emptyList()
            fun cross(a: Point, b: Point, c: Point) = (b.u - a.u) * (c.v - a.v) - (b.v - a.v) * (c.u - a.u)
            val area = p.indices.sumOf { i -> val a = p[i]; val b = p[(i + 1) % p.size]; a.u * b.v - a.v * b.u }
            val left = (if (area > 0) p else p.reversed()).toMutableList()
            val out = ArrayList<Triple<Point, Point, Point>>()
            while (left.size > 3) {
                val n = left.size
                val ears = left.indices.filter { i ->
                    val a = left[(i + n - 1) % n]
                    val b = left[i]
                    val c = left[(i + 1) % n]
                    cross(a, b, c) > 1e-12 && left.none { m -> m !== a && m !== b && m !== c && cross(a, b, m) > 1e-12 && cross(b, c, m) > 1e-12 && cross(c, a, m) > 1e-12 }
                }
                // The fattest ear first; a flat corner is dropped without a triangle.
                val ear = ears.maxByOrNull { i ->
                    val a = left[(i + n - 1) % n]
                    val c = left[(i + 1) % n]
                    cross(a, left[i], c) / (square(a.u - c.u) + square(a.v - c.v) + 1e-12)
                }
                if (ear == null) {
                    left.removeAt(left.indices.minByOrNull { i -> abs(cross(left[(i + n - 1) % n], left[i], left[(i + 1) % n])) }!!)
                    continue
                }
                out += Triple(left[(ear + n - 1) % n], left[ear], left[(ear + 1) % n])
                left.removeAt(ear)
            }
            if (cross(left[0], left[1], left[2]) > 1e-12) out += Triple(left[0], left[1], left[2])
            return out
        }
    }
}
