package com.viewer360.preview

import com.viewer360.core.*
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.hypot

/**
 * Calculates the calibration from a package that the app has exported. Arguments: the package and a directory, which
 * receives the result for the import, and scenes for render.js that show it before and after.
 */
fun main(args: Array<String>) {
    val out = File(args[1]).apply { mkdirs() }
    val (pack, encoded) = File(args[0]).inputStream().use(CalibrationPackage::read)
    val pictures = encoded.map { ImageIO.read(ByteArrayInputStream(it)) ?: error("Unreadable picture") }
    val car = pack.calibration.car
    println("${pictures.size} pictures of ${pictures[0].width}x${pictures[0].height}, ${if (pack.driving) "driving" else "parked"}${if (pack.demo) ", DEMO" else ""}")
    println("car $car")
    val frames = pictures.map { p ->
        val rgb = p.scaled(1280, 720)
        FrameSet.fromGrid(rgb.getRGB(0, 0, 1280, 720, null, 0, 1280), 1280, 720, pack.grid)
    }
    for ((id, g) in frames.last().images) println("%-5s brightness %.0f".format(id, g.data.average()))
    val stored = pack.calibration.takeIf { it.calibrated }?.rig
    // A drive tells everything by itself, and the stored calibration may be the very reason for all this.
    val start = if (pack.driving) CameraRig.nominal(car) else stored ?: CameraRig.nominal(car).also { println("WARNING: parked and without calibration, so this may fail") }
    val result = AutoCalibrator(start).solve(frames) ?: error("The road cannot be followed in every picture")
    println("distance %.2f m, tracked %s".format(result.distance, result.tracked))
    for ((seam, q) in result.seams) println("%-12s %4d matches, off by %.1f cm%s".format(seam, q.matches, q.offset * 100, if (seam in result.weakSeams) "  WEAK" else ""))
    for (id in CameraId.entries) println("$id ${result.rig[id]}")
    println(if (result.acceptable) "acceptable" else "NOT RELIABLE")

    val data = CalibrationData(car, MatLayout(), result.rig, measured = true)
    val file = File(out, "360viewer-hasil.zip")
    file.outputStream().use { CalibrationPackage.writeResult(it, data) }
    // What the import will make of it.
    val files = file.inputStream().use(CalibrationPackage::readConfig)
    val back = CalibrationPackage.exact(files) ?: error("The result cannot be read back")
    val vendor = VendorConfig.read(files)
    val off = CameraId.entries.maxOf { id ->
        MatLayout().pointsFor(id, car).maxOf { p -> val a = result.rig[id].project(p)!!; val b = vendor.data.rig[id].project(p)!!; hypot(a[0] - b[0], a[1] - b[1]) }
    }
    println("in the original's format points are off by up to %.2f px".format(off))

    ImageIO.write(pictures.last().scaled(minOf(2560, pictures.last().width), minOf(1440, pictures.last().height)), "png", File(out, "camera.png"))
    val export = Export(out)
    val options = SceneOptions(ScreenLayout.BIRD_LEFT, showTrajectory = false)
    for ((name, rig) in listOf("before" to (stored ?: CameraRig.nominal(car)), "after" to back.rig)) {
        export.add(name, "camera", 1600, 900, SceneBuilder(rig).build(1600, 900, MainView.THREE_D, Orbit(180.0, 60.0, 9.0), VehicleState(), options), pack.grid)
    }
    export.write()
    println("wrote ${file.absolutePath}")
}

private fun BufferedImage.scaled(w: Int, h: Int): BufferedImage {
    if (width == w && height == h && type == BufferedImage.TYPE_INT_RGB) return this
    val small = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
    val g = small.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
    g.drawImage(this, 0, 0, w, h, null)
    g.dispose()
    return small
}
