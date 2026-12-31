package com.viewer360.core

import kotlin.math.cos
import kotlin.math.sin

enum class MainView {
    FRONT, REAR, LEFT, RIGHT,

    /** Both sides at once, looking along the front wheels. */
    WIDTH,
    THREE_D,
}

enum class ScreenLayout { BIRD_LEFT, BIRD_RIGHT, FULL }

data class Pane(val x: Int, val y: Int, val width: Int, val height: Int) {
    val aspect get() = width.toDouble() / maxOf(1, height)
}

data class SceneOptions(
    val layout: ScreenLayout = ScreenLayout.BIRD_LEFT,
    val showTrajectory: Boolean = true,
    val showRadar: Boolean = true,
    /** Second flavour of each view: raw camera picture front/rear, wheel close-up left/right. */
    val alternate: Boolean = false,
    /** Rear picture like a rear-view mirror: what is left of the car is left on screen. */
    val mirrorRear: Boolean = true,
    val invertSteering: Boolean = false,
    val maxWheelAngleDeg: Double = 35.0,
    val model: CarModel = CarModel.GENERIC,
    val paint: Rgba = Rgba(0.78f, 0.80f, 0.83f),
    val carOpacity: Float = 1f,
)

/** Direction and distance of the virtual camera in the 3D view. */
data class Orbit(val azimuthDeg: Double = 180.0, val elevationDeg: Double = 38.0, val distance: Double = 8.6) {
    fun dragged(dxDeg: Double, dyDeg: Double) =
        copy(azimuthDeg = (azimuthDeg + dxDeg).mod(360.0), elevationDeg = (elevationDeg + dyDeg).coerceIn(12.0, 88.0))

    fun zoomed(factor: Double) = copy(distance = (distance / factor).coerceIn(5.5, 13.0))
}

enum class Blend { NONE, ADD, ALPHA }

/** One draw call. [camera] selects the quadrant of the camera picture for textured meshes. */
class Draw(
    val mesh: Mesh,
    val transform: FloatArray,
    val blend: Blend,
    val depth: Boolean = false,
    val cull: Boolean = false,
    val camera: CameraId? = null,
)

class PaneScene(val pane: Pane, val draws: List<Draw>)

/**
 * Turns the current state into draw calls. Contains no GL so that exactly what the car shows can
 * also be rendered and checked on a computer (see the preview module).
 */
class SceneBuilder(rig: CameraRig) {
    var rig: CameraRig = rig
        set(value) {
            if (field != value) {
                field = value
                bowl = null
                flat.clear()
                overlays.clear()
            }
        }

    private var bowl: Map<CameraId, Mesh>? = null
    private val flat = HashMap<Any, Pair<FlatView, Mesh>>()
    private val overlays = LinkedHashMap<Any, Mesh>()

    fun build(width: Int, height: Int, view: MainView, orbit: Orbit, car: VehicleState, options: SceneOptions, blinkOn: Boolean = true): List<PaneScene> {
        val panes = ArrayList<PaneScene>()
        val main: Pane
        if (options.layout == ScreenLayout.FULL) {
            main = Pane(0, 0, width, height)
        } else {
            // The vendor layout gives the bird's-eye view 375 of 1024 columns.
            val birdWidth = width * 375 / 1024
            val left = options.layout == ScreenLayout.BIRD_LEFT
            val gap = 2
            val bird = Pane(if (left) 0 else width - birdWidth, 0, birdWidth, height)
            main = Pane(if (left) birdWidth + gap else 0, 0, width - birdWidth - gap, height)
            panes += PaneScene(bird, birdDraws(bird, view, car, options, blinkOn))
        }
        when (view) {
            MainView.THREE_D -> panes += PaneScene(main, orbitDraws(main, orbit, car, options, blinkOn))
            MainView.WIDTH -> {
                val half = main.width / 2
                val l = Pane(main.x, main.y, half - 1, main.height)
                val r = Pane(main.x + half + 1, main.y, main.width - half - 1, main.height)
                panes += PaneScene(l, flatDraws(l, ViewSpec(CameraId.LEFT, Lens.PINHOLE, 66.0, yawOffsetDeg = 50.0, pitchDeg = 32.0), view, car, options))
                panes += PaneScene(r, flatDraws(r, ViewSpec(CameraId.RIGHT, Lens.PINHOLE, 66.0, yawOffsetDeg = -50.0, pitchDeg = 32.0), view, car, options))
            }
            else -> panes += PaneScene(main, flatDraws(main, specFor(view, options.alternate), view, car, options))
        }
        return panes
    }

