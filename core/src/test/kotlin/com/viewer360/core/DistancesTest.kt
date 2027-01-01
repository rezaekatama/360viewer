package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DistancesTest {
    private val car = CarDimensions.AYLA

    @Test
    fun `distances stay within the picture on both sides of it`() {
        for (back in listOf(false, true)) for (angle in listOf(-35.0, 0.0, 35.0)) {
            val v = Guides.distances(car, angle, back, 0.25, 0.25, 2.5) { it }.vertices.toList().chunked(7)
            assertTrue("$back $angle", v.isNotEmpty())
            assertTrue("$back $angle", v.all { it[0] <= 2.5 + 1e-6 })
        }
        assertTrue(Guides.distances(car, 0.0, true, 0.25, 0.25, 2.5) { null }.isEmpty)
    }

    @Test
    fun `bird's-eye, front and rear views have them, the others do not`() {
        val builder = SceneBuilder(CameraRig.nominal(car))
        fun draws(view: MainView, lines: Boolean) =
            builder.build(1024, 600, view, Orbit(), VehicleState(), SceneOptions(showTrajectory = lines)).map { it.draws.size }
        // Lines and distances.
        assertEquals(listOf(2, 2), draws(MainView.REAR, true).zip(draws(MainView.REAR, false)) { a, b -> a - b })
        assertEquals(listOf(2, 2), draws(MainView.FRONT, true).zip(draws(MainView.FRONT, false)) { a, b -> a - b })
        assertEquals(listOf(2, 0), draws(MainView.LEFT, true).zip(draws(MainView.LEFT, false)) { a, b -> a - b })
        assertEquals(listOf(1, 1, 1), draws(MainView.WIDTH, true).zip(draws(MainView.WIDTH, false)) { a, b -> a - b })
    }

    @Test
    fun `the near side of the car follows the finger`() {
        // Seen from behind. To see more of the left side of the car, the eye has to go to the left, beyond 180 degrees.
        val o = Orbit(180.0, 38.0).followed(0.1, 0.1)
        assertEquals(198.0, o.azimuthDeg, 1e-9)
        assertEquals(47.0, o.elevationDeg, 1e-9)
    }
}
