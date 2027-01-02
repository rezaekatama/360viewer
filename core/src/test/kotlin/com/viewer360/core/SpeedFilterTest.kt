package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedFilterTest {
    /** Ten metres to the north. */
    private val step = 10 / 111_195.0

    @Test
    fun `takes the speed of the receiver and keeps it for fixes without one`() {
        val f = SpeedFilter()
        assertEquals(12.0, f.next(1_000, -6.2, 106.8, 12.0, 5.0), 1e-9)
        assertEquals(12.0, f.next(2_000, -6.2, 106.8, null, 5.0), 1e-9)
        // Noise of a car that stands.
        assertEquals(0.0, f.next(3_000, -6.2, 106.8, 0.4, 5.0), 1e-9)
    }

    @Test
    fun `measures it if the receiver has none`() {
        val f = SpeedFilter()
        assertEquals(0.0, f.next(1_000, -6.2, 106.8, null, 5.0), 1e-9)
        assertEquals(10.0, f.next(2_000, -6.2 + step, 106.8, null, 5.0), 1e-3)
        // A metre is less than the receiver can tell.
        assertEquals(0.0, f.next(3_000, -6.2 + step * 1.1, 106.8, null, 5.0), 1e-9)
        // A long gap says nothing about now.
        assertEquals(0.0, f.next(20_000, -6.2 + step * 30, 106.8, null, 5.0), 1e-9)
    }
}
