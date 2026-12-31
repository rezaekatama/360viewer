package com.viewer360.core

import com.viewer360.core.TriggerAction.HideAfter
import com.viewer360.core.TriggerAction.Select
import com.viewer360.core.TriggerAction.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleTest {
    private val idle = VehicleState()

    @Test
    fun `understands the vendor broadcasts`() {
        var s = idle
        s = VehicleProtocol.applyBroadcast(s, "gear_box", """{"type":"AT","mode":"R"}""")
        assertTrue(s.reversing)
        s = VehicleProtocol.applyBroadcast(s, "gear_box", """{"type":"AT","mode":"D"}""")
        assertFalse(s.reversing)
        s = VehicleProtocol.applyBroadcast(s, "light", """{"turn_left":"on","turn_right":"unknown"}""")
        assertTrue(s.turningLeft)
        s = VehicleProtocol.applyBroadcast(s, "light", """{"turn_left":"on","turn_right":"on"}""")
        assertTrue(s.hazard && !s.turningLeft)
        s = VehicleProtocol.applyBroadcast(s, "speed", """{"current_speed":42,"accelerate_speed":0}""")
        assertEquals(42, s.speedKmh)
        s = VehicleProtocol.applyBroadcast(s, "steering_wheel", """{"angle":-175,"speed":0}""")
        assertEquals(-0.5, s.steering, 1e-9)
        s = VehicleProtocol.applyBroadcast(s, "door", """{"front_left":1,"front_right":0,"back_left":0,"back_right":1,"hood":0,"luggage":1}""")
        assertEquals(Doors(frontLeft = true, rearRight = true, trunk = true), s.doors)
        s = VehicleProtocol.applyBroadcast(s, "radar", """{"front":[-1,0.6,-1,-1,-1,-1],"back":[-1,-1,0.3,-1,-1,-1]}""")
        assertEquals(0.3f, s.nearestObstacle!!, 1e-6f)
        assertEquals(0.6f, s.radar[1], 1e-6f)
        assertEquals(0.3f, s.radar[8], 1e-6f)
    }

    @Test
    fun `understands the share-data service`() {
        assertEquals(1.0, VehicleProtocol.applyShareSteering(idle, -25).steering, 1e-9)
        assertEquals(idle, VehicleProtocol.applyShareSpeed(idle, -1))
        val d = VehicleProtocol.applyShareDoors(idle, """{"door_left_front":true,"door_right_rear":true}""").doors
        assertEquals(Doors(frontLeft = true, rearRight = true), d)
        var s = VehicleProtocol.applyShareRadar(idle, true, """{"left":4,"left_mid":0,"right_mid":2,"right":0,"disableData":0}""")
        s = VehicleProtocol.applyShareRadar(s, false, """{"left":0,"left_mid":1,"right_mid":0,"right":0}""")
        assertEquals(listOf(-1f, 0.6f, -1f, 0.3f, -1f, -1f), s.radar.take(6))
        assertEquals(listOf(-1f, -1f, 0.15f, -1f, -1f, -1f), s.radar.drop(6))
    }

    @Test
    fun `garbage never changes the state`() {
        for (key in VehicleProtocol.BROADCAST_KEYS) assertEquals(idle, VehicleProtocol.applyBroadcast(idle, key, "not json"))
        assertEquals(idle, VehicleProtocol.applyBroadcast(idle, "steering_wheel", "{}"))
        assertEquals(idle, VehicleProtocol.applyShareDoors(idle, ""))
    }

    @Test
    fun `reverse opens the rear view and leaves again`() {
        val p = TriggerPolicy()
        assertEquals(listOf(Show(MainView.REAR)), p.update(idle.copy(reversing = true), false))
        assertEquals(emptyList<TriggerAction>(), p.update(idle.copy(reversing = true, speedKmh = 3), true))
        assertEquals(listOf(Select(MainView.FRONT), HideAfter(1500)), p.update(idle, true))
    }

    @Test
    fun `a view opened by hand stays open after reversing`() {
        val p = TriggerPolicy()
        p.onOpenedByDriver()
        p.update(idle.copy(reversing = true), true)
        assertEquals(listOf(Select(MainView.FRONT)), p.update(idle, true))
    }

    @Test
    fun `reverse outranks the turn signal, which takes over afterwards`() {
        val p = TriggerPolicy()
        val r = idle.copy(reversing = true)
        p.update(r, false)
        assertEquals(emptyList<TriggerAction>(), p.update(r.copy(leftIndicator = true), true))
        assertEquals(listOf(Show(MainView.LEFT)), p.update(idle.copy(leftIndicator = true), true))
        assertEquals(listOf(Select(MainView.FRONT), HideAfter(1500)), p.update(idle, true))
    }

    @Test
    fun `turn signal respects the speed limit`() {
        val p = TriggerPolicy(TriggerSettings(turnMaxSpeed = 40))
        assertEquals(emptyList<TriggerAction>(), p.update(idle.copy(speedKmh = 60, rightIndicator = true), false))
        p.update(idle.copy(speedKmh = 30), false)
        assertEquals(listOf(Show(MainView.RIGHT)), p.update(idle.copy(speedKmh = 30, rightIndicator = true), false))
    }

    @Test
    fun `an open door keeps the view after the signal ends`() {
        val p = TriggerPolicy()
        val open = idle.copy(doors = Doors(frontLeft = true))
        assertEquals(listOf(Show(null)), p.update(open, false))
        p.update(open.copy(leftIndicator = true), true)
        assertEquals(listOf(Select(MainView.FRONT)), p.update(open, true))
        assertEquals(listOf(HideAfter(1500)), p.update(idle, true))
    }

    @Test
    fun `driving off closes the view but never while reversing`() {
        val p = TriggerPolicy(TriggerSettings(closeAboveSpeed = 30))
        p.onOpenedByDriver()
        assertEquals(listOf(HideAfter(0)), p.update(idle.copy(speedKmh = 31), true))
        assertEquals(listOf(Show(MainView.REAR)), p.update(idle.copy(speedKmh = 31, reversing = true), false))
        assertEquals(emptyList<TriggerAction>(), p.update(idle.copy(speedKmh = 35, reversing = true), true))
    }

    @Test
    fun `obstacle opens the view only when enabled`() {
        val near = idle.copy(radar = VehicleState.NO_ECHO.toMutableList().also { it[2] = 0.3f })
        assertEquals(emptyList<TriggerAction>(), TriggerPolicy().update(near, false))
        val p = TriggerPolicy(TriggerSettings(radarCm = 60))
        assertEquals(listOf(Show(null)), p.update(near, false))
        assertEquals(listOf(HideAfter(1500)), p.update(idle, true))
    }

    @Test
    fun `grid layout must use every quadrant once`() {
        assertTrue(GridLayout().valid)
        assertFalse(GridLayout(listOf(0, 0, 2, 3)).valid)
        assertEquals(listOf(1f, 0f, -0.5f, 0.5f), GridLayout(mirrored = setOf(CameraId.REAR)).uniform(CameraId.REAR).toList())
    }
}
