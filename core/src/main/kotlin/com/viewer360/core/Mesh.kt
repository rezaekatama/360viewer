package com.viewer360.core

enum class VertexFormat(val floats: Int) {
    /** position xyz, camera picture uv (0..1), weight */
    TEXTURED(6),

    /** position xyz, colour rgba */
    COLORED(7),
}

/** Immutable vertex data. Renderers may cache GPU buffers per instance. */
class Mesh(val format: VertexFormat, val vertices: FloatArray, val indices: ShortArray) {
    val isEmpty get() = indices.isEmpty()
}

data class Rgba(val r: Float, val g: Float, val b: Float, val a: Float = 1f) {
    fun shaded(k: Double) = Rgba((r * k).toFloat().coerceIn(0f, 1f), (g * k).toFloat().coerceIn(0f, 1f), (b * k).toFloat().coerceIn(0f, 1f), a)
    fun alpha(v: Float) = Rgba(r, g, b, v)
}

/** Collects coloured quads and triangles in world space. */
class ColorMeshBuilder {
    private val v = ArrayList<Float>()
    private val idx = ArrayList<Short>()
    private var count = 0

    fun vertex(p: V3, c: Rgba): Int {
        v.add(p.x.toFloat()); v.add(p.y.toFloat()); v.add(p.z.toFloat())
        v.add(c.r); v.add(c.g); v.add(c.b); v.add(c.a)
        return count++
    }

    fun triangle(a: V3, b: V3, c: V3, col: Rgba) {
        val i = vertex(a, col); vertex(b, col); vertex(c, col)
        for (k in 0..2) idx.add((i + k).toShort())
    }

    fun quad(a: V3, b: V3, c: V3, d: V3, col: Rgba, colFar: Rgba = col) {
        val i = vertex(a, col); vertex(b, col); vertex(c, colFar); vertex(d, colFar)
        for (k in intArrayOf(0, 1, 2, 0, 2, 3)) idx.add((i + k).toShort())
    }

    fun build() = Mesh(VertexFormat.COLORED, v.toFloatArray(), idx.toShortArray())
}

/** Re-expresses a world-space coloured mesh in screen space through [map]; triangles that leave the view are dropped. */
fun Mesh.mapPositions(map: (V3) -> V3?): Mesh {
    val stride = format.floats
    val out = vertices.copyOf()
    val ok = BooleanArray(vertices.size / stride)
    for (i in ok.indices) {
        val o = i * stride
        val q = map(V3(vertices[o].toDouble(), vertices[o + 1].toDouble(), vertices[o + 2].toDouble())) ?: continue
        out[o] = q.x.toFloat(); out[o + 1] = q.y.toFloat(); out[o + 2] = q.z.toFloat()
        ok[i] = true
    }
    val kept = ArrayList<Short>(indices.size)
    for (t in indices.indices step 3) {
        if ((0..2).all { ok[indices[t + it].toInt() and 0xffff] }) for (k in 0..2) kept.add(indices[t + k])
    }
    return Mesh(format, out, kept.toShortArray())
}
