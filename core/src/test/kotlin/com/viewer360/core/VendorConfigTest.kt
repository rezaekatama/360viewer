package com.viewer360.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.atan
import kotlin.math.hypot

class VendorConfigTest {
    private val car = CarDimensions(length = 4.7, width = 1.84, height = 1.65)

    private fun installation(seed: Long): CameraRig {
        val rnd = Random(seed)
        fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
        return CameraRig(car, CameraRig.nominal(car).cameras.mapValues { (_, n) ->
            n.copy(
                position = n.position + V3(j(0.05), j(0.05), j(0.05)), yawDeg = n.yawDeg + j(6.0), pitchDeg = n.pitchDeg + j(6.0), rollDeg = j(4.0),
                focal = n.focal + j(30.0), k1 = j(0.01), k2 = j(0.001), cx = 640 + j(12.0), cy = 360 + j(12.0),
            )
        })
    }

    /** How far apart two rigs put the same picture points onto the road, around the car. */
    private fun difference(a: CameraRig, b: CameraRig) = CameraId.entries.maxOf { id ->
        MatLayout().pointsFor(id, car).maxOf { p ->
            val q = a[id].project(p)!!
            val d = b[id].unproject(q[0], q[1])
            val g = b[id].position + d * (-b[id].position.z / d.z)
            hypot(g.x - p.x, g.y - p.y)
        }
    }

