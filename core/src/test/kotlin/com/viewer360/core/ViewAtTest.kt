package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ViewAtTest {
    private val builder = SceneBuilder(CameraRig.nominal(CAR))

    private fun at(x: Int, y: Int, layout: ScreenLayout = ScreenLayout.BIRD_LEFT) = builder.viewAt(x.toDouble(), y.toDouble(), 1024, 600, layout)

    @Test
    fun `every side of the car has its area`() {
        assertEquals(MainView.FRONT, at(187, 60))
        assertEquals(MainView.REAR, at(187, 560))
        assertEquals(MainView.LEFT, at(40, 300))
        assertEquals(MainView.RIGHT, at(340, 300))
        // At the corners the nearer side counts.
        assertEquals(MainView.FRONT, at(110, 30))
        assertEquals(MainView.LEFT, at(20, 150))
        assertEquals(null, at(187, 300))
    }

    @Test
    fun `only the bird's-eye view reacts`() {
        assertEquals(null, at(700, 60))
        assertEquals(null, at(187, 60, ScreenLayout.FULL))
        assertEquals(MainView.FRONT, at(1024 - 187, 60, ScreenLayout.BIRD_RIGHT))
        assertEquals(MainView.RIGHT, at(1000, 300, ScreenLayout.BIRD_RIGHT))
        assertEquals(null, at(187, 60, ScreenLayout.BIRD_RIGHT))
    }
}
