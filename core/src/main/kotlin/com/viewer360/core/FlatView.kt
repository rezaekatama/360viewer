package com.viewer360.core

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

enum class Lens {
    /** Straight lines stay straight; good up to roughly 110 degrees. */
    PINHOLE,

    /** Very wide panorama with upright verticals. */
    PANORAMA,

    /** The camera picture as delivered. */
    RAW,
}

data class ViewSpec(
    val camera: CameraId,
    val lens: Lens,
    val fovDeg: Double = 0.0,
    val yawOffsetDeg: Double = 0.0,
    /** Positive looks down. */
    val pitchDeg: Double = 0.0,
)

/** A corrected view out of a single camera, with the horizon levelled using the calibration. */
class FlatView(private val spec: ViewSpec, rig: CameraRig, aspect: Double, mirrored: Boolean) {
    private val cam = rig[spec.camera]
    private val flip = if (mirrored) -1.0 else 1.0
    private val yaw = Math.toRadians(spec.camera.nominalYawDeg + spec.yawOffsetDeg)
    private val ahead = V3(sin(yaw), cos(yaw), 0.0)
    private val right = V3(cos(yaw), -sin(yaw), 0.0)
    private val pitch = Math.toRadians(spec.pitchDeg)
    private val half = Math.toRadians(spec.fovDeg) / 2
    private val sx = if (spec.lens == Lens.PANORAMA) half else tan(half)
    private val sy = sx / aspect

    // RAW: crop rather than stretch when the pane is not 16:9.
    private val cropX: Double
    private val cropY: Double

    init {
        val a = cam.imageWidth / cam.imageHeight
        cropX = minOf(1.0, aspect / a)
        cropY = minOf(1.0, a / aspect)
    }

    private fun pixelAt(x: Double, y: Double): DoubleArray? = when (spec.lens) {
        Lens.RAW -> doubleArrayOf((0.5 + x * cropX / 2) * cam.imageWidth, (0.5 - y * cropY / 2) * cam.imageHeight)
        Lens.PANORAMA -> cam.projectDirection(
            right * sin(x * sx) + ahead * cos(x * sx) + V3(0.0, 0.0, y * sy - tan(pitch)),
        )
        Lens.PINHOLE -> {
            val up = y * sy
            cam.projectDirection(
                right * (x * sx) + ahead * (cos(pitch) + up * sin(pitch)) + V3(0.0, 0.0, up * cos(pitch) - sin(pitch)),
            )
        }
    }

    /** Screen position (-1..1) of a world point, or null when it is outside what this view can show. */
    fun project(p: V3): V3? {
        val x: Double
        val y: Double
        when (spec.lens) {
            Lens.RAW -> {
                val q = cam.project(p) ?: return null
                x = (q[0] / cam.imageWidth - 0.5) * 2 / cropX
                y = (0.5 - q[1] / cam.imageHeight) * 2 / cropY
            }
            Lens.PANORAMA -> {
                val d = p - cam.position
                val r = d.dot(right)
                val f = d.dot(ahead)
                val h = hypot(r, f)
                if (h < 1e-3) return null
                x = atan2(r, f) / sx
                y = (d.z / h + tan(pitch)) / sy
            }
            Lens.PINHOLE -> {
                val d = p - cam.position
                val f = d.dot(ahead)
                val depth = f * cos(pitch) - d.z * sin(pitch)
                if (depth < 0.05) return null
                x = d.dot(right) / depth / sx
                y = (f * sin(pitch) + d.z * cos(pitch)) / depth / sy
            }
        }
        if (abs(x) > 1.6 || abs(y) > 2.5) return null
        return V3(x * flip, y, 0.0)
    }

    fun mesh(columns: Int = 64, rows: Int = 40): Mesh {
        val v = FloatArray((columns + 1) * (rows + 1) * VertexFormat.TEXTURED.floats)
        val ok = BooleanArray((columns + 1) * (rows + 1))
        for (r in 0..rows) for (c in 0..columns) {
            val i = r * (columns + 1) + c
            val x = 2.0 * c / columns - 1
            val y = 2.0 * r / rows - 1
            val px = pixelAt(x, y) ?: continue
            val o = i * VertexFormat.TEXTURED.floats
            v[o] = (x * flip).toFloat(); v[o + 1] = y.toFloat()
            v[o + 3] = (px[0] / cam.imageWidth).toFloat(); v[o + 4] = (px[1] / cam.imageHeight).toFloat()
            v[o + 5] = if (spec.lens == Lens.RAW) 1f else cam.coverage(px[0], px[1]).toFloat()
            ok[i] = true
        }
        val idx = ArrayList<Short>()
        for (r in 0 until rows) for (c in 0 until columns) {
            val i = r * (columns + 1) + c
            val quad = intArrayOf(i, i + 1, i + columns + 2, i + columns + 1)
            if (quad.all { ok[it] }) for (k in intArrayOf(0, 1, 2, 0, 2, 3)) idx.add(quad[k].toShort())
        }
        return Mesh(VertexFormat.TEXTURED, v, idx.toShortArray())
    }
}
