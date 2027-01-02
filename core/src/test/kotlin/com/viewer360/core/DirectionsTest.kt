package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class DirectionsTest {
    private val turn = Turn(null, "350 m", "Jl. Sudirman", "17:42 · 12 km · 25 min")

    @Test
    fun `reads what Google Maps writes`() {
        assertEquals(
            MapsText("350 m", "Jl. Jend. Sudirman", "11:55 · 4.6 km · 13 min"),
            MapsText.read("350\u00a0m", "Jl. Jend. Sudirman", "13 min · 4.6\u00a0km · 11:55 ETA"),
        )
        assertEquals(
            MapsText("1,2 km", "Tol Dalam Kota", "11.55 · 4,65 km · 1 jam 3 mnt"),
            MapsText.read("1,2 km", "Tol Dalam Kota", "1 jam 3 mnt · 4,65 km · 11.55"),
        )
        assertEquals(MapsText("350 m", "Jl. Thamrin - arah Monas", "11:55 · Monas"), MapsText.read("350 m - Jl. Thamrin - arah Monas", "Monas - 11:55 ETA", null))
        assertEquals(
            MapsText("", "Ke arah utara · Jl. Braga", "11:55 · 4.6 km · 13 min"),
            MapsText.read("Ke arah utara", "Jl. Braga", "13 min · 4.6 km · 11:55 ETA"),
        )
        assertNull(MapsText.read("Peta offline diperbarui", "Jakarta", null))
        assertNull(MapsText.read(null, null, null))
    }

    @Test
    fun `tells a route from the other texts of the widget`() {
        assertEquals(CarPlayState.ROUTE, CarPlayState.of("350 m"))
        assertEquals(CarPlayState.NO_TURNS, CarPlayState.of("CarPlay"))
        assertEquals(CarPlayState.NO_CARPLAY, CarPlayState.of("DiPlay"))
        assertEquals(CarPlayState.SILENT, CarPlayState.of(null))
        assertEquals(1200.0, TurnMemory.metres("1,2 km")!!, 1e-9)
        assertNull(TurnMemory.metres("CarPlay"))
    }

    @Test
    fun `holds a turn at a standstill only if the speed is known`() {
        for (known in listOf(true, false)) {
            val m = TurnMemory().apply { speedKnown = known }
            m.seen(turn, 0)
            m.lost(CarPlayState.NO_TURNS, 31_000)
            assertEquals(turn.copy(heldSince = 0L), m.current(31_000)!!.copy(heldSince = 0L))
            if (known) assertNotNull(m.current(300_000)) else assertNull(m.current(61_000))
        }
    }

    @Test
    fun `counts down while the car goes on and gives up at the turn`() {
        val m = TurnMemory().apply { speedKnown = true }
        m.seen(turn, 1_000)
        m.lost(CarPlayState.NO_TURNS, 32_000)
        m.moved(100.0)
        assertEquals("±250 m", m.current(33_000)!!.distance)
        m.moved(260.0)
        assertNull(m.current(34_000))
    }

    @Test
    fun `a route that was ended goes away soon`() {
        val m = TurnMemory().apply { speedKnown = true }
        m.seen(turn, 1_000)
        m.seen(turn.copy(distance = "340 m"), 2_000)
        m.lost(CarPlayState.NO_TURNS, 3_000)
        assertNotNull(m.current(10_000))
        assertNull(m.current(23_000))
    }

    @Test
    fun `CarPlay goes first unless it is silent`() {
        val maps = turn.copy(road = "Maps")
        assertEquals(turn, chooseTurn(turn, maps))
        assertEquals(maps, chooseTurn(turn.copy(heldSince = 5), maps))
        assertEquals(5L, chooseTurn(turn.copy(heldSince = 5), null)!!.heldSince)
        assertNull(chooseTurn(null, null))
    }
}