    private fun specFor(view: MainView, alternate: Boolean): ViewSpec = when (view) {
        MainView.REAR -> if (alternate) ViewSpec(CameraId.REAR, Lens.RAW) else ViewSpec(CameraId.REAR, Lens.PANORAMA, 126.0, pitchDeg = 40.0)
        MainView.LEFT -> if (alternate) ViewSpec(CameraId.LEFT, Lens.PINHOLE, 88.0, 40.0, 38.0) else ViewSpec(CameraId.LEFT, Lens.PANORAMA, 126.0, pitchDeg = 46.0)
        MainView.RIGHT -> if (alternate) ViewSpec(CameraId.RIGHT, Lens.PINHOLE, 88.0, -40.0, 38.0) else ViewSpec(CameraId.RIGHT, Lens.PANORAMA, 126.0, pitchDeg = 46.0)
        else -> if (alternate) ViewSpec(CameraId.FRONT, Lens.RAW) else ViewSpec(CameraId.FRONT, Lens.PANORAMA, 126.0, pitchDeg = 36.0)
    }

    private fun wheelAngle(car: VehicleState, o: SceneOptions) =
        (if (o.invertSteering) -car.steering else car.steering) * o.maxWheelAngleDeg

    private fun surround(transform: FloatArray): List<Draw> {
        val meshes = bowl ?: SurroundModel.build(rig).also { bowl = it }
        return meshes.map { (id, m) -> Draw(m, transform, Blend.ADD, cull = true, camera = id) }
    }

    private fun appearance(car: VehicleState, o: SceneOptions, blinkOn: Boolean) = CarAppearance(
        model = o.model,
        paint = o.paint,
        opacity = o.carOpacity,
        doors = car.doors,
        leftIndicator = blinkOn && (car.leftIndicator || car.hazard),
        rightIndicator = blinkOn && (car.rightIndicator || car.hazard),
        reversing = car.reversing,
        wheelAngleDeg = quantize(wheelAngle(car, o)),
    )

    /** Half-degree steps keep the overlay cache effective while the wheel is moving. */
    private fun quantize(angle: Double) = Math.round(angle * 2) / 2.0

    private fun carDraws(transform: FloatArray, look: CarAppearance) =
        CarMesh.parts(rig.car, look, ::cached).map { Draw(it, transform, if (look.opacity < 1f) Blend.ALPHA else Blend.NONE, depth = true) }

    private fun shadow(transform: FloatArray) = Draw(
        cached("shadow") {
            val b = ColorMeshBuilder()
            val w = rig.car.halfWidth - 0.05
            val l = rig.car.halfLength - 0.05
            b.quad(V3(-w, -l, 0.005), V3(w, -l, 0.005), V3(w, l, 0.005), V3(-w, l, 0.005), Rgba(0.05f, 0.05f, 0.06f))
            b.build()
        },
        transform, Blend.NONE,
    )

    private fun groundOverlays(view: MainView, car: VehicleState, o: SceneOptions): List<Mesh> {
        val out = ArrayList<Mesh>()
        if (o.showTrajectory) {
            val angle = quantize(wheelAngle(car, o))
            if (view == MainView.WIDTH) out += cached("limits") { Guides.sideLimits(rig.car) }
            else {
                val backwards = view == MainView.REAR || car.reversing
                out += cached(Pair(angle, backwards)) { Guides.trajectory(rig.car, angle, backwards) }
            }
        }
        if (o.showRadar && car.nearestObstacle != null) {
            out += cached(car.radar) { Guides.radar(rig.car, car.radar.toFloatArray()) }
        }
        return out
    }

    private fun birdDraws(pane: Pane, view: MainView, car: VehicleState, o: SceneOptions, blinkOn: Boolean): List<Draw> {
        val halfH = maxOf(rig.car.halfLength + 2.3, (rig.car.halfWidth + 1.9) / pane.aspect)
        val m = Mat4.multiply(
            Mat4.ortho(halfH * pane.aspect, halfH, 1.0, 40.0),
            Mat4.lookAt(V3(0.0, 0.0, 20.0), V3(0.0, 0.0, 0.0), V3(0.0, 1.0, 0.0)),
        )
        return surround(m) + shadow(m) + groundOverlays(view, car, o).map { Draw(it, m, Blend.ALPHA) } + carDraws(m, appearance(car, o, blinkOn))
    }

