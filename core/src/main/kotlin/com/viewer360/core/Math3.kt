package com.viewer360.core

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * World frame used everywhere: metres, origin on the ground under the centre of the car,
 * x to the right, y forward, z up.
 */
data class V3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = V3(x * s, y * s, z * s)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun normalized(): V3 {
        val l = length()
        return if (l < 1e-12) this else this * (1.0 / l)
    }
}

/** Column-major 4x4 matrices, the layout glUniformMatrix4fv expects. */
object Mat4 {
    val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (c in 0..3) for (r in 0..3) {
            var s = 0f
            for (k in 0..3) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
        return out
    }

    fun ortho(halfWidth: Double, halfHeight: Double, near: Double, far: Double): FloatArray {
        val m = FloatArray(16)
        m[0] = (1 / halfWidth).toFloat()
        m[5] = (1 / halfHeight).toFloat()
        m[10] = (-2 / (far - near)).toFloat()
        m[14] = (-(far + near) / (far - near)).toFloat()
        m[15] = 1f
        return m
    }

    fun perspective(fovYDeg: Double, aspect: Double, near: Double, far: Double): FloatArray {
        val f = 1 / tan(Math.toRadians(fovYDeg) / 2)
        val m = FloatArray(16)
        m[0] = (f / aspect).toFloat()
        m[5] = f.toFloat()
        m[10] = ((far + near) / (near - far)).toFloat()
        m[11] = -1f
        m[14] = (2 * far * near / (near - far)).toFloat()
        return m
    }

    fun lookAt(eye: V3, target: V3, up: V3): FloatArray {
        val f = (target - eye).normalized()
        val s = f.cross(up).normalized()
        val u = s.cross(f)
        return floatArrayOf(
            s.x.toFloat(), u.x.toFloat(), (-f.x).toFloat(), 0f,
            s.y.toFloat(), u.y.toFloat(), (-f.y).toFloat(), 0f,
            s.z.toFloat(), u.z.toFloat(), (-f.z).toFloat(), 0f,
            (-s.dot(eye)).toFloat(), (-u.dot(eye)).toFloat(), f.dot(eye).toFloat(), 1f,
        )
    }

    /** Applies [m] to a point and returns normalised device coordinates. */
    fun project(m: FloatArray, p: V3): V3 {
        val x = m[0] * p.x + m[4] * p.y + m[8] * p.z + m[12]
        val y = m[1] * p.x + m[5] * p.y + m[9] * p.z + m[13]
        val z = m[2] * p.x + m[6] * p.y + m[10] * p.z + m[14]
        val w = m[3] * p.x + m[7] * p.y + m[11] * p.z + m[15]
        return V3(x / w, y / w, z / w)
    }
}

internal fun rotateAbout(p: V3, pivot: V3, angleRad: Double): V3 {
    val c = cos(angleRad)
    val s = sin(angleRad)
    val dx = p.x - pivot.x
    val dy = p.y - pivot.y
    return V3(pivot.x + dx * c - dy * s, pivot.y + dx * s + dy * c, p.z)
}

internal fun smoothstep(t: Double): Double {
    val c = t.coerceIn(0.0, 1.0)
    return c * c * (3 - 2 * c)
}
