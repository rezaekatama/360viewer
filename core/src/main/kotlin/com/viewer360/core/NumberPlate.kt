package com.viewer360.core

import kotlin.math.hypot

/** What is written on the number plates. Empty text leaves them blank. */
data class NumberPlate(
    val text: String = "",
    /** Month and year like on Indonesian plates, "05.27", or empty. */
    val expiry: String = "",
    /** Black on white, as issued since 2022, instead of white on black. */
    val white: Boolean = false,
) {
    val blank get() = text.isEmpty() && expiry.isEmpty() && !white

    companion object {
        const val MAX_LENGTH = 11
        private val INDONESIAN = Regex("([A-Z]{1,2}) ?([0-9]{1,4}) ?([A-Z]{0,3})")
        private val MONTH_YEAR = listOf(Regex("([0-9]{1,2})[^0-9]+(?:20)?([0-9]{2})"), Regex("([0-9]{2})(?:20)?([0-9]{2})"))

        /** Capitals, digits and single spaces; the usual groups are told apart if they were typed without spaces. */
        fun cleanText(typed: String): String {
            val t = typed.uppercase().replace(Regex("[^A-Z0-9]+"), " ").trim()
            val parts = INDONESIAN.matchEntire(t)?.groupValues?.drop(1)?.filter { it.isNotEmpty() }
            return (parts?.joinToString(" ") ?: t).take(MAX_LENGTH).trim()
        }

        /** "MM.YY", empty for nothing, null if [typed] is not a month and a year. */
        fun cleanExpiry(typed: String): String? {
            val t = typed.trim()
            if (t.isEmpty()) return ""
            val (month, year) = MONTH_YEAR.firstNotNullOfOrNull { it.matchEntire(t) }?.destructured ?: return null
            return if (month.toInt() in 1..12) month.padStart(2, '0') + "." + year else null
        }
    }
}

/** Boards with raised-looking lettering, in front of the blank ones of the car model. */
internal class PlateMesh(private val plate: NumberPlate, private val opacity: Float) {
    private val v = ArrayList<Float>()
    private val faces = ArrayList<Short>()

    /** A board seen from the front or from behind; [at] is its centre, [size] stretches it. */
    private inner class Side(val at: V3, val front: Boolean, val size: Double) {
        private val out = if (front) 1.0 else -1.0

        fun polygon(p: List<Pair<Double, Double>>, lift: Double, c: Rgba) {
            val first = v.size / VertexFormat.LIT.floats
            for ((a, b) in p) {
                // Whoever reads the front plate has the car's right on the left.
                val x = at.x - out * a * size
                for (f in doubleArrayOf(x, at.y + out * lift, at.z + b * size, 0.0, out, 0.0)) v += f.toFloat()
                v += c.r; v += c.g; v += c.b; v += opacity
                // Hardly mirrors anything, and shines a little by itself so that it stays readable in the shade.
                v += 0.02f; v += 0.35f; v += 0.9f
            }
            for (i in 1 until p.size - 1) { faces += first.toShort(); faces += (first + i).toShort(); faces += (first + i + 1).toShort() }
        }

        fun box(a0: Double, b0: Double, a1: Double, b1: Double, lift: Double, c: Rgba) =
            polygon(listOf(a0 to b0, a1 to b0, a1 to b1, a0 to b1), lift, c)
    }

    fun build(places: List<Triple<V3, Boolean, Double>>): Mesh {
        val board = if (plate.white) WHITE else BLACK
        val ink = if (plate.white) BLACK else WHITE
        for ((at, front, size) in places) Side(at, front, size).run {
            box(-HALF_WIDTH, -HALF_HEIGHT, HALF_WIDTH, HALF_HEIGHT, 0.0, board)
            val (w, h, t) = Triple(HALF_WIDTH - 0.006, HALF_HEIGHT - 0.006, 0.003)
            box(-w, h - t, w, h, LIFT, ink); box(-w, -h, w, -h + t, LIFT, ink)
            box(-w, -h, -w + t, h, LIFT, ink); box(w - t, -h, w, h, LIFT, ink)
            if (plate.expiry.isEmpty()) write(plate.text, 0.0, 0.080, ink)
            else {
                write(plate.text, 0.013, 0.067, ink)
                write(plate.expiry, -0.0425, 0.020, ink)
            }
        }
        return Mesh(VertexFormat.LIT, v.toFloatArray(), faces.toShortArray())
    }