    private fun orbitDraws(pane: Pane, orbit: Orbit, car: VehicleState, o: SceneOptions, blinkOn: Boolean): List<Draw> {
        val az = Math.toRadians(orbit.azimuthDeg)
        val el = Math.toRadians(orbit.elevationDeg)
        val target = V3(0.0, 0.0, 0.4)
        val eye = target + V3(sin(az) * cos(el), cos(az) * cos(el), sin(el)) * orbit.distance
        val m = Mat4.multiply(
            Mat4.perspective(if (pane.aspect > 1) 52.0 else 70.0, pane.aspect, 0.5, orbit.distance + SurroundModel.radius(rig.car) + 5),
            Mat4.lookAt(eye, target, V3(0.0, 0.0, 1.0)),
        )
        return surround(m) + shadow(m) + groundOverlays(MainView.THREE_D, car, o).map { Draw(it, m, Blend.ALPHA) } + carDraws(m, appearance(car, o, blinkOn))
    }

    private fun flatDraws(pane: Pane, spec: ViewSpec, view: MainView, car: VehicleState, o: SceneOptions): List<Draw> {
        val mirrored = spec.camera == CameraId.REAR && o.mirrorRear
        val (fv, mesh) = flat.getOrPut(listOf(spec, pane.width, pane.height, mirrored)) {
            FlatView(spec, rig, pane.aspect, mirrored).let { it to it.mesh() }
        }
        val draws = ArrayList<Draw>()
        draws += Draw(mesh, Mat4.IDENTITY, Blend.ADD, camera = spec.camera)
        // The path only makes sense in the direction of travel or along the sides in the width view.
        val wanted = view == MainView.FRONT || view == MainView.REAR || view == MainView.WIDTH
        if (o.showTrajectory && wanted) {
            for (g in groundOverlays(view, car, o.copy(showRadar = false))) {
                val key = Triple(System.identityHashCode(g), spec, pane)
                draws += Draw(cached(key) { g.mapPositions(fv::project) }, Mat4.IDENTITY, Blend.ALPHA)
            }
        }
        return draws
    }

    private fun cached(key: Any, make: () -> Mesh): Mesh {
        overlays.remove(key)?.let { overlays[key] = it; return it }
        val m = make()
        overlays[key] = m
        while (overlays.size > 48) overlays.remove(overlays.keys.first())
        return m
    }
}

object Shaders {
    const val TEXTURED_VERTEX = """
attribute vec3 aPosition;
attribute vec2 aUv;
attribute float aWeight;
uniform mat4 uTransform;
varying vec2 vUv;
varying float vWeight;
void main() {
    gl_Position = uTransform * vec4(aPosition, 1.0);
    vUv = aUv;
    vWeight = aWeight;
}
"""

    /**
     * uQuadrant: origin (xy) and size (zw) of the camera inside the combined picture; a negative
     * width mirrors. uTexMatrix: SurfaceTexture transform.
     */
    private const val TEXTURED_FRAGMENT_BODY = """
precision mediump float;
varying highp vec2 vUv;
varying float vWeight;
uniform SAMPLER uTexture;
uniform highp vec4 uQuadrant;
uniform highp mat4 uTexMatrix;
void main() {
    highp vec2 uv = clamp(vUv, 0.002, 0.998) * uQuadrant.zw + uQuadrant.xy;
    highp vec2 st = (uTexMatrix * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
    gl_FragColor = vec4(texture2D(uTexture, st).rgb * vWeight, 1.0);
}
"""

    const val COLORED_VERTEX = """
attribute vec3 aPosition;
attribute vec4 aColor;
uniform mat4 uTransform;
varying vec4 vColor;
void main() {
    gl_Position = uTransform * vec4(aPosition, 1.0);
    vColor = aColor;
}
"""
    const val COLORED_FRAGMENT = """
precision mediump float;
varying vec4 vColor;
void main() { gl_FragColor = vColor; }
"""

    /** For camera frames arriving through a SurfaceTexture. */
    val TEXTURED_FRAGMENT_EXTERNAL =
        "#extension GL_OES_EGL_image_external : require\n" + TEXTURED_FRAGMENT_BODY.replace("SAMPLER", "samplerExternalOES")

    val TEXTURED_FRAGMENT_2D = TEXTURED_FRAGMENT_BODY.replace("SAMPLER", "sampler2D")
}
