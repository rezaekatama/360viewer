package com.viewer360.core

import com.viewer360.core.SyntheticScene.Traffic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.stream.IntStream
import kotlin.math.cos
import kotlin.math.sin

class BlindSpotTest {
    private val car = CarDimensions.AYLA

    /** A drive of [seconds] on an open road. Vehicles are given relative to the starting point of the car. */
    private inner class Drive(
        val name: String, val speed: Double, val seed: Int, val turning: Double = 0.0, val fps: Int = 10, val sun: Boolean = false,
        val light: Double = 1.0, val noise: Double = 2.5, val crooked: Boolean = false, val seconds: Double = 2.0, val traffic: (side: Int, time: Double) -> List<Traffic> = { _, _ -> emptyList() },
    ) {
        val sign = if (seed % 2 == 0) -1 else 1
        val side = if (sign < 0) CameraId.LEFT else CameraId.RIGHT

        fun run(): List<BlindSpotReport> {
            val rnd = Random(seed.toLong())
            fun j(s: Double) = if (crooked) (rnd.nextDouble() * 2 - 1) * s else 0.0
            val rig = CameraRig.nominal(car)
            // What the calibration may be off by.
            val truth = CameraRig(car, rig.cameras.mapValues { (_, c) ->
                c.copy(position = c.position + V3(j(.03), j(.03), j(.03)), yawDeg = c.yawDeg + j(2.0), pitchDeg = c.pitchDeg + j(2.0), rollDeg = j(1.5))
            })
            val scene = SyntheticScene(truth, open = true, sun = if (sun) V3(-sign * 0.5, 0.3 - 0.3 * seed, 0.6) else null)
            val detector = BlindSpotDetector(rig, side)
            val start = seed * 1.37
            var x = 0.0
            var y = start
            return List((seconds * fps).toInt()) { i ->
                val t = i.toDouble() / fps
                val heading = -sign * turning * t
                val set = scene.frames(640, 360, CarPose(x, y, -heading), traffic(sign, t).map { it.copy(y = it.y + start) }, listOf(side, CameraId.FRONT))
                x += speed / fps * sin(-heading)
                y += speed / fps * cos(heading)
                detector.add(FrameSet(set.images.mapValues { (_, g) -> grainy(g, rnd) }), (t * 1000).toLong())
            }
        }

        private fun grainy(g: GrayImage, rnd: Random) =
            GrayImage(g.width, g.height, FloatArray(g.data.size) { (g.data[it] * light + rnd.nextGaussian() * noise).toInt().coerceIn(0, 255).toFloat() })
    }

    private fun runAll(drives: List<Drive>): Map<Drive, List<BlindSpotReport>> {
        val out = arrayOfNulls<List<BlindSpotReport>>(drives.size)
        IntStream.range(0, drives.size).parallel().forEach { out[it] = drives[it].run() }
        return drives.indices.associate { i ->
            val d = drives[i]
            println("%-22s %4.1f m/s #%d %s".format(d.name, d.speed, d.seed, out[i]!!.joinToString("") { if (it.seeing) it.alert.name.take(1) else "?" }))
            d to out[i]!!
        }
    }

    private val colors = listOf(0x202020, 0xf0f0f0, 0xb02a2a)

    @Test
    fun `stays quiet about everything that is not driving beside the car`() {
        fun row(x: Double, gap: Double): (Int, Double) -> List<Traffic> = { s, _ -> List(9) { Traffic(s * x, -8.0 + gap * it, color = colors[it % 3]) } }
        val drives = listOf(3.0, 8.0, 16.0).flatMapIndexed { i, v ->
            listOf(
                Drive("empty road", v, i), Drive("parked cars", v, i, traffic = row(3.1, 5.6 + i)),
                Drive("own shade", v, i, sun = true), Drive("own shade", v, i + 1, sun = true),
            )
        } + listOf(
            Drive("standing", 0.0, 0, traffic = row(2.9, 5.0)),
            Drive("turning past parked", 2.5, 1, turning = 0.4, traffic = row(3.6, 5.5)),
            Drive("two lanes over", 14.0, 0, traffic = { s, t -> listOf(Traffic(s * 6.2, -2.0 + 14 * t)) }),
        )
        for ((d, r) in runAll(drives)) {
            assertTrue(d.name, r.all { it.seeing })
            assertTrue("${d.name} at ${d.speed}, #${d.seed}", r.all { it.alert == BlindSpotAlert.NONE })
        }
    }