    private fun Side.write(text: String, middle: Double, height: Double, ink: Rgba) {
        val s = height / (1 + STROKE)
        fun width(c: Char) = GLYPHS[c]?.let { g -> g.maxOf { l -> l.maxOf { it.first } } + STROKE } ?: SPACE
        val total = text.sumOf { width(it) + GAP } - GAP
        val narrow = minOf(1.0, 2 * (HALF_WIDTH - 0.018) / maxOf(total * s, 1e-6))
        var a = -total / 2
        for (c in text) {
            for (line in GLYPHS[c].orEmpty()) for (piece in thick(line)) {
                polygon(piece.map { (x, y) -> (a + STROKE / 2 + x) * s * narrow to middle + (y - 0.5) * s }, LIFT, ink)
            }
            a += width(c) + GAP
        }
    }

    companion object {
        const val HALF_WIDTH = 0.215
        const val HALF_HEIGHT = 0.066
        private const val LIFT = 0.0025
        private const val STROKE = 0.16
        private const val GAP = 0.13
        private const val SPACE = 0.20
        private const val ROUND = 0.17

        /** The point on plates is raised. */
        const val DECIMAL_POINT = '\u2024'
        private val BLACK = Rgba(0.025f, 0.025f, 0.03f)
        private val WHITE = Rgba(0.93f, 0.93f, 0.92f)

        /** [text] as quads with letters 1 high, starting at 0, and its width. */
        fun lettering(text: String): Pair<List<List<Pair<Double, Double>>>, Double> {
            val s = 1 / (1 + STROKE)
            val out = ArrayList<List<Pair<Double, Double>>>()
            var a = 0.0
            for (c in text) {
                val lines = GLYPHS[c]
                for (line in lines.orEmpty()) for (piece in thick(line)) out += piece.map { (x, y) -> (a + STROKE / 2 + x) * s to (STROKE / 2 + y) * s }
                a += (lines?.maxOf { l -> l.maxOf { it.first } }?.plus(STROKE) ?: SPACE) + GAP
            }
            return out to maxOf(0.0, a - GAP) * s
        }

        /** Quads along a line, joined at the corners and extended by half their width at open ends. */
        private fun thick(line: List<Pair<Double, Double>>): List<List<Pair<Double, Double>>> {
            val closed = line.first() == line.last()
            val n = line.size
            val half = STROKE / 2
            fun direction(i: Int): Pair<Double, Double> {
                val (a, b) = line[i] to line[i + 1]
                val l = hypot(b.first - a.first, b.second - a.second)
                return (b.first - a.first) / l to (b.second - a.second) / l
            }
            val sides = List(n) { i ->
                val before = if (i > 0) direction(i - 1) else if (closed) direction(n - 2) else null
                val after = if (i < n - 1) direction(i) else if (closed) direction(0) else null
                val d = before ?: after!!
                val e = after ?: before!!
                // Across the bisector; pointed corners are cut off.
                var nx = -(d.second + e.second)
                var ny = d.first + e.first
                val l = hypot(nx, ny).coerceAtLeast(1e-6)
                nx /= l; ny /= l
                val k = half * minOf(1.5, 1 / maxOf(0.1, -nx * d.second + ny * d.first))
                val push = if (before == null) -half else if (after == null) half else 0.0
                val (x, y) = line[i].first + d.first * push to line[i].second + d.second * push
                (x + nx * k to y + ny * k) to (x - nx * k to y - ny * k)
            }
            return List(n - 1) { listOf(sides[it].first, sides[it].second, sides[it + 1].second, sides[it + 1].first) }
        }

        /** Corners in units of the letter height; "r" rounds one, "o" at the end closes the line. */
        private fun parse(text: String): List<Pair<Double, Double>> {
            val words = text.split(" ")
            val closed = words.last() == "o"
            val corners = words.filter { it != "o" }.map { w -> w.trimEnd('r').split(",").let { it[0].toDouble() to it[1].toDouble() } to w.endsWith("r") }
            val out = ArrayList<Pair<Double, Double>>()
            for ((i, corner) in corners.withIndex()) {
                val (p, round) = corner
                if (!round) { out += p; continue }
                fun towards(q: Pair<Double, Double>): Pair<Double, Double> {
                    val l = hypot(q.first - p.first, q.second - p.second)
                    val t = minOf(ROUND, l / 2) / l
                    return p.first + (q.first - p.first) * t to p.second + (q.second - p.second) * t
                }
                val a = towards(corners[(i + corners.size - 1) % corners.size].first)
                val b = towards(corners[(i + 1) % corners.size].first)
                for (k in 0..6) {
                    val t = k / 6.0
                    val (u, v, w) = Triple((1 - t) * (1 - t), 2 * t * (1 - t), t * t)
                    out += u * a.first + v * p.first + w * b.first to u * a.second + v * p.second + w * b.second
                }
            }
            if (closed) out += out.first()
            // Neighbouring curves may meet in one point.
            return out.filterIndexed { i, p -> i == 0 || hypot(p.first - out[i - 1].first, p.second - out[i - 1].second) > 1e-6 }
        }

        /** Drawn for this app after the look of Indonesian plates: narrow, with rounded corners. */
        private val GLYPHS: Map<Char, List<List<Pair<Double, Double>>>> by lazy {
            mapOf(
                '0' to "0,0r 0,1r 0.42,1r 0.42,0r o",
                '1' to "0,0.76 0.17,1 0.17,0",
                '2' to "0,0.76 0,1r 0.42,1r 0.42,0.56r 0,0.22 0,0 0.42,0",
                '3' to "0,0.80 0,1r 0.42,1r 0.42,0.52r 0.16,0.52;0.16,0.52 0.42,0.52r 0.42,0r 0,0r 0,0.20",
                '4' to "0.33,0 0.33,1 0.25,1 0,0.26 0.45,0.26",
                '5' to "0.40,1 0.02,1 0.02,0.57 0.42,0.57r 0.42,0r 0,0r 0,0.20",
                '6' to "0.42,0.80 0.42,1r 0,1r 0,0r 0.42,0r 0.42,0.57r 0,0.57",
                '7' to "0,1 0.42,1 0.42,0.88 0.15,0",
                '8' to "0,0r 0,1r 0.42,1r 0.42,0r o;0,0.52 0.42,0.52",
                '9' to "0,0.20 0,0r 0.42,0r 0.42,1r 0,1r 0,0.43r 0.42,0.43",
                'A' to "0,0 0.20,1 0.28,1 0.48,0;0.08,0.27 0.40,0.27",
                'B' to "0,0 0,1 0.39,1r 0.39,0.53r 0,0.53;0.18,0.53 0.43,0.53r 0.43,0r 0,0",
                'C' to "0.42,0.76 0.42,1r 0,1r 0,0r 0.42,0r 0.42,0.24",
                'D' to "0,0 0,1 0.42,1r 0.42,0r 0,0",
                'E' to "0.38,1 0,1 0,0 0.38,0;0,0.52 0.32,0.52",
                'F' to "0.38,1 0,1 0,0;0,0.50 0.32,0.50",
                'G' to "0.42,0.78 0.42,1r 0,1r 0,0r 0.42,0r 0.42,0.47 0.25,0.47",
                'H' to "0,0 0,1;0.42,0 0.42,1;0,0.52 0.42,0.52",
                'I' to "0,0 0,1",
                'J' to "0.38,1 0.38,0r 0,0r 0,0.24",
                'K' to "0,0 0,1;0.42,1 0.02,0.42;0.16,0.60 0.44,0",
                'L' to "0,1 0,0 0.38,0",
                'M' to "0,0 0,1 0.07,1 0.29,0.38 0.51,1 0.58,1 0.58,0",
                'N' to "0,0 0,1 0.06,1 0.38,0 0.44,0 0.44,1",
                'O' to "0,0r 0,1r 0.44,1r 0.44,0r o",
                'P' to "0,0 0,1 0.42,1r 0.42,0.45r 0,0.45",
                'Q' to "0,0r 0,1r 0.44,1r 0.44,0r o;0.26,0.26 0.46,-0.02",
                'R' to "0,0 0,1 0.42,1r 0.42,0.46r 0,0.46;0.20,0.46 0.44,0",
                'S' to "0.42,0.79 0.42,1r 0,1r 0,0.53r 0.42,0.53r 0.42,0r 0,0r 0,0.21",
                'T' to "0,1 0.44,1;0.22,1 0.22,0",
                'U' to "0,1 0,0r 0.42,0r 0.42,1",
                'V' to "0,1 0.20,0 0.26,0 0.46,1",
                'W' to "0,1 0.14,0 0.19,0 0.33,0.80 0.47,0 0.52,0 0.66,1",
                'X' to "0,0 0.44,1;0,1 0.44,0",
                'Y' to "0,1 0.22,0.44 0.44,1;0.22,0.44 0.22,0",
                'Z' to "0,1 0.42,1 0.42,0.90 0,0.10 0,0 0.42,0",
                '.' to "0,0.44 0.02,0.44",
                // Not on plates: decimal comma, decimal point and metres.
                ',' to "0.05,0.05 0,-0.12",
                DECIMAL_POINT to "0,0 0.02,0",
                'm' to "0,0 0,0.60;0,0.60 0.34,0.60r 0.34,0;0.34,0.60 0.68,0.60r 0.68,0",
            ).mapValues { (_, g) -> g.split(";").map(::parse) }
        }
    }
}
