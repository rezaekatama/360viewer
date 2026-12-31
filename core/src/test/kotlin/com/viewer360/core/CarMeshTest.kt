package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarMeshTest {
    private val paint = Rgba(0.93f, 0.195f, 0.055f)
    private val small = CarDimensions(3.66, 1.60, 1.52, 2.45, 0.46, 1.27, 0.60, 0.95, 0.95)

    private fun extent(m: Mesh, axis: Int) = m.format.floats.let { n -> (0 until m.vertices.size / n).map { m.vertices[it * n + axis].toDouble() } }.let { it.min() to it.max() }

    @Test
    fun `the Ayla fills the configured dimensions, whatever they are`() {
        for (car in listOf(small, CarDimensions())) {
            val body = AylaMesh(car, paint, 1f).body()
            for (m in body) {
                assertTrue("16-bit indices", m.vertices.size / m.format.floats < 65536)
                assertTrue(m.vertices.none { it.isNaN() })
            }
            // Without the mirrors, which are in the second one.
            val m = body[0]
            for ((axis, half) in listOf(0 to car.halfWidth, 1 to car.halfLength)) {
                val (lo, hi) = extent(m, axis)
                assertEquals(-half, lo, 0.04)
                assertEquals(half, hi, 0.04)
            }
            assertEquals(car.height, extent(m, 2).second, 0.03)
            // The wheels stand on the road, at the configured axles.
            val w = AylaMesh(car, paint, 1f).wheels(0.0)
            assertEquals(0.0, extent(w, 2).first, 0.01)
            val r = 0.292 / 1.52 * car.height
            assertEquals(car.rearAxleY - r, extent(w, 1).first, 0.01)
            assertEquals(car.frontAxleY + r, extent(w, 1).second, 0.01)
        }
    }

    @Test
    fun `nothing waits for the detailed body`() {
        val look = CarAppearance(CarModel.AYLA, paint)
        val car = small.copy(length = 3.7)
        val made = HashMap<Any, Mesh>()
        fun parts(l: CarAppearance) = CarMesh.parts(car, l) { key, make -> made.getOrPut(key, make) }
        assertEquals("the generic car in the meantime", 1, parts(look).size)
        CarMesh.prepare(car, look.model, look.paint, look.opacity)?.join()
        val straight = parts(look)
        assertEquals("skin, trim, lamps and wheels", 4, straight.size)
        val turned = parts(look.copy(wheelAngleDeg = 20.0, leftIndicator = true))
        assertTrue("only what changed is rebuilt", (0..3).map { turned[it] === straight[it] } == listOf(true, true, false, false))
        assertEquals(5, parts(look.copy(doors = Doors(frontLeft = true))).size)
        assertNull(CarMesh.prepare(car, look.model, look.paint, look.opacity))
    }
}
