package com.viewer360.preview

import com.viewer360.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.awt.image.BufferedImage
import java.io.File
import java.util.Random
import javax.imageio.ImageIO

/**
 * Writes the draw calls the app would issue, together with the matching synthetic camera picture,
 * so that render.js can execute them with WebGL.
 *
 * The cameras are deliberately mounted crooked. "calibrated" scenes use what the calibrator recovers
 * from the marked mat corners, "from-road" ones what it recovers from a drive without any mats,
 * "uncalibrated" ones assume the nominal mounting.
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "preview/out").apply { mkdirs() }
    val car = CarDimensions()
    val mats = MatLayout()
    val nominal = CameraRig.nominal(car)
    val rnd = Random(3)
    fun j(s: Double) = (rnd.nextDouble() * 2 - 1) * s
    val truth = CameraRig(
        car,
        nominal.cameras.mapValues { (_, c) ->
            c.copy(position = c.position + V3(j(.06), j(.06), j(.06)), yawDeg = c.yawDeg + j(7.0), pitchDeg = c.pitchDeg + j(8.0), rollDeg = j(5.0), focal = c.focal + j(10.0))
        },
    )
    val solved = CameraRig(
        car,
        CameraId.entries.associateWith { id ->
            val world = mats.pointsFor(id, car)
            val marks = world.map { p -> truth[id].project(p)!!.let { doubleArrayOf(it[0] + rnd.nextGaussian() * .7, it[1] + rnd.nextGaussian() * .7) } }
            Calibrator.solve(nominal[id], world, marks).also { println("$id: rms %.2f px".format(it.rmsPixels)) }.camera
        },
    )
    // The same without mats: a short drive, four pictures every 18 cm.
    val scene = SyntheticScene(truth)
    val road = AutoCalibrator(nominal).solve((0 until 18).map { scene.frames(640, 360, CarPose(0.0, -0.18 * (17 - it))) })!!
    println("from the road: ${road.seams.entries.joinToString { (s, q) -> "$s %.1f cm".format(q.offset * 100) }}, usable: ${road.acceptable}")
    original(File(out, "original").apply { mkdirs() }, road.rig)

    image(scene, File(out, "street.png"))
    image(SyntheticScene(truth, mats), File(out, "mats.png"))

    val radar = VehicleState.NO_ECHO.toMutableList().also { it[7] = 0.9f; it[8] = 0.45f; it[9] = 0.3f; it[10] = 1.2f }
    val scenes = JSONArray()
    fun add(name: String, view: MainView, rig: CameraRig = solved, picture: String = "street", state: VehicleState = VehicleState(), options: SceneOptions = SceneOptions(), orbit: Orbit = Orbit(), w: Int = 1024, h: Int = 600) {
        scenes.put(export(name, picture, w, h, SceneBuilder(rig).build(w, h, view, orbit, state, options)))
    }
    add("01-front", MainView.FRONT, state = VehicleState(steering = 0.35))
    add("02-reverse", MainView.REAR, state = VehicleState(reversing = true, steering = 0.6, radar = radar))
    add("03-left-turn", MainView.LEFT, state = VehicleState(leftIndicator = true))
    add("04-width", MainView.WIDTH)
    add("05-3d", MainView.THREE_D, state = VehicleState(doors = Doors(frontLeft = true)), orbit = Orbit(215.0, 32.0))
    add("06-3d-full", MainView.THREE_D, options = SceneOptions(layout = ScreenLayout.FULL), orbit = Orbit(150.0, 28.0, 8.0), w = 1280, h = 720)
    add("07-wheel-right", MainView.RIGHT, options = SceneOptions(layout = ScreenLayout.BIRD_RIGHT, alternate = true))
    add("08-mats-calibrated", MainView.FRONT, picture = "mats", options = SceneOptions(showTrajectory = false))
    add("09-mats-uncalibrated", MainView.FRONT, rig = nominal, picture = "mats", options = SceneOptions(showTrajectory = false))
    add("10-street-uncalibrated", MainView.FRONT, rig = nominal, options = SceneOptions(showTrajectory = false))
    add("11-street-from-road", MainView.FRONT, rig = road.rig, options = SceneOptions(showTrajectory = false))
    // The Ayla in its real size, as recorded from the outside and in the views of the app.
    val small = CarDimensions(3.66, 1.60, 1.52, 2.45, 0.46, 1.27, 0.60, 0.95, 0.95)
    val ayla = SceneOptions(ScreenLayout.FULL, model = CarModel.AYLA, paint = Rgba(0.94f, 0.33f, 0.11f), showTrajectory = false)
    val smallRig = CameraRig.nominal(small)
    CarMesh.prepare(small, ayla.model, ayla.paint, ayla.carOpacity)?.join()
    for ((name, azimuth, elevation) in listOf(Triple("front", 28.0, 14.0), Triple("side", 270.0, 12.0), Triple("rear", 205.0, 18.0), Triple("nose", 0.0, 12.0), Triple("tail", 180.0, 12.0), Triple("high", 325.0, 40.0))) {
        add("ayla-$name", MainView.THREE_D, smallRig, options = ayla, orbit = Orbit(azimuth, elevation, 5.6), w = 1280, h = 720)
    }
    add("ayla-app", MainView.THREE_D, smallRig, state = VehicleState(leftIndicator = true, steering = 0.7), options = ayla.copy(layout = ScreenLayout.BIRD_LEFT, showTrajectory = true), orbit = Orbit(150.0, 28.0, 6.5))
    add("ayla-doors", MainView.THREE_D, smallRig, state = VehicleState(reversing = true, doors = Doors(frontLeft = true, rearRight = true, trunk = true)), options = ayla.copy(layout = ScreenLayout.BIRD_LEFT), orbit = Orbit(205.0, 35.0, 6.5))
    File(out, "scenes.json").writeText(
        JSONObject().put("scenes", scenes)
            .put("shaders", JSONArray(listOf(Shaders.TEXTURED_VERTEX, Shaders.TEXTURED_FRAGMENT_2D, Shaders.COLORED_VERTEX, Shaders.COLORED_FRAGMENT)))
            .toString(),
    )
    println("wrote ${out.absolutePath}")
}

/** Files for the original app, and where its own code has to find some road points if it reads them correctly. */
private fun original(dir: File, rig: CameraRig) {
    for ((name, bytes) in VendorConfig.write(CalibrationData(rig.car, MatLayout(), rig, measured = true))) File(dir, name).writeBytes(bytes)
    val expected = JSONObject()
    for (id in CameraId.entries) {
        val points = MatLayout().pointsFor(id, rig.car).map { p -> rig[id].project(p)!!.let { listOf(p.x, p.y, it[0], it[1]) } }
        expected.put(id.ordinal.toString(), JSONArray(points.map { JSONArray(it) }))
    }
    File(dir, "expected.json").writeText(expected.toString())
}