    @Test
    fun `notices vehicles that keep up or come closer`() {
        fun with(x: Double, y: Double, own: Double, faster: Double, bike: Boolean, seed: Int): (Int, Double) -> List<Traffic> =
            { s, t -> listOf(Traffic(s * x, y + (own + faster) * t, bike, colors[seed % 3])) }
        val beside = listOf(3.0, 8.0, 16.0).flatMapIndexed { i, v ->
            listOf(
                Drive("car keeping up", v, i, crooked = true, traffic = with(2.7, -3.2, v, 0.2 * (i - 1), false, i)),
                Drive("bike keeping up", v, i, crooked = true, traffic = with(1.9, -2.6, v, 0.2 * (i - 1), true, i)),
            )
        } + Drive("bike at night", 10.0, 1, light = 0.3, noise = 4.0, traffic = with(1.9, -3.0, 10.0, 0.0, true, 1))
        for ((d, r) in runAll(beside)) {
            // Half a second after the signal at the latest, and without interruption.
            assertTrue("${d.name} at ${d.speed}", r.drop(5).all { it.alert != BlindSpotAlert.NONE })
        }
        // From 7 m behind the bumper to about beside it.
        val closing = listOf(3.0, 8.0, 16.0).flatMapIndexed { i, v ->
            listOf(
                Drive("bike overtaking", v, i, crooked = true, traffic = with(2.0, -9.0, v, 3.5, true, i)),
                Drive("car, slow computer", v, i, crooked = true, fps = 6, traffic = with(2.8, -10.0, v, 3.5, false, i)),
            )
        } + Drive("bike filtering", 0.0, 1, traffic = with(1.8, -8.0, 0.0, 3.0, true, 1))
        for ((d, r) in runAll(closing)) assertEquals("${d.name} at ${d.speed}", BlindSpotAlert.DANGER, r.last().alert)
    }

    @Test
    fun `admits when it cannot see`() {
        val r = Drive("dark", 10.0, 0, light = 0.05, seconds = 0.5).run()
        assertTrue(r.none { it.seeing })
    }

    @Test
    fun `looks back on the side of the turn signal`() {
        val builder = SceneBuilder(CameraRig.nominal(car))
        fun panes(state: VehicleState, view: MainView, alert: BlindSpotAlert = BlindSpotAlert.NONE, options: SceneOptions = SceneOptions()) =
            builder.build(1024, 600, view, Orbit(), state, options, true, alert)
        val left = VehicleState(leftIndicator = true)
        val plain = panes(VehicleState(), MainView.LEFT)[1].draws
        val back = panes(left, MainView.LEFT)[1].draws
        assertEquals(CameraId.LEFT, back[0].camera)
        assertFalse(back[0].mesh === plain[0].mesh)
        // Switched off, tapped away, or another view chosen: as ever.
        assertTrue(panes(left, MainView.LEFT, options = SceneOptions(blindSpotView = false))[1].draws[0].mesh === plain[0].mesh)
        assertFalse(panes(left, MainView.LEFT, options = SceneOptions(alternate = true))[1].draws[0].mesh === back[0].mesh)
        // A warning shows in both panes.
        val warned = panes(left, MainView.LEFT, BlindSpotAlert.DANGER)
        assertEquals(back.size + 1, warned[1].draws.size)
        assertEquals(panes(left, MainView.LEFT)[0].draws.size + 1, warned[0].draws.size)
    }
}
