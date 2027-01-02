package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ParkingViewTest {
    private val rig = CameraRig.nominal(CarDimensions.AYLA)
    private val car = rig.car

    /** As the launcher sends it: metres from the front axle to the tail, to the right, and up. */
    private fun from(eye: V3, fade: Fade = Fade()): PhotoView {
        val world = Mat4.multiply(Mat4.perspective(30.0, 1280.0 / 720, 4.0, 30.0), Mat4.lookAt(eye, V3(0.0, 0.0, 0.4), V3(0.0, 0.0, 1.0)))
        val axes = floatArrayOf(0f, -1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, car.frontAxleY.toFloat(), 0f, 1f)
        return PhotoView(Mat4.multiply(world, axes), 0.0, fade = fade)
    }

    private val inset = Pane(100, 400, 500, 290)
    private val view = ParkingView(from(V3(-2.5, -8.0, 6.0)), from(V3(-1.5, 7.0, 7.5)), Rgba(0.8f, 0.2f, 0.02f), NumberPlate("B 2708 FMN", white = true), inset)

    private fun eye(s: PaneScene) = s.draws.first { it.mesh.format == VertexFormat.LIT }.eye!!

    @Test
    fun `is seen from behind ahead and from the front in reverse`() {
        CarMesh.prepare(car, CarModel.AYLA, view.paint, 1f)?.join()
        val b = SceneBuilder(rig)
        val ahead = b.parking(1280, 720, view, VehicleState(), SceneOptions())
        val back = b.parking(1280, 720, view, VehicleState(reversing = true), SceneOptions())
        assertEquals(-8.0, eye(ahead[0])[1].toDouble(), 0.05)
        assertEquals(7.0, eye(back[0])[1].toDouble(), 0.05)
        assertEquals("no rear camera while going ahead", 1, ahead.size)
        assertEquals(listOf(Pane(0, 0, 1280, 720), inset), back.map { it.pane })
        assertEquals(setOf(CameraId.REAR), back[1].draws.mapNotNull { it.camera }.toSet())
        // The way back, and how far it is.
        assertTrue(back[0].draws.count { it.mesh.format == VertexFormat.COLORED } > ahead[0].draws.count { it.mesh.format == VertexFormat.COLORED } + 1)
    }

    @Test
    fun `both directions stay at hand`() {
        val b = SceneBuilder(rig)
        fun road(reversing: Boolean) = b.parking(1280, 720, view, VehicleState(reversing = reversing), SceneOptions())[0].draws.first { it.camera != null }.mesh
        val ahead = road(false)
        val back = road(true)
        assertTrue(ahead !== back)
        assertTrue(ahead === road(false) && back === road(true))
    }

    @Test
    fun `two paints of the car stay at hand`() {
        val blue = Rgba(0.1f, 0.27f, 0.58f)
        for (p in listOf(view.paint, blue)) CarMesh.prepare(car, CarModel.AYLA, p, 1f)?.join()
        for (p in listOf(view.paint, blue)) assertEquals(null, CarMesh.prepare(car, CarModel.AYLA, p, 1f))
    }

    @Test
    fun `the rear camera shows straight lines`() {
        val f = FlatView(ParkingView.REAR_CAMERA, rig, inset.aspect, mirrored = true)
        for ((metres, high) in listOf(0.5 to -1.0..-0.3, 3.0 to 0.0..0.8)) {
            val line = listOf(-0.8, -0.3, 0.4, 0.8).map { f.project(V3(it, -car.halfLength - metres, 0.0))!! }
            assertTrue("$metres m: $line", line.all { it.y in high && kotlin.math.abs(it.y - line[0].y) < 0.001 && kotlin.math.abs(it.x) < 1 })
            assertTrue("like a mirror", line.first().x < line.last().x)
        }
    }
}
