package com.viewer360.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.hypot

internal val CAR = CarDimensions.AYLA

internal fun installation(rnd: Random, position: Double, angle: Double, focal: Double, lens: Double = 1.0): CameraRig {
    fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
    val f = j(focal)
    return CameraRig(CAR, CameraRig.nominal(CAR).cameras.mapValues { (_, n) ->
        n.copy(
            position = n.position + V3(j(position), j(position), j(position)),
            yawDeg = n.yawDeg + j(angle), pitchDeg = n.pitchDeg + j(angle), rollDeg = j(angle * 0.6),
            focal = n.focal + f, k1 = j(0.01 * lens), cx = 640 + j(8.0 * lens), cy = 360 + j(8.0 * lens),
        )
    })
}

/** Sensor noise and a different exposure per camera. */
internal fun spoil(f: FrameSet, rnd: Random) = FrameSet(f.images.mapValues { (id, img) ->
    val gain = listOf(1.0, 0.8, 1.15, 0.9)[id.ordinal]
    GrayImage(img.width, img.height, FloatArray(img.data.size) { (img.data[it] * gain + rnd.nextGaussian() * 1.5).toFloat() })
})

internal fun drive(truth: CameraRig, rnd: Random, frames: Int, step: Double, turn: Double = 0.0): List<FrameSet> {
    val scene = SyntheticScene(truth)
    val axle = V3(0.0, CAR.rearAxleY, 0.0)
    return (0 until frames).map { k ->
        // The rear axle rolls along a circle.
        val h = turn * k
        val sideways = if (turn == 0.0) 0.0 else step / turn * (1 - Math.cos(h))
        val ahead = if (turn == 0.0) step * k else step / turn * Math.sin(h)
        val a = CarPose(0.0, 0.0, h).rotate(axle)
        spoil(scene.frames(640, 360, CarPose(sideways - a.x, axle.y + ahead - a.y, h)), rnd)
    }
}

/** Largest distance between where neighbours place the same road point, close to the CAR. */
internal fun seamGap(truth: CameraRig, found: CameraRig): Double = Seam.entries.maxOf { s ->
    listOf(0.4, 1.0, 1.6).flatMap { x -> listOf(0.4, 1.0, 1.6).map { V3(s.sideX * (CAR.halfWidth + x), s.sideY * (CAR.halfLength + it), 0.0) } }
        .maxOf { p -> hypot(place(truth, found, s.a, p).x - place(truth, found, s.b, p).x, place(truth, found, s.a, p).y - place(truth, found, s.b, p).y) }
}

internal fun place(truth: CameraRig, found: CameraRig, id: CameraId, p: V3): V3 {
    val q = truth[id].project(p)!!
    val c = found[id]
    val d = c.unproject(q[0], q[1])
    return if (d.z >= -0.01) V3(99.0, 99.0, 0.0) else c.position + d * (-c.position.z / d.z)
}

internal fun roadError(truth: CameraRig, found: CameraRig) = MatLayout().let { m ->
    CameraId.entries.maxOf { id -> m.pointsFor(id, CAR).maxOf { p -> place(truth, found, id, p).let { hypot(it.x - p.x, it.y - p.y) } } }
}

class AutoCalibrationTest {
    private val car = CAR

    @Test
    fun `finds crooked cameras while driving`() {
        for (seed in 1L..4L) {
            val rnd = Random(seed)
            val truth = installation(rnd, 0.05, 9.0, 40.0)
            val before = seamGap(truth, CameraRig.nominal(car))
            val frames = drive(truth, rnd, 18, 0.18, if (seed % 2 == 0L) 0.02 else 0.0)
            val t = System.nanoTime()
            val res = AutoCalibrator(CameraRig.nominal(car)).solve(frames)!!
            val gap = seamGap(truth, res.rig)
            println("seed $seed: gap %.3f -> %.3f, road %.3f, dist %.2f, %d ms".format(before, gap, roadError(truth, res.rig), res.distance, (System.nanoTime() - t) / 1000000))
            println("   ${res.seams.values.map { "%d/%.3f".format(it.matches, it.offset) }} ${res.tracked.values}")
            for (id in CameraId.entries) println("   $id t=${truth[id].let { "%.1f %.1f %.1f f%.0f z%.2f".format(it.yawDeg, it.pitchDeg, it.rollDeg, it.focal, it.position.z) }} r=${res.rig[id].let { "%.1f %.1f %.1f f%.0f z%.2f".format(it.yawDeg, it.pitchDeg, it.rollDeg, it.focal, it.position.z) }}")
            assertTrue("seed $seed is not acceptable: weak ${res.weakSeams} ${res.weakCameras}", res.acceptable)
            assertTrue("seed $seed leaves a gap of $gap m", gap < 0.03)
        }
    }

    @Test
    fun `fine-tunes a parked car`() {
        for (seed in 11L..14L) {
            val rnd = Random(seed)
            val truth = installation(rnd, 0.03, 6.0, 25.0)
            // An earlier calibration, since when a camera was knocked and others settled.
            val old = CameraRig(car, truth.cameras.mapValues { (id, c) ->
                val a = if (id == CameraId.LEFT) 2.5 else 0.6
                c.copy(yawDeg = c.yawDeg + (rnd.nextDouble() * 2 - 1) * a, pitchDeg = c.pitchDeg + (rnd.nextDouble() * 2 - 1) * a)
            })
            val before = seamGap(truth, old)
            val res = AutoCalibrator(old).solve(listOf(spoil(SyntheticScene(truth).frames(640, 360), rnd)))!!
            val after = seamGap(truth, res.rig)
            println("parked $seed: gap %.3f -> %.3f, road %.3f -> %.3f, %s".format(before, after, roadError(truth, old), roadError(truth, res.rig), res.seams.values.map { "%d/%.3f".format(it.matches, it.offset) }))
            assertEquals(0.0, res.distance, 0.0)
            assertTrue("seed $seed is not acceptable: weak ${res.weakSeams}", res.acceptable)
            assertTrue("seed $seed leaves a gap of $after", after < 0.04)
        }
    }

    @Test
    fun `does not trust a road without texture`() {
        val blank = FrameSet(CameraId.entries.associateWith { GrayImage(640, 360, FloatArray(640 * 360) { 120f }) })
        assertFalse(AutoCalibrator(CameraRig.nominal(car)).solve(List(18) { blank })?.acceptable ?: false)
        assertFalse(AutoCalibrator(CameraRig.nominal(car)).solve(listOf(blank))!!.acceptable)
    }

    @Test
    fun `splits the combined picture`() {
        val layout = GridLayout(listOf(3, 1, 0, 2), setOf(CameraId.REAR))
        val scene = SyntheticScene(CameraRig.nominal(car))
        val split = FrameSet.fromGrid(scene.renderGrid(320, 180, layout), 320, 180, layout)
        val direct = scene.frames(160, 90)
        for (id in CameraId.entries) for (i in direct[id].data.indices) assertEquals("$id $i", direct[id].data[i], split[id].data[i], 1.01f)
    }
}
