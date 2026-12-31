package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class DriveRecorderTest {
    /** A drive as the app sees it: many pictures, uneven speed, [direction] -1 for reversing. */
    private fun record(truth: CameraRig, speeds: List<Double>, direction: Int = 1): Pair<DriveRecorder, List<DriveRecorder.Status>> {
        val rec = DriveRecorder(CameraRig.nominal(CAR))
        val scene = SyntheticScene(truth)
        var y = -1.2 * direction // keeps clear of the cones in front
        val seen = speeds.map { v ->
            y += v * direction
            rec.add(scene.frames(640, 360, CarPose(0.0, y)))
        }
        return rec to seen
    }

    @Test
    fun `records a slow drive in either direction`() {
        val rnd = Random(21)
        val truth = installation(rnd, 0.04, 7.0, 30.0)
        for (direction in listOf(1, -1)) {
            val (rec, seen) = record(truth, List(3) { 0.0 } + List(60) { 0.06 + 0.03 * (it % 3) }, direction)
            println("recorded $direction: ${rec.count} after ${seen.indexOf(DriveRecorder.Status.DONE)}")
            assertEquals(DriveRecorder.Status.WAITING, seen[2])
            assertTrue(DriveRecorder.Status.DONE in seen)
            assertFalse("$seen", DriveRecorder.Status.TOO_FAST in seen)
            val res = AutoCalibrator(CameraRig.nominal(CAR)).solve(rec.frames)!!
            val gap = seamGap(truth, res.rig)
            println("   ${res.seams.values.map { "%d/%.3f".format(it.matches, it.offset) }} ${res.tracked.values}")
            println("   gap %.3f, road %.3f, distance %.2f".format(gap, roadError(truth, res.rig), res.distance))
            assertTrue("weak ${res.weakSeams} ${res.weakCameras}", res.acceptable)
            assertTrue("gap $gap", gap < 0.03)
        }
    }

    @Test
    fun `notices when the car is too fast`() {
        val (rec, seen) = record(CameraRig.nominal(CAR), List(12) { 0.7 })
        assertTrue(DriveRecorder.Status.TOO_FAST in seen)
        assertTrue(rec.count < 4)
    }
}
