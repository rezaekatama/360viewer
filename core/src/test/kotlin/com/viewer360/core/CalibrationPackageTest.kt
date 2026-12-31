package com.viewer360.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CalibrationPackageTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val data = CalibrationData(CAR, rig = installation(Random(4), 0.04, 5.0, 20.0), measured = true)

    @Test
    fun `comes back as it was written`() {
        val files = List(12) { i -> folder.newFile("${11 - i}.jpg").also { it.writeBytes(ByteArray(300) { k -> (i * 7 + k).toByte() }) } }
        val grid = GridLayout(listOf(2, 0, 3, 1), setOf(CameraId.REAR))
        val zip = ByteArrayOutputStream()
        CalibrationPackage(data, grid, driving = true, demo = false).write(zip, files)
        val (back, pictures) = CalibrationPackage.read(ByteArrayInputStream(zip.toByteArray()))
        assertEquals(grid, back.grid)
        assertTrue(back.driving && !back.demo)
        assertEquals(data.toJson(), back.calibration.toJson())
        assertEquals(12, pictures.size)
        for (i in files.indices) assertArrayEquals(files[i].readBytes(), pictures[i])
        // The package itself can be imported as well.
        assertTrue(VendorConfig.CALIBRATION in CalibrationPackage.readConfig(ByteArrayInputStream(zip.toByteArray())))
    }

    @Test
    fun `a result keeps the cameras where they were calculated`() {
        val zip = ByteArrayOutputStream()
        CalibrationPackage.writeResult(zip, data)
        val files = CalibrationPackage.readConfig(ByteArrayInputStream(zip.toByteArray()))
        assertEquals(data.toJson(), CalibrationPackage.exact(files)!!.toJson())
        // The original app gets by with its own files, which are a little coarser.
        println("gap in the original's format %.4f m".format(seamGap(data.rig, VendorConfig.read(files).data.rig)))
        // Once that app has been calibrated anew, the exact values are out of date.
        val other = files[VendorConfig.CALIBRATION]!!.copyOf().also { it[120] = (it[120] + 1).toByte() }
        assertNull(CalibrationPackage.exact(files + (VendorConfig.CALIBRATION to other)))
        assertNull(CalibrationPackage.exact(files + (CalibrationPackage.EXACT to "{}".toByteArray())))
    }

    @Test
    fun `refuses other files`() {
        assertThrows(IOException::class.java) { CalibrationPackage.read(ByteArrayInputStream(ByteArray(50))) }
        assertTrue(CalibrationPackage.readConfig(ByteArrayInputStream(ByteArray(50))).isEmpty())
        val big = ByteArrayOutputStream()
        ZipOutputStream(big).use { it.putNextEntry(ZipEntry("x/${VendorConfig.CALIBRATION}")); repeat(17) { _ -> it.write(ByteArray(1 shl 20)) } }
        assertThrows(IOException::class.java) { CalibrationPackage.readConfig(ByteArrayInputStream(big.toByteArray())) }
    }

    @Test
    fun `reduces pictures without shifting them`() {
        val rgb = IntArray(8 * 4) { i -> (i % 8 / 2 * 40 shl 16) or (i / 8 / 2 * 100 shl 8) or 7 }
        val (small, w, h) = FrameSet.reduced(rgb, 8, 4, 4)
        assertEquals(4 to 2, w to h)
        for (i in small.indices) assertEquals((i % 4 * 40 shl 16) or (i / 4 * 100 shl 8) or 7, small[i])
    }
}
