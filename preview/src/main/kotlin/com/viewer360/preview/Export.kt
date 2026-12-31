package com.viewer360.preview

import com.viewer360.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.awt.image.BufferedImage
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Random
import javax.imageio.ImageIO

/**
 * Writes the draw calls the app would issue, together with the matching synthetic camera picture,
 * so that render.js can execute them with WebGL. Arguments: the directory, and "car" or "blind" for only
 * the car model or the blind spot views.
 *
 * The cameras are deliberately mounted crooked. "calibrated" scenes use what the calibrator recovers
 * from the marked mat corners, "from-road" ones what it recovers from a drive without any mats,
 * "uncalibrated" ones assume the nominal mounting.
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "preview/out").apply { mkdirs() }
    val export = Export(out)
    if ("car" !in args && "blind" !in args) street(out, export)
    if ("blind" !in args) car(export)
    if ("car" !in args) blindSpot(export)
    export.write()
    println("wrote ${out.absolutePath}")
}

private fun street(out: File, export: Export) {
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
    fun add(name: String, view: MainView, rig: CameraRig = solved, picture: String = "street", state: VehicleState = VehicleState(), options: SceneOptions = SceneOptions(), orbit: Orbit = Orbit(), w: Int = 1024, h: Int = 600) {
        export.add(name, picture, w, h, SceneBuilder(rig).build(w, h, view, orbit, state, options))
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
}

/** The Ayla in its real size, as recorded from the outside and in the views of the app. */
private fun car(export: Export) {
    val small = CarDimensions.AYLA
    val rig = CameraRig.nominal(small)
    export.picture("small") { SyntheticScene(rig) }
    val builder = SceneBuilder(rig)
    val alone = SceneOptions(ScreenLayout.FULL, model = CarModel.AYLA, paint = Rgba(0.94f, 0.26f, 0.07f), showTrajectory = false)
    val beside = alone.copy(layout = ScreenLayout.BIRD_LEFT, showTrajectory = true)
    CarMesh.prepare(small, alone.model, alone.paint, alone.carOpacity)?.join()
    fun outside(name: String, azimuth: Double, elevation: Double, distance: Double = 5.5) =
        export.add("ayla-$name", "small", 1600, 900, builder.build(1600, 900, MainView.THREE_D, Orbit(azimuth, elevation, distance), VehicleState(), alone))
    outside("front", 32.0, 13.0)
    outside("side", 270.0, 12.0)
    outside("rear", 210.0, 16.0)
    outside("nose", 0.0, 12.0)
    outside("tail", 180.0, 12.0)
    outside("high", 325.0, 42.0)
    fun inside(name: String, orbit: Orbit, state: VehicleState, options: SceneOptions = beside) =
        export.add("ayla-$name", "small", 1024, 600, builder.build(1024, 600, MainView.THREE_D, orbit, state, options))
    inside("app", Orbit(150.0, 28.0, 6.5), VehicleState(leftIndicator = true, steering = 0.7))
    inside("doors", Orbit(205.0, 35.0, 6.5), VehicleState(reversing = true, doors = Doors(frontLeft = true, rearRight = true, trunk = true)))
    // Lamps at work and number plates.
    val plates = beside.copy(plate = NumberPlate("B 1234 ABC", "05.27"))
    inside("left", Orbit(205.0, 24.0, 5.5), VehicleState(leftIndicator = true), plates)
    inside("right", Orbit(30.0, 20.0, 5.5), VehicleState(rightIndicator = true), plates.copy(plate = plates.plate.copy(white = true)))
    inside("reverse", Orbit(170.0, 24.0, 5.5), VehicleState(reversing = true), plates.copy(plate = NumberPlate("AB 123 C")))
    inside("generic", Orbit(200.0, 24.0, 5.5), VehicleState(reversing = true, hazard = true), plates.copy(model = CarModel.GENERIC))
    inside("bonnet", Orbit(40.0, 25.0, 6.5), VehicleState(rightIndicator = true, doors = Doors(frontRight = true, rearLeft = true, hood = true)))
}

