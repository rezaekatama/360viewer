package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class GeometryTest {
    private val rig = CameraRig.nominal()

    @Test
    fun `front camera sees right-hand things on the right and the ground below the horizon`() {
        val cam = rig[CameraId.FRONT]
        val right = cam.project(V3(1.0, 5.0, 0.0))!!
        val left = cam.project(V3(-1.0, 5.0, 0.0))!!
        assertTrue(right[0] > left[0])
        val near = cam.project(V3(0.0, 3.5, 0.0))!!
        val far = cam.project(V3(0.0, 30.0, 0.0))!!
        assertTrue("nearer ground must be lower in the picture", near[1] > far[1])
    }

    @Test
    fun `side and rear cameras are oriented as seen from outside the car`() {
        // Left camera: the car's front is on the right of its picture. Right camera: on the left.
        val l = rig[CameraId.LEFT]
        assertTrue(l.project(V3(-3.0, 3.0, 0.0))!![0] > l.project(V3(-3.0, -2.0, 0.0))!![0])
        val r = rig[CameraId.RIGHT]
        assertTrue(r.project(V3(3.0, 3.0, 0.0))!![0] < r.project(V3(3.0, -2.0, 0.0))!![0])
        // Rear camera looks back, so the car's right side is on the left of its picture.
        val b = rig[CameraId.REAR]
        assertTrue(b.project(V3(1.0, -5.0, 0.0))!![0] < b.project(V3(-1.0, -5.0, 0.0))!![0])
    }

    @Test
    fun `unproject inverts project with distortion and roll`() {
        val cam = FisheyeCamera(V3(0.3, 2.0, 1.0), 20.0, 35.0, 7.0, 362.0, 0.02, -0.003, 651.0, 352.0)
        for (px in listOf(60.0, 400.0, 651.0, 1200.0)) for (py in listOf(30.0, 352.0, 690.0)) {
            val q = cam.project(cam.position + cam.unproject(px, py) * 3.0)!!
            assertEquals(px, q[0], 1e-3)
            assertEquals(py, q[1], 1e-3)
        }
    }

    @Test
    fun `weights cover the ground around the car completely`() {
        val shape = BowlShape()
        var x = -4.5
        while (x <= 4.5) {
            var y = -6.0
            while (y <= 6.0) {
                val outside = abs(x) > rig.car.halfWidth + 0.15 || abs(y) > rig.car.halfLength + 0.15
                if (outside) {
                    val sum = SurroundModel.blendWeights(V3(x, y, 0.0), rig, shape).sum()
                    assertEquals("hole at $x,$y", 1.0, sum, 1e-6)
                }
                y += 0.25
            }
            x += 0.25
        }
    }

    @Test
    fun `texture coordinates of the ground point at the right pixel`() {
        val mesh = SurroundModel.build(rig).getValue(CameraId.LEFT)
        val cam = rig[CameraId.LEFT]
        val n = VertexFormat.TEXTURED.floats
        assertTrue(mesh.indices.isNotEmpty())
        for (i in 0 until mesh.vertices.size / n step 37) {
            val o = i * n
            val q = cam.project(V3(mesh.vertices[o].toDouble(), mesh.vertices[o + 1].toDouble(), mesh.vertices[o + 2].toDouble()))!!
            assertEquals(q[0] / 1280, mesh.vertices[o + 3].toDouble(), 1e-3)
            assertEquals(q[1] / 720, mesh.vertices[o + 4].toDouble(), 1e-3)
        }
        assertTrue("index does not fit in 16 bits", mesh.vertices.size / n <= 65535)
    }

    @Test
    fun `flat view lines up overlays with its own picture`() {
        for (spec in listOf(
            ViewSpec(CameraId.REAR, Lens.PANORAMA, 140.0, pitchDeg = 24.0),
            ViewSpec(CameraId.LEFT, Lens.PINHOLE, 78.0, 58.0, 38.0),
            ViewSpec(CameraId.FRONT, Lens.RAW),
        )) for (mirrored in listOf(false, true)) {
            val fv = FlatView(spec, rig, 1.08, mirrored)
            val mesh = fv.mesh()
            val cam = rig[spec.camera]
            val n = VertexFormat.TEXTURED.floats
            var checked = 0
            for (i in 0 until mesh.vertices.size / n step 11) {
                val o = i * n
                val d = cam.unproject(mesh.vertices[o + 3] * 1280.0, mesh.vertices[o + 4] * 720.0)
                if (mesh.vertices[o + 5] == 0f || d.z > -0.05) continue
                val ground = cam.position + d * (cam.position.z / -d.z)
                val s = fv.project(ground) ?: continue
                assertEquals(mesh.vertices[o].toDouble(), s.x, 2e-3)
                assertEquals(mesh.vertices[o + 1].toDouble(), s.y, 2e-3)
                checked++
            }
            assertTrue("$spec checked $checked", checked > 40)
        }
    }

    @Test
    fun `rear view is mirrored like a rear-view mirror`() {
        val fv = FlatView(ViewSpec(CameraId.REAR, Lens.PANORAMA, 140.0, pitchDeg = 24.0), rig, 1.0, true)
        assertTrue(fv.project(V3(1.0, -4.0, 0.0))!!.x > 0)
        assertTrue(fv.project(V3(-1.0, -4.0, 0.0))!!.x < 0)
    }

    @Test
    fun `trajectory bends toward the steered side in both directions`() {
        val car = rig.car
        fun endX(angle: Double, back: Boolean): Pair<Double, Double> {
            val v = Guides.trajectory(car, angle, back).vertices
            var far = 0
            for (i in v.indices step 7) if (abs(v[i + 1]) > abs(v[far + 1])) far = i
            return v[far].toDouble() to v[far + 1].toDouble()
        }
        val fwd = endX(25.0, false)
        assertTrue(fwd.second > car.halfLength)
        val back = endX(25.0, true)
        assertTrue(back.second < -car.halfLength)
        fun meanX(angle: Double, b: Boolean) = Guides.trajectory(car, angle, b).vertices.toList().chunked(7).map { it[0] }.average()
        assertTrue(meanX(25.0, false) > 0.2)
        assertTrue(meanX(25.0, true) > 0.05)
        assertTrue(meanX(-25.0, false) < -0.2)
        assertEquals(0.0, meanX(0.0, true), 1e-6)
    }

    @Test
    fun `trajectory keeps the turning circle`() {
        val car = rig.car
        val r = car.wheelbase / kotlin.math.tan(Math.toRadians(20.0))
        val v = Guides.trajectory(car, 20.0, false).vertices
        val radii = v.toList().chunked(7).map { hypot(it[0] - r, it[1] - car.rearAxleY) }
        // Every point of the drawn path lies between the innermost and outermost body corner.
        val outer = hypot(r + car.halfWidth + 0.2, car.halfLength - car.rearAxleY + 0.2)
        val inner = r - car.halfWidth - 0.2
        assertTrue(radii.all { it in inner..outer })
        assertNotNull(radii)
    }
}
