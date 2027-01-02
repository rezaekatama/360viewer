package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoViewTest {
    private val rig = CameraRig.nominal(CarDimensions.AYLA)
    private val car = rig.car

    /** The camera of AirCarLauncher's world.vert, for a picture of 1672x941. */
    private val camera = run {
        // x, h and depth of the photo's camera for each of: metres along, across, up, and 1
        val x = doubleArrayOf(0.650, -0.760, 0.0, 0.627)
        val z = doubleArrayOf(0.760, 0.650, 0.0, 4.140)
        val down = doubleArrayOf(0.0, 0.0, -1.0, 1.006)
        FloatArray(16) { i ->
            val c = i / 4
            when (i % 4) {
                0 -> (1004 * z[c] + 1473 * x[c]) * 2 / 1672 - z[c]
                1 -> z[c] - (297 * z[c] + 1473 * down[c]) * 2 / 941
                2 -> z[c] - if (c == 3) 1.0 else 0.0
                else -> z[c]
            }.toFloat()
        }
    }
    private val view = PhotoView(camera, middle = 0.745)

    private fun pixel(p: V3) = Mat4.project(view.transform(car), p).let { (it.x + 1) * 836 to (1 - it.y) * 470.5 }

    @Test
    fun `tyres of the photo stand where the car stands`() {
        // Outer side of the left tyres in the photo: the front one touches the road at 1241, 657.
        val (fx, fy) = pixel(V3(-0.79, car.frontAxleY, 0.0))
        assertEquals(1241.0, fx, 1.5)
        assertEquals(657.5, fy, 1.5)
        // The rear one is centred at 1556, 475.5.
        val (rx, ry) = pixel(V3(-0.79, car.rearAxleY, 0.29))
        assertEquals(1556.0, rx, 6.0)
        assertEquals(475.5, ry, 6.0)
    }

    @Test
    fun `finds the camera in front of the left corner, a metre up`() {
        val eye = Mat4.eye(view.transform(car))!!
        assertEquals(-2.96, eye.x, 0.02)
        assertEquals(car.frontAxleY + 3.55, eye.y, 0.02)
        assertEquals(1.006, eye.z, 0.01)
    }

    @Test
    fun `a car drawn smaller is measured with its own wheelbase`() {
        val small = PhotoView(camera, 0.745, wheelbase = car.wheelbase * 0.9)
        val a = Mat4.project(small.transform(car), V3(0.0, car.rearAxleY, 0.0))
        val b = Mat4.project(view.transform(car), V3(0.0, car.frontAxleY - 0.9 * car.wheelbase, 0.0))
        assertEquals(b.x, a.x, 1e-4)
        assertEquals(b.y, a.y, 1e-4)
    }

    @Test
    fun `the surroundings fade sooner towards the viewer`() {
        val eye = Mat4.eye(view.transform(car))
        fun w(x: Double, y: Double) = view.weight(x, y, car, eye)
        assertEquals(1.0, w(0.0, -car.halfLength - 2.5), 1e-9)
        assertEquals(0.0, w(2.0, -car.halfLength - 9.0), 1e-9)
        // The same way out, towards the viewer and away from it.
        assertTrue(w(-1.9, 3.0) < w(1.9, -3.0))
        assertEquals(1.0, w(-car.halfWidth - 0.2, 0.0), 1e-9)
    }

    @Test
    fun `only what can be seen is drawn, right side up`() {
        val m = view.transform(car)
        for ((id, full) in SurroundModel.build(rig)) {
            val mesh = view.faded(full, car)
            assertTrue("$id", !mesh.isEmpty && mesh.indices.size < full.indices.size)
            val n = mesh.format.floats
            for (i in mesh.vertices.indices step n) assertTrue(mesh.vertices[i + n - 1] in 0f..full.vertices[i + n - 1])
        }
        // Seen from above this goes round counter-clockwise; otherwise OpenGL would leave the road out.
        val (a, b, c) = listOf(V3(1.5, -2.0, 0.0), V3(2.5, -2.0, 0.0), V3(1.5, -1.0, 0.0)).map { Mat4.project(m, it) }
        assertTrue((b.x - a.x) * (c.y - a.y) - (b.y - a.y) * (c.x - a.x) > 0)
    }

    @Test
    fun `the scene has the road and the shade but no car`() {
        val scene = SceneBuilder(rig).around(1024, 600, view)
        assertEquals(Pane(0, 0, 1024, 600), scene.pane)
        assertEquals(CameraId.entries.toSet(), scene.draws.mapNotNull { it.camera }.toSet())
        assertTrue(scene.draws.none { it.mesh.format == VertexFormat.LIT })
        assertEquals(1, scene.draws.count { it.mesh.format == VertexFormat.COLORED })
    }
}