/** The views that come with a turn signal, with traffic in the next lane. */
private fun blindSpot(export: Export) {
    val rig = CameraRig.nominal(CarDimensions.AYLA)
    val options = SceneOptions(ScreenLayout.BIRD_LEFT, model = CarModel.AYLA, paint = Rgba(0.94f, 0.26f, 0.07f), plate = NumberPlate("B 1234 ABC", "05.27"))
    val builder = SceneBuilder(rig)
    CarMesh.prepare(CarDimensions.AYLA, options.model, options.paint, options.carOpacity)?.join()
    fun add(name: String, left: Boolean, alert: BlindSpotAlert, vararg traffic: SyntheticScene.Traffic) {
        export.picture("lane-$name", traffic.toList()) { SyntheticScene(rig, open = true) }
        val state = VehicleState(leftIndicator = left, rightIndicator = !left)
        export.add("blind-$name", "lane-$name", 1024, 600, builder.build(1024, 600, if (left) MainView.LEFT else MainView.RIGHT, Orbit(), state, options, true, alert))
    }
    add("clear", true, BlindSpotAlert.NONE)
    add("behind", true, BlindSpotAlert.PRESENT, SyntheticScene.Traffic(-2.7, -6.0))
    add("beside", false, BlindSpotAlert.DANGER, SyntheticScene.Traffic(2.1, -2.6, bike = true, color = 0xb02a2a))
    add("closing", true, BlindSpotAlert.DANGER, SyntheticScene.Traffic(-2.0, -5.2, bike = true, color = 0x2a5fb0))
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

private fun image(scene: SyntheticScene, file: File, traffic: List<SyntheticScene.Traffic> = emptyList()) {
    val img = BufferedImage(2560, 1440, BufferedImage.TYPE_INT_RGB)
    img.setRGB(0, 0, 2560, 1440, scene.renderGrid(2560, 1440, traffic = traffic), 0, 2560)
    ImageIO.write(img, "png", file)
}

/** Collects scenes; meshes are stored once however many scenes show them. */
internal class Export(private val out: File) {
    private val scenes = JSONArray()
    private val meshes = JSONArray()
    private val known = java.util.IdentityHashMap<Mesh, Int>()

    /** Keeps the picture of an earlier run. */
    fun picture(name: String, traffic: List<SyntheticScene.Traffic> = emptyList(), scene: () -> SyntheticScene) {
        val file = File(out, "$name.png")
        if (!file.exists()) image(scene(), file, traffic)
    }

    private fun index(m: Mesh) = known.getOrPut(m) {
        fun base64(bytes: Int, fill: (ByteBuffer) -> Unit) =
            Base64.getEncoder().encodeToString(ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN).also(fill).array())
        meshes.put(
            JSONObject().put("format", m.format.name)
                .put("v", base64(m.vertices.size * 4) { it.asFloatBuffer().put(m.vertices) })
                .put("i", base64(m.indices.size * 2) { it.asShortBuffer().put(m.indices) }),
        )
        meshes.length() - 1
    }

    private fun numbers(a: FloatArray?) = a?.let { v -> JSONArray(v.map { it.toDouble() }) } ?: JSONObject.NULL

    fun add(name: String, picture: String, w: Int, h: Int, panes: List<PaneScene>, grid: GridLayout = GridLayout()) {
        val shown = panes.map { p ->
            val draws = p.draws.map { d ->
                JSONObject().put("mesh", index(d.mesh)).put("m", numbers(d.transform)).put("blend", d.blend.name).put("eye", numbers(d.eye))
                    .put("depth", d.depth).put("cull", d.cull).put("quadrant", numbers(d.camera?.let(grid::uniform)))
            }
            JSONObject().put("rect", JSONArray(listOf(p.pane.x, p.pane.y, p.pane.width, p.pane.height))).put("draws", JSONArray(draws))
        }
        scenes.put(JSONObject().put("name", name).put("picture", picture).put("width", w).put("height", h).put("panes", JSONArray(shown)))
    }

    fun write() {
        val shaders = listOf(
            Shaders.TEXTURED_VERTEX, Shaders.TEXTURED_FRAGMENT_2D, Shaders.COLORED_VERTEX, Shaders.COLORED_FRAGMENT, Shaders.LIT_VERTEX, Shaders.LIT_FRAGMENT,
        )
        File(out, "scenes.json").writeText(JSONObject().put("scenes", scenes).put("meshes", meshes).put("shaders", JSONArray(shaders)).toString())
    }
}