    /** The 720p defaults of the original app, typed in from its decompiled code. */
    private fun originalDefaults(pattern: Int = 10): ByteArray {
        val b = ByteBuffer.allocate(VendorCalibration.WRITTEN).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x12).putInt(2)
        for (v in listOf(1.8f, 4.9f, 1.2f, 1.2f)) b.putFloat(v)
        b.putInt(pattern)
        for (v in listOf(3.0f, 1.6f, 1.4f, 0.2f, 0.3f, 1.6f, 0.6f, 1.0f, 1.1f, 1.1f, 0f, 0f, 0f, 0f)) b.putFloat(v)
        for (v in listOf(646, 368, 628, 367, 652, 352, 654, 370)) b.putInt(v)
        for (v in listOf(
            285, 387, 348, 387, 223, 445, 275, 463, 902, 381, 965, 376, 978, 450, 1031, 430,
            268, 386, 327, 388, 205, 444, 250, 464, 907, 374, 971, 370, 992, 447, 1043, 426,
            248, 382, 265, 381, 223, 428, 235, 432, 1065, 326, 1093, 324, 1110, 399, 1132, 386,
            212, 316, 241, 315, 177, 380, 197, 388, 1023, 370, 1040, 373, 1051, 424, 1065, 422,
        )) b.putInt(v)
        for (i in 0x174 until VendorCalibration.WRITTEN) if (i !in 0x184..0x405) b.put(i, (i * 7).toByte())
        return b.array()
    }

    @Test
    fun `reads the original layout`() {
        val c = VendorCalibration.parse(originalDefaults())
        assertTrue(c.plausible)
        assertEquals(0x12, c.lensType)
        assertEquals(10, c.patternType)
        assertEquals(4.9, c.length, 1e-6)
        assertEquals(1.1, c.cameraHeight(CameraId.RIGHT), 1e-6)
        assertEquals(654 to 370, c.centre(CameraId.RIGHT))
        assertArrayEquals(doubleArrayOf(1065.0, 422.0), c.marks(CameraId.RIGHT)[7], 0.0)
        assertNull(c.lensPath(CameraId.FRONT))
        assertArrayEquals(originalDefaults(), c.toBytes())
    }

    /** Positions computed by the original's own code, x mirrored to our direction. */
    @Test
    fun `expects the mats where the original does`() {
        val c = CarDimensions(length = 5.0, width = 2.0)
        fun check(type: Int, id: CameraId, vararg xy: Double) {
            val p = VendorCalibration.patternOf(type)!!.worldPoints(id, c)
            for (i in 0..3) assertTrue("type $type $id #$i: ${p[i]}", hypot(p[i].x - xy[2 * i], p[i].y - xy[2 * i + 1]) < 1e-9)
        }
        check(10, CameraId.FRONT, -1.9, 3.4, -1.3, 3.4, -1.9, 2.8, -1.3, 2.8)
        check(36, CameraId.LEFT, -2.1, -3.6, -2.1, -2.6, -1.1, -3.6, -1.1, -2.6)
        check(37, CameraId.REAR, 2.3, -3.6, 1.3, -3.6, 2.3, -2.6, 1.3, -2.6)
        check(30, CameraId.RIGHT, 2.3, 3.75, 2.3, 2.75, 1.3, 3.75, 1.3, 2.75)
        check(23, CameraId.FRONT, -2.4, 3.88, -1.2, 3.88, -2.4, 2.68, -1.2, 2.68)
        assertNull(VendorCalibration.patternOf(15))
    }

    @Test
    fun `survives a round trip through the original's files`() {
        for (seed in 1L..6L) {
            val rig = installation(seed)
            val files = VendorConfig.write(CalibrationData(car, MatLayout(), rig, measured = true))
            assertEquals(setOf(VendorConfig.CALIBRATION, "0.brp", "1.brp", "2.brp", "3.brp"), files.keys)
            assertEquals(VendorCalibration.WRITTEN, files.getValue(VendorConfig.CALIBRATION).size)
            val back = VendorConfig.read(files)
            assertTrue(back.lensKnown)
            assertTrue(back.data.calibrated)
            assertEquals(car.length, back.data.car.length, 1e-6)
            assertEquals(car.mirrorFromFront, back.data.car.mirrorFromFront, 1e-6)
            val d = difference(rig, back.data.rig)
            println("round trip $seed: %.3f m, rms %s".format(d, back.rmsPixels.values.joinToString { "%.2f".format(it) }))
            assertTrue("seed $seed is off by $d m", d < 0.04)
        }
    }

    @Test
    fun `estimates the lens when only the points are known`() {
        for (seed in 1L..4L) {
            val rig = installation(seed)
            val files = VendorConfig.write(CalibrationData(car, MatLayout(), rig)).filterKeys { it == VendorConfig.CALIBRATION }
            val back = VendorConfig.read(files)
            assertFalse(back.lensKnown)
            val d = difference(rig, back.data.rig)
            println("without lens $seed: %.3f m".format(d))
            assertTrue("seed $seed is off by $d m", d < 0.08)
        }
    }

    /** The pinhole picture behind a table can have any scale. */
    @Test
    fun `understands magnified lens tables`() {
        val rig = installation(3)
        val files = VendorConfig.write(CalibrationData(car, MatLayout(), rig)).toMutableMap()
        for (id in CameraId.entries) {
            val cam = rig[id]
            val pinhole = cam.focal * 1.25
            val n = 60000
            val b = ByteBuffer.allocate(4 * (7 + 100 + n)).order(ByteOrder.LITTLE_ENDIAN)
            b.putFloat(0.1f).putFloat(100f)
            repeat(100) { b.putFloat(1f) }
            b.putFloat(0.1f).putFloat(0f).putFloat(0f).putFloat(1f).putFloat(n.toFloat())
            repeat(n) { i ->
                val r = (i + 0.5) * 0.1
                val t = atan(r / pinhole)
                b.putFloat((cam.focal * t * (1 + t * t * (cam.k1 + t * t * cam.k2)) / r).toFloat())
            }
            files[VendorConfig.lensFile(id)] = b.array()
        }
        val d = difference(rig, VendorConfig.read(files).data.rig)
        assertTrue("off by $d m", d < 0.05)
    }

    @Test
    fun `keeps what it does not know`() {
        val rig = installation(2)
        val view = ByteArray(VendorView.SIZE) { (it * 31).toByte() }
        val existing = mapOf(VendorConfig.CALIBRATION to originalDefaults(), VendorConfig.VIEW to view)
        val files = VendorConfig.write(CalibrationData(car, MatLayout(), rig), existing) { it.maxWheelAngle = 30 }
        val calib = files.getValue(VendorConfig.CALIBRATION)
        val before = originalDefaults()
        for (i in (0..7) + (0x174..0x183) + (0x406 until calib.size)) assertEquals("byte $i", before[i], calib[i])
        val out = files.getValue(VendorConfig.VIEW)
        assertEquals(30, VendorView.parse(out).maxWheelAngle)
        for (i in view.indices) if (i !in 0x40e..0x40f) assertEquals("view byte $i", view[i], out[i])
        assertEquals("/bhd1/3603D/3.brp", VendorCalibration.parse(calib).lensPath(CameraId.RIGHT))
    }

    @Test
    fun `rejects rubbish`() {
        assertThrows(VendorConfigException::class.java) { VendorConfig.read(emptyMap()) }
        assertThrows(VendorConfigException::class.java) { VendorConfig.read(mapOf(VendorConfig.CALIBRATION to ByteArray(100))) }
        assertThrows(VendorConfigException::class.java) { VendorConfig.read(mapOf(VendorConfig.CALIBRATION to ByteArray(0x540))) }
        assertThrows(VendorConfigException::class.java) { LensTable.parse(ByteArray(400) { 0x7f }) }
        assertThrows(VendorConfigException::class.java) { VendorConfig.read(mapOf(VendorConfig.CALIBRATION to originalDefaults(pattern = 15))) }
    }

    @Test
    fun `imports the original's defaults`() {
        val back = VendorConfig.read(mapOf(VendorConfig.CALIBRATION to originalDefaults()))
        println("defaults: rms ${back.rmsPixels} " + CameraId.entries.joinToString { id -> back.data.rig[id].let { "$id yaw %.1f pitch %.1f f %.0f z %.2f".format(it.yawDeg, it.pitchDeg, it.focal, it.position.z) } })
        assertEquals(0.6, back.data.mats.size, 1e-6)
    }

    /** An installation that relies on the lens tables of the head unit, all cameras having the same lens. */
    private fun sharedLens(): Pair<CameraRig, ByteArray> {
        val rig = installation(5).let { r -> CameraRig(car, r.cameras.mapValues { it.value.copy(focal = 352.0, k1 = 0.012, k2 = -0.001) }) }
        val calib = VendorConfig.write(CalibrationData(car, MatLayout(), rig)).getValue(VendorConfig.CALIBRATION)
        val b = ByteBuffer.wrap(calib).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0, 21).putInt(4, 9)
        for (i in 0x205..0x405) b.put(i, 0)
        return rig to calib
    }

    @Test
    fun `finds the lens table of the head unit`() {
        val (rig, calib) = sharedLens()
        val table = LensTable.of(rig[CameraId.FRONT]).toBytes()
        val asked = ArrayList<String>()
        val back = VendorConfig.read(mapOf(VendorConfig.CALIBRATION to calib)) { asked += it; table }
        assertEquals(listOf("param/6048_1335.brp"), asked.distinct())
        assertTrue(back.lensKnown)
        val d = difference(rig, back.data.rig)
        assertTrue("off by $d m", d < 0.04)

        // A table chosen by hand in the original goes first.
        ByteBuffer.wrap(calib).put(0x184, 1)
        "param/9003.brp".toByteArray().copyInto(calib, 0x185)
        asked.clear()
        VendorConfig.read(mapOf(VendorConfig.CALIBRATION to calib)) { asked += it; table }
        assertEquals(listOf("param/9003.brp"), asked.distinct())
    }

    @Test
    fun `does not trust the table of a different lens`() {
        val (rig, calib) = sharedLens()
        val wrong = LensTable.of(rig[CameraId.FRONT].copy(k1 = -0.12, k2 = 0.0)).toBytes()
        val back = VendorConfig.read(mapOf(VendorConfig.CALIBRATION to calib)) { wrong }
        val d = difference(rig, back.data.rig)
        println("wrong table: known ${back.lensKnown}, off by %.3f m, rms ${back.rmsPixels.values}".format(d))
        assertFalse(back.lensKnown)
        assertTrue("off by $d m", d < 0.08)
    }

    @Test
    fun `an unreadable table does not stop the import`() {
        val (rig, calib) = sharedLens()
        val back = VendorConfig.read(mapOf(VendorConfig.CALIBRATION to calib)) { ByteArray(400) { 0x7f } }
        assertFalse(back.lensKnown)
        assertTrue(difference(rig, back.data.rig) < 0.08)
    }

    @Test
    fun `chooses lens tables like the original`() {
        assertEquals("param/1002A_225.brp", VendorLenses.table(0x12, 2))
        assertEquals("param/1002A_GC2053.brp", VendorLenses.table(0x12, 0x16))
        assertEquals("param/8307-h65.brp", VendorLenses.table(0xe, 3))
        assertEquals("param/origin.brp", VendorLenses.table(1, 0))
        assertEquals("param/origin.brp", VendorLenses.table(99, 0))
    }

    @Test
    fun `translates the original's settings`() {
        val fresh = VendorSettings.of(emptyMap<String, Any>())
        assertEquals(TriggerSettings(reverseHoldMs = 0, turnHoldMs = 0), fresh.triggers)
        assertFalse(fresh.invertSteering)
        val changed = VendorSettings.of(
            mapOf(
                "AVM_LEFT_RIGHT_START" to false, "AVM_DOOR_START" to false, "AVM_RADAR_START_DISTANCE_VIEW" to 100, "AVM_TURN_START_AVM_SPEED_LIMIT" to 30,
                "AVM_REVERSE_OUTPUT_DELAY_TIME" to 5, "AVM_TURN_OUTPUT_DELAY_TIME" to 10, "AVM_TRACK_REVERSAL" to true, "AVM_SPEED_CLOSE_VIEW" to -1,
            ),
        )
        assertEquals(TriggerSettings(false, true, false, 100, 30, 0, 5000, 10000), changed.triggers)
        assertTrue(changed.invertSteering)
        // "Always" and types from another version
        assertEquals(0, VendorSettings.of(mapOf("AVM_TURN_START_AVM_SPEED_LIMIT" to 1000, "AVM_DOOR_START" to "x")).triggers.turnMaxSpeed)
    }
}
