package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LampsAndPlateTest {
    private val car = CarDimensions.AYLA
    private val options = SceneOptions(ScreenLayout.BIRD_LEFT, model = CarModel.AYLA)

    private fun scene(state: VehicleState, o: SceneOptions = options, blinkOn: Boolean = true, orbit: Orbit = Orbit()): List<PaneScene> {
        CarMesh.prepare(car, o.model, o.paint, o.carOpacity)?.join()
        return SceneBuilder(CameraRig.nominal(car)).build(1024, 600, MainView.THREE_D, orbit, state, o, blinkOn)
    }

    /** Additive light other than the camera picture: one patch on the road and the halos. */
    private fun PaneScene.lights() = draws.count { it.blend == Blend.ADD && it.camera == null }

    /** Vertices of the lamps that shine by themselves, by side, without what always does. */
    private fun shining(look: CarAppearance): Pair<Int, Int> {
        fun count(l: CarAppearance) = AylaMesh(car, l.paint, 1f).lamps(l).let { m ->
            val lit = m.vertices.indices.step(13).filter { m.vertices[it + 11] > 0.86f }
            lit.count { m.vertices[it] < 0 } to lit.count { m.vertices[it] > 0 }
        }
        val (l, r) = count(look)
        val (l0, r0) = count(CarAppearance(CarModel.AYLA))
        return l - l0 to r - r0
    }

    @Test
    fun `only the lamps of the signalled side light up`() {
        val none = CarAppearance(CarModel.AYLA)
        val left = shining(none.copy(leftIndicator = true))
        val right = shining(none.copy(rightIndicator = true))
        val back = shining(none.copy(reversing = true))
        assertTrue("$left", left.first > 100 && left.second == 0)
        assertTrue("$right", right.second > 100 && right.first == 0)
        assertTrue("$back", back.first > 20 && back.second > 20)
    }

    @Test
    fun `lit lamps show in both panes and go dark between the flashes`() {
        assertTrue(scene(VehicleState()).all { it.lights() == 0 })
        for (state in listOf(VehicleState(leftIndicator = true), VehicleState(rightIndicator = true), VehicleState(hazard = true), VehicleState(reversing = true))) {
            assertTrue("$state", scene(state).all { it.lights() >= 2 })
        }
        assertTrue(scene(VehicleState(hazard = true), blinkOn = false).all { it.lights() == 0 })
        assertTrue("the reversing lamp does not flash", scene(VehicleState(reversing = true, hazard = true), blinkOn = false).all { it.lights() >= 2 })
        // From the front the reversing lamps are hidden; what they light up on the road stays.
        assertEquals(1, scene(VehicleState(reversing = true), orbit = Orbit(0.0, 20.0))[1].lights())
    }

    @Test
    fun `plates carry the text in reading direction, front and rear`() {
        val short = PlateMesh(NumberPlate("I"), 1f).build(AylaMesh(car, options.paint, 1f).plates())
        assertTrue(short.vertices.none { it.isNaN() })
        // An L has its foot to the right of its stem for the reader, who sees the car's right on the left at the front.
        val l = PlateMesh(NumberPlate("L"), 1f).build(AylaMesh(car, options.paint, 1f).plates())
        for (front in listOf(true, false)) {
            val ink = (0 until l.vertices.size / 13).map { l.vertices.copyOfRange(it * 13, it * 13 + 13) }.filter { (it[1] > 0) == front && it[6] > 0.5f && Math.abs(it[0]) < 0.1 }
            val foot = ink.minBy { it[2] }[2]
            val low = ink.filter { it[2] < foot + 0.02 }.map { it[0] }
            val stem = ink.maxBy { it[2] }[0]
            assertTrue(if (front) low.min() < stem - 0.01 else low.max() > stem + 0.01)
        }
    }

    @Test
    fun `every character has a shape and long texts stay on the board`() {
        val places = listOf(Triple(V3(0.0, 0.0, 0.0), false, 1.0))
        val blank = PlateMesh(NumberPlate("", white = true), 1f).build(places).indices.size
        for (c in ('A'..'Z') + ('0'..'9')) assertTrue("$c", PlateMesh(NumberPlate("$c"), 1f).build(places).indices.size > blank)
        val m = PlateMesh(NumberPlate("WWWWWWWWWWW", "12.99"), 1f).build(places)
        for (i in m.vertices.indices step 13) {
            assertTrue(Math.abs(m.vertices[i]) <= PlateMesh.HALF_WIDTH + 1e-6 && Math.abs(m.vertices[i + 2]) <= PlateMesh.HALF_HEIGHT + 1e-6)
        }
    }

    @Test
    fun `plates are drawn only when wanted, on either car`() {
        for (model in CarModel.entries) {
            val o = options.copy(model = model)
            val without = scene(VehicleState(), o)[1].draws.size
            assertEquals(without + 1, scene(VehicleState(), o.copy(plate = NumberPlate("B 1")))[1].draws.size)
        }
        assertTrue(NumberPlate().blank)
        assertFalse(NumberPlate(white = true).blank)
    }

    @Test
    fun `typed text is tidied up`() {
        assertEquals("B 1234 ABC", NumberPlate.cleanText(" b1234abc "))
        assertEquals("AB 12 C", NumberPlate.cleanText("ab-12-c"))
        assertEquals("RI 1", NumberPlate.cleanText("ri1"))
        assertEquals("MY CAR", NumberPlate.cleanText("my  car!"))
        assertEquals("", NumberPlate.cleanText("  "))
        assertEquals(NumberPlate.MAX_LENGTH, NumberPlate.cleanText("X".repeat(40)).length)
        for (t in listOf("05.27", "5/27", "0527", "05-2027", "052027")) assertEquals(t, "05.27", NumberPlate.cleanExpiry(t))
        assertEquals("", NumberPlate.cleanExpiry(" "))
        for (t in listOf("13.27", "00.27", "5", "abc", "05.27.1")) assertNull(t, NumberPlate.cleanExpiry(t))
    }
}
