package com.viewer360.core

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sqrt

/** Brightness picture, row by row, 0..255. */
class GrayImage(val width: Int, val height: Int, val data: FloatArray) {
    init {
        require(data.size == width * height) { "Picture data does not match ${width}x$height" }
    }

    fun inside(x: Double, y: Double, margin: Double = 0.0) =
        x >= margin && y >= margin && x <= width - 1 - margin && y <= height - 1 - margin

    /** Bilinear sample; the position has to be [inside]. */
    fun at(x: Double, y: Double): Float {
        val xi = x.toInt().coerceAtMost(width - 2)
        val yi = y.toInt().coerceAtMost(height - 2)
        val fx = (x - xi).toFloat()
        val fy = (y - yi).toFloat()
        val i = yi * width + xi
        val top = data[i] + (data[i + 1] - data[i]) * fx
        val bottom = data[i + width] + (data[i + width + 1] - data[i + width]) * fx
        return top + (bottom - top) * fy
    }

    fun half(): GrayImage {
        val w = width / 2
        val h = height / 2
        return GrayImage(w, h, FloatArray(w * h) { i ->
            val s = i / w * 2 * width + i % w * 2
            (data[s] + data[s + 1] + data[s + width] + data[s + width + 1]) / 4
        })
    }
}

/** What the four cameras saw at one moment. Pictures are upright and as wide as the camera sees, at any resolution. */
class FrameSet(val images: Map<CameraId, GrayImage>) {
    operator fun get(id: CameraId) = images.getValue(id)

    companion object {
        /** The packed RGB picture at half its size, or at a quarter and so on until it is no wider than [most]. */
        fun reduced(rgb: IntArray, width: Int, height: Int, most: Int): Triple<IntArray, Int, Int> {
            if (width <= most) return Triple(rgb, width, height)
            val w = width / 2
            val h = height / 2
            val out = IntArray(w * h) { i ->
                val s = i / w * 2 * width + i % w * 2
                val a = rgb[s]
                val b = rgb[s + 1]
                val c = rgb[s + width]
                val d = rgb[s + width + 1]
                fun mean(shift: Int) = ((a shr shift and 255) + (b shr shift and 255) + (c shr shift and 255) + (d shr shift and 255) + 2) / 4 shl shift
                mean(16) or mean(8) or mean(0)
            }
            return reduced(out, w, h, most)
        }

        /** Splits a combined picture, given as packed RGB, into the cameras. */
        fun fromGrid(rgb: IntArray, width: Int, height: Int, layout: GridLayout, wanted: Collection<CameraId> = CameraId.entries): FrameSet {
            val w = width / 2
            val h = height / 2
            return FrameSet(wanted.associateWith { id ->
                val q = layout.quadrants[id.ordinal]
                val x0 = q % 2 * w
                val y0 = q / 2 * h
                val flip = id in layout.mirrored
                GrayImage(w, h, FloatArray(w * h) { i ->
                    val x = i % w
                    val c = rgb[(y0 + i / w) * width + x0 + if (flip) w - 1 - x else x]
                    ((c shr 16 and 255) * 0.299 + (c shr 8 and 255) * 0.587 + (c and 255) * 0.114).toFloat()
                })
            })
        }
    }
}

/** A picture at successively halved resolutions, for following points over longer distances. */
internal class Pyramid(image: GrayImage) {
    val levels = generateSequence(image) { it.half() }.take(LEVELS).toList()

    private companion object {
        const val LEVELS = 4
    }
}

/** Position of one point in two pictures, in pixels of those pictures. */
internal class Track(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
    val length get() = hypot(x1 - x0, y1 - y0)
}

/** Finds distinctive points and follows them to the next picture (Shi-Tomasi and Lucas-Kanade). */
internal object PointTracker {
    private const val RADIUS = 7
    private const val CELL = 24
    private const val MIN_CORNER = 12.0

    fun detect(img: GrayImage, usable: (Double, Double) -> Boolean) = detect(img, CELL, usable)