private fun image(scene: SyntheticScene, file: File) {
    val img = BufferedImage(2560, 1440, BufferedImage.TYPE_INT_RGB)
    img.setRGB(0, 0, 2560, 1440, scene.renderGrid(2560, 1440), 0, 2560)
    ImageIO.write(img, "png", file)
}

private fun export(name: String, picture: String, w: Int, h: Int, panes: List<PaneScene>) = JSONObject()
    .put("name", name).put("picture", picture).put("width", w).put("height", h)
    .put(
        "panes",
        JSONArray(
            panes.map { p ->
                JSONObject().put("rect", JSONArray(listOf(p.pane.x, p.pane.y, p.pane.width, p.pane.height))).put(
                    "draws",
                    JSONArray(
                        p.draws.map { d ->
                            JSONObject().put("format", d.mesh.format.name).put("v", JSONArray(d.mesh.vertices.map { it.toDouble() }))
                                .put("i", JSONArray(d.mesh.indices.map { it.toInt() and 0xffff }))
                                .put("m", JSONArray(d.transform.map { it.toDouble() })).put("blend", d.blend.name)
                                .put("depth", d.depth).put("cull", d.cull)
                                .put("quadrant", d.camera?.let { c -> JSONArray(GridLayout().uniform(c).map { it.toDouble() }) } ?: JSONObject.NULL)
                        },
                    ),
                )
            },
        ),
    )
