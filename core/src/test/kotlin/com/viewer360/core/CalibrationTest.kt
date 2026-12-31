package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

class CalibrationTest {
    private val car = CarDimensions()
    private val mats = MatLayout()

    /** A plausible sloppy installation. */
    private fun actual(id: CameraId, rnd: Random): FisheyeCamera {
        val n = CameraRig.nominal(car)[id]
        fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
        return n.copy(
            position = n.position + V3(j(0.08), j(0.08), j(0.08)),
            yawDeg = n.yawDeg + j(10.0), pitchDeg = n.pitchDeg + j(14.0), rollDeg = j(8.0),
            focal = n.focal + j(55.0), k1 = j(0.012), cx = 640 + j(10.0), cy = 360 + j(10.0),
        )
    }

    private fun groundError(a: FisheyeCamera, b: FisheyeCamera, points: List<V3>): Double = points.maxOf { p ->
        // Where b would place on the ground what a really sees there.
        val q = a.project(p)!!
        val d = b.unproject(q[0], q[1])
        val g = b.position + d * (-b.position.z / d.z)
        hypot(g.x - p.x, g.y - p.y)
    }

    @Test
    fun `recovers installations from noisy marks`() {
        val rnd = Random(7)
        for (id in CameraId.entries) repeat(12) { run ->
            val truth = actual(id, rnd)
            val world = mats.pointsFor(id, car)
            val px = world.map { p -> truth.project(p)!!.let { doubleArrayOf(it[0] + rnd.nextGaussian() * 0.7, it[1] + rnd.nextGaussian() * 0.7) } }
            val res = Calibrator.solve(CameraRig.nominal(car)[id], world, px)
            assertTrue("$id #$run rms ${res.rmsPixels}", res.rmsPixels < 2.0 && res.acceptable)
            val e = groundError(truth, res.camera, world)
            assertTrue("$id #$run misplaces the mats by $e m", e < 0.06)
        }
    }

    @Test
    fun `a swapped point is reported as bad`() {
        val id = CameraId.FRONT
        val world = mats.pointsFor(id, car)
        val cam = CameraRig.nominal(car)[id]
        val px = world.map { cam.project(it)!! }.toMutableList()
        val t = px[0]; px[0] = px[2]; px[2] = t
        assertFalse(Calibrator.solve(cam, world, px).acceptable)
    }

    @Test
    fun `mat corners are listed left mat first and clockwise in every picture`() {
        val rig = CameraRig.nominal(car)
        for (id in CameraId.entries) {
            val q = mats.pointsFor(id, car).map { rig[id].project(it)!! }
            assertTrue("$id", q.take(4).maxOf { it[0] } < q.drop(4).minOf { it[0] })
            for (m in 0..1) {
                val c = q.subList(m * 4, m * 4 + 4)
                // Positive shoelace area = clockwise with y pointing down.
                val area = (0..3).sumOf { c[it][0] * c[(it + 1) % 4][1] - c[(it + 1) % 4][0] * c[it][1] }
                assertTrue("$id mat $m", area > 0)
            }
            for (p in q) assertTrue("$id corner outside picture: ${p[0]},${p[1]}", p[0] in 0.0..1280.0 && p[1] in 0.0..720.0)
        }
    }

    @Test
    fun `calibration survives storage`() {
        val rig = CameraRig.nominal(car)
        val pts = CameraId.entries.associateWith { id -> mats.pointsFor(id, car).map { rig[id].project(it)!! } }
        val data = CalibrationData(car, mats, rig, pts)
        val back = CalibrationData.fromJson(data.toJson())
        assertEquals(data.car, back.car)
        assertEquals(data.mats, back.mats)
        assertEquals(data.rig, back.rig)
        assertTrue(back.calibrated)
        assertEquals(pts.getValue(CameraId.LEFT)[5][0], back.points.getValue(CameraId.LEFT)[5][0], 1e-9)
    }
}