    /** At most one point per square of [cell] pixels, spread over everything [usable] accepts. */
    fun detect(img: GrayImage, cell: Int, usable: (Double, Double) -> Boolean): List<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        val r = 3
        for (cy in RADIUS + 2 until img.height - RADIUS - 2 - cell step cell) {
            for (cx in RADIUS + 2 until img.width - RADIUS - 2 - cell step cell) {
                if (!usable(cx + cell / 2.0, cy + cell / 2.0)) continue
                var best = 0.0
                var bx = 0
                var by = 0
                for (y in cy until cy + cell step 2) for (x in cx until cx + cell step 2) {
                    var xx = 0.0
                    var yy = 0.0
                    var xy = 0.0
                    for (v in y - r..y + r) for (u in x - r..x + r) {
                        val i = v * img.width + u
                        val gx = (img.data[i + 1] - img.data[i - 1]) / 2.0
                        val gy = (img.data[i + img.width] - img.data[i - img.width]) / 2.0
                        xx += gx * gx; yy += gy * gy; xy += gx * gy
                    }
                    val d = xx - yy
                    val weaker = (xx + yy - sqrt(d * d + 4 * xy * xy)) / 2 / ((2 * r + 1) * (2 * r + 1))
                    if (weaker > best) {
                        best = weaker; bx = x; by = y
                    }
                }
                if (best > MIN_CORNER && usable(bx.toDouble(), by.toDouble())) out += doubleArrayOf(bx.toDouble(), by.toDouble())
            }
        }
        return out
    }

    /** Follows points from [a] to [b]; those that do not lead back to where they started are dropped. */
    fun follow(a: Pyramid, b: Pyramid, points: List<DoubleArray>): List<Track> = points.mapNotNull { p ->
        val q = flow(a, b, p[0], p[1]) ?: return@mapNotNull null
        val back = flow(b, a, q[0], q[1]) ?: return@mapNotNull null
        if (hypot(back[0] - p[0], back[1] - p[1]) > 0.4) null else Track(p[0], p[1], q[0], q[1])
    }

    /** How much the surroundings of a followed point have changed, as a fraction of their contrast. */
    fun change(a: GrayImage, b: GrayImage, t: Track): Double {
        val n = (2 * RADIUS + 1) * (2 * RADIUS + 1)
        if (!a.inside(t.x0, t.y0, RADIUS + 1.0) || !b.inside(t.x1, t.y1, RADIUS + 1.0)) return 1.0
        val p = DoubleArray(n)
        val q = DoubleArray(n)
        var k = 0
        for (v in -RADIUS..RADIUS) for (u in -RADIUS..RADIUS) {
            p[k] = a.at(t.x0 + u, t.y0 + v).toDouble()
            q[k++] = b.at(t.x1 + u, t.y1 + v).toDouble()
        }
        val mp = p.average()
        val mq = q.average()
        var contrast = 0.0
        var difference = 0.0
        for (i in 0 until n) {
            val c = p[i] - mp
            val d = c - (q[i] - mq)
            contrast += c * c; difference += d * d
        }
        return sqrt(difference / maxOf(1e-6, contrast))
    }

    /**
     * How well a point can be told from its neighbours in the worst direction compared to the best one, 0..1. Close to 0
     * on a straight line, where following only notices movement across it.
     */
    fun distinctness(img: GrayImage, x: Double, y: Double): Double {
        if (!img.inside(x, y, RADIUS + 1.0)) return 0.0
        var xx = 0.0
        var yy = 0.0
        var xy = 0.0
        for (v in -RADIUS..RADIUS) for (u in -RADIUS..RADIUS) {
            val gx = (img.at(x + u + 1, y + v) - img.at(x + u - 1, y + v)) / 2.0
            val gy = (img.at(x + u, y + v + 1) - img.at(x + u, y + v - 1)) / 2.0
            xx += gx * gx; yy += gy * gy; xy += gx * gy
        }
        val root = sqrt((xx - yy) * (xx - yy) + 4 * xy * xy)
        return (xx + yy - root) / maxOf(1e-6, xx + yy + root)
    }

    private fun flow(a: Pyramid, b: Pyramid, x: Double, y: Double): DoubleArray? {
        var dx = 0.0
        var dy = 0.0
        val n = (2 * RADIUS + 1) * (2 * RADIUS + 1)
        val gx = DoubleArray(n)
        val gy = DoubleArray(n)
        val t = DoubleArray(n)
        for (level in a.levels.indices.reversed()) {
            val s = 1.0 / (1 shl level)
            val ia = a.levels[level]
            val ib = b.levels[level]
            // Pixel centres: halving maps position x to (x + 0.5) / 2 - 0.5.
            val px = (x + 0.5) * s - 0.5
            val py = (y + 0.5) * s - 0.5
            dx *= 2; dy *= 2
            if (!ia.inside(px, py, RADIUS + 1.0)) {
                if (level == 0) return null
                continue
            }
            var xx = 0.0
            var yy = 0.0
            var xy = 0.0
            var k = 0
            for (v in -RADIUS..RADIUS) for (u in -RADIUS..RADIUS) {
                gx[k] = (ia.at(px + u + 1, py + v) - ia.at(px + u - 1, py + v)) / 2.0
                gy[k] = (ia.at(px + u, py + v + 1) - ia.at(px + u, py + v - 1)) / 2.0
                t[k] = ia.at(px + u, py + v).toDouble()
                xx += gx[k] * gx[k]; yy += gy[k] * gy[k]; xy += gx[k] * gy[k]
                k++
            }
            val mean = t.average()
            val det = xx * yy - xy * xy
            if (det < 1e-3 * n * n) {
                if (level == 0) return null
                continue
            }
            for (iteration in 0 until 12) {
                if (!ib.inside(px + dx, py + dy, RADIUS + 1.0)) {
                    if (level == 0) return null
                    break
                }
                var sum = 0.0
                for (v in -RADIUS..RADIUS) for (u in -RADIUS..RADIUS) sum += ib.at(px + dx + u, py + dy + v)
                // Exposure differs between pictures, so compare against the respective average.
                val shift = sum / n - mean
                var ex = 0.0
                var ey = 0.0
                k = 0
                for (v in -RADIUS..RADIUS) for (u in -RADIUS..RADIUS) {
                    val e = t[k] - (ib.at(px + dx + u, py + dy + v) - shift)
                    ex += e * gx[k]; ey += e * gy[k]
                    k++
                }
                val mx = (yy * ex - xy * ey) / det
                val my = (xx * ey - xy * ex) / det
                dx += mx; dy += my
                if (abs(mx) + abs(my) < 0.01) break
            }
        }
        return doubleArrayOf(x + dx, y + dy)
    }
}

/** Smooth random pattern with a feature size of one unit, -1..1. */
internal fun valueNoise(x: Double, y: Double, seed: Int): Double {
    val xi = floor(x)
    val yi = floor(y)
    fun corner(dx: Int, dy: Int): Double {
        var h = (xi.toInt() + dx) * 374761393 + (yi.toInt() + dy) * 668265263 + seed * 1274126177
        h = (h xor (h ushr 13)) * 1274126177
        return ((h xor (h ushr 16)) and 0xffff) / 32767.5 - 1
    }
    val fx = smoothstep(x - xi)
    val fy = smoothstep(y - yi)
    val a = corner(0, 0) + (corner(1, 0) - corner(0, 0)) * fx
    val b = corner(0, 1) + (corner(1, 1) - corner(0, 1)) * fx
    return a + (b - a) * fy
}
