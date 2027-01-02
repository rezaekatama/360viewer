package com.viewer360.core

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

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
    val plate: NumberPlate = NumberPlate(),
    /** With a turn signal on, look back along that side like a door mirror. */
    val blindSpotView: Boolean = true,
)

/** Direction and distance of the virtual camera in the 3D view. */
data class Orbit(val azimuthDeg: Double = 180.0, val elevationDeg: Double = 38.0, val distance: Double = 8.6) {
    fun dragged(dxDeg: Double, dyDeg: Double) =
        copy(azimuthDeg = (azimuthDeg + dxDeg).mod(360.0), elevationDeg = (elevationDeg + dyDeg).coerceIn(12.0, 88.0))

    /** The near side of the car follows a finger that moved by these shares of the picture's height, right and down. */
    fun followed(right: Double, down: Double) = dragged(right * 180, down * 90)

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
    /** For lit meshes: position of the eye, or with a last component of 0 the direction towards it. */
    val eye: FloatArray? = null,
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
                faded.clear()
                flat.clear()
                overlays.clear()
            }
        }

    private var bowl: Map<CameraId, Mesh>? = null
    private val faded = LinkedHashMap<PhotoView, Map<CameraId, Mesh>>()
    private val flat = HashMap<Any, Pair<FlatView, Mesh>>()
    private val overlays = LinkedHashMap<Any, Mesh>()

    fun build(width: Int, height: Int, view: MainView, orbit: Orbit, car: VehicleState, options: SceneOptions, blinkOn: Boolean = true, alert: BlindSpotAlert = BlindSpotAlert.NONE): List<PaneScene> {
        val panes = ArrayList<PaneScene>()
        val main = mainPane(width, height, options.layout)
        if (options.layout != ScreenLayout.FULL) {
            val bird = birdPane(width, height, options.layout)
            panes += PaneScene(bird, birdDraws(bird, view, car, options, blinkOn, alert))
        }
        when (view) {
            MainView.THREE_D -> panes += PaneScene(main, orbitDraws(main, orbit, car, options, blinkOn, alert))
            MainView.WIDTH -> {
                val half = main.width / 2
                val l = Pane(main.x, main.y, half - 1, main.height)
                val r = Pane(main.x + half + 1, main.y, main.width - half - 1, main.height)
                panes += PaneScene(l, flatDraws(l, ViewSpec(CameraId.LEFT, Lens.PINHOLE, 66.0, yawOffsetDeg = 50.0, pitchDeg = 32.0), view, car, options))
                panes += PaneScene(r, flatDraws(r, ViewSpec(CameraId.RIGHT, Lens.PINHOLE, 66.0, yawOffsetDeg = -50.0, pitchDeg = 32.0), view, car, options))
            }
            else -> {
                val side = car.signalledSide?.takeIf { options.blindSpotView && !options.alternate && view == (if (it == CameraId.LEFT) MainView.LEFT else MainView.RIGHT) }
                panes += PaneScene(
                    main,
                    if (side != null) blindSpotDraws(main, side, options, alert)
                    else flatDraws(main, specFor(view, options.alternate), view, car, options),
                )
            }
        }
        return panes
    }

    /** What is around the car, for [view]. Transparent where nothing is, with the colours multiplied by the opacity. */
    fun around(width: Int, height: Int, view: PhotoView): PaneScene {
        val m = view.transform(rig.car)
        return PaneScene(Pane(0, 0, width, height), surround(m, fadedMeshes(view)) + shadow(m))
    }

    /** Computing them takes a moment, and reverse gear must not wait for that: both directions of a [ParkingView] are kept. */
    private fun fadedMeshes(view: PhotoView) = faded.getOrPut(view) {
        while (faded.size > 2) faded.remove(faded.keys.first())
        surroundMeshes().mapValues { view.faded(it.value, rig.car) }
    }

    /** The car and what is close around it, for [view]; transparent like [around]. In reverse gear with the way back and the rear camera. */
    fun parking(width: Int, height: Int, view: ParkingView, car: VehicleState, options: SceneOptions, blinkOn: Boolean = true): List<PaneScene> {
        val seen = if (car.reversing) view.back else view.ahead
        val m = seen.transform(rig.car)
        val eye = Mat4.eye(m) ?: return emptyList()
        val o = options.copy(
            model = CarModel.AYLA, paint = view.paint, plate = view.plate, carOpacity = 1f, alternate = false,
            showTrajectory = options.showTrajectory && car.reversing,
        )
        val main = Pane(0, 0, width, height)
        val direction = if (car.reversing) MainView.REAR else MainView.THREE_D
        val draws = scenery(m, floatArrayOf(eye.x.toFloat(), eye.y.toFloat(), eye.z.toFloat(), 1f), direction, car, o, blinkOn, BlindSpotAlert.NONE, fadedMeshes(seen))
        val labels = if (!o.showTrajectory) emptyList() else {
            val angle = quantize(wheelAngle(car, o))
            val mesh = cached(listOf("distances", angle, seen, main)) {
                Guides.distances(rig.car, angle, true, LETTER * 0.8 / main.aspect, LETTER * 0.8, 1.0) { p -> Mat4.project(m, p).takeIf { abs(it.x) < 1 && abs(it.y) < 1 }?.copy(z = 0.0) }
            }
            listOf(Draw(mesh, Mat4.IDENTITY, Blend.ALPHA))
        }
        val inset = view.inset?.takeIf { car.reversing }?.let { PaneScene(it, flatDraws(it, ParkingView.REAR_CAMERA, MainView.REAR, car, o, INSET_LETTER)) }
        return listOfNotNull(PaneScene(main, draws + labels), inset)
    }

    /**
     * The view that belongs to the area around the car at a point of the bird's-eye view, measured from the top left of
     * the whole picture. Null on the car itself and elsewhere.
     */
    fun viewAt(x: Double, y: Double, width: Int, height: Int, layout: ScreenLayout): MainView? {
        if (layout == ScreenLayout.FULL) return null
        val pane = birdPane(width, height, layout)
        if (x < pane.x || x >= pane.x + pane.width || y < 0 || y >= height) return null
        val metres = 2 * birdHalfHeight(rig.car, pane) / pane.height
        val right = (x - pane.x - pane.width / 2.0) * metres
        val ahead = (pane.height / 2.0 - y) * metres
        val beside = abs(right) - rig.car.halfWidth
        val beyond = abs(ahead) - rig.car.halfLength
        return when {
            beside <= 0 && beyond <= 0 -> null
            beyond > beside -> if (ahead > 0) MainView.FRONT else MainView.REAR
            else -> if (right > 0) MainView.RIGHT else MainView.LEFT
        }
    }

    /** What the bird's-eye view leaves for the chosen view. */
    fun mainPane(width: Int, height: Int, layout: ScreenLayout): Pane {
        if (layout == ScreenLayout.FULL) return Pane(0, 0, width, height)
        val bird = birdPane(width, height, layout)
        val gap = 2
        return Pane(if (bird.x == 0) bird.width + gap else 0, 0, width - bird.width - gap, height)
    }

    /** The vendor layout gives the bird's-eye view 375 of 1024 columns. */
    private fun birdPane(width: Int, height: Int, layout: ScreenLayout): Pane {
        val w = width * 375 / 1024
        return Pane(if (layout == ScreenLayout.BIRD_LEFT) 0 else width - w, 0, w, height)
    }

    /** In metres on the road. */
    private fun birdHalfHeight(car: CarDimensions, pane: Pane) = maxOf(car.halfLength + 2.3, (car.halfWidth + 1.9) / pane.aspect)

    private fun specFor(view: MainView, alternate: Boolean): ViewSpec = when (view) {
        MainView.REAR -> if (alternate) ViewSpec(CameraId.REAR, Lens.RAW) else ViewSpec(CameraId.REAR, Lens.PANORAMA, 126.0, pitchDeg = 40.0)
        MainView.LEFT -> if (alternate) ViewSpec(CameraId.LEFT, Lens.PINHOLE, 88.0, 40.0, 38.0) else ViewSpec(CameraId.LEFT, Lens.PANORAMA, 126.0, pitchDeg = 46.0)
        MainView.RIGHT -> if (alternate) ViewSpec(CameraId.RIGHT, Lens.PINHOLE, 88.0, -40.0, 38.0) else ViewSpec(CameraId.RIGHT, Lens.PANORAMA, 126.0, pitchDeg = 46.0)
        else -> if (alternate) ViewSpec(CameraId.FRONT, Lens.RAW) else ViewSpec(CameraId.FRONT, Lens.PANORAMA, 126.0, pitchDeg = 36.0)
    }

    private fun blindSpotDraws(pane: Pane, side: CameraId, o: SceneOptions, alert: BlindSpotAlert): List<Draw> {
        val spec = ViewSpec(side, Lens.PINHOLE, 84.0, if (side == CameraId.LEFT) -48.0 else 48.0, 27.0)
        val (fv, mesh) = flatView(spec, pane, o.mirrorRear)
        fun onGround(key: Any, make: () -> Mesh) = Draw(cached(listOf(key, side, pane, o.mirrorRear)) { make().mapPositions(fv::project) }, Mat4.IDENTITY, Blend.ALPHA)
        return buildList {
            add(Draw(mesh, Mat4.IDENTITY, Blend.ADD, camera = side))
            if (alert != BlindSpotAlert.NONE) add(onGround(alert) { Guides.blindSpotAlert(rig.car, side, alert) })
            add(onGround("lane") { Guides.blindSpot(rig.car, side) })
        }
    }

    private fun flatView(spec: ViewSpec, pane: Pane, mirrored: Boolean) = flat.getOrPut(listOf(spec, pane.width, pane.height, mirrored)) {
        FlatView(spec, rig, pane.aspect, mirrored).let { it to it.mesh() }
    }

    private fun wheelAngle(car: VehicleState, o: SceneOptions) =
        (if (o.invertSteering) -car.steering else car.steering) * o.maxWheelAngleDeg

    private fun surroundMeshes() = bowl ?: SurroundModel.build(rig).also { bowl = it }

    private fun surround(transform: FloatArray, meshes: Map<CameraId, Mesh> = surroundMeshes()) =
        meshes.map { (id, m) -> Draw(m, transform, Blend.ADD, cull = true, camera = id) }

    private fun appearance(car: VehicleState, o: SceneOptions, blinkOn: Boolean) = CarAppearance(
        model = o.model,
        paint = o.paint,
        opacity = o.carOpacity,
        doors = car.doors,
        leftIndicator = blinkOn && (car.leftIndicator || car.hazard),
        rightIndicator = blinkOn && (car.rightIndicator || car.hazard),
        reversing = car.reversing,
        wheelAngleDeg = quantize(wheelAngle(car, o)),
        plate = o.plate,
    )

    /** Half-degree steps keep the overlay cache effective while the wheel is moving. */
    private fun quantize(angle: Double) = Math.round(angle * 2) / 2.0

    private fun carDraws(transform: FloatArray, look: CarAppearance, eye: FloatArray) = CarMesh.parts(rig.car, look, ::cached).map {
        Draw(it, transform, if (look.opacity < 1f) Blend.ALPHA else Blend.NONE, depth = true, eye = eye.takeIf { _ -> it.format == VertexFormat.LIT })
    }

    /** From the ground up: shade, light of the lamps, guide lines, car, and the halos of the lamps. */
    private fun scenery(
        m: FloatArray, eye: FloatArray, view: MainView, car: VehicleState, o: SceneOptions, blinkOn: Boolean, alert: BlindSpotAlert,
        meshes: Map<CameraId, Mesh> = surroundMeshes(),
    ): List<Draw> {
        val look = appearance(car, o, blinkOn)
        val lit = look.leftIndicator || look.rightIndicator || look.reversing
        return buildList {
            addAll(surround(m, meshes))
            add(shadow(m))
            if (lit) add(Draw(cached(listOf("shine", look.leftIndicator, look.rightIndicator, look.reversing)) { LampGlow.road(rig.car, look) }, m, Blend.ADD))
            val side = car.signalledSide
            if (side != null && alert != BlindSpotAlert.NONE) add(Draw(cached(listOf(alert, side)) { Guides.blindSpotAlert(rig.car, side, alert) }, m, Blend.ALPHA))
            for (g in groundOverlays(view, car, o)) add(Draw(g, m, Blend.ALPHA))
            addAll(carDraws(m, look, eye))
            if (lit) addAll(LampGlow.halos(rig.car, look, m, eye, ::cached))
        }
    }

    private fun shadow(transform: FloatArray) = Draw(
        cached("shadow") {
            // Solid where no camera sees the road, then fading out like the shade under a car on a cloudy day.
            val b = ColorMeshBuilder()
            val rings = listOf(-0.06 to 1.0, 0.03 to 0.80, 0.10 to 0.52, 0.18 to 0.27, 0.28 to 0.10, 0.42 to 0.0)
            val steps = 12
            val ids = rings.map { (out, dark) ->
                val r = 0.30 + out
                List(4 * (steps + 1)) { i ->
                    val corner = i / (steps + 1)
                    val a = Math.PI / 2 * (corner + (i % (steps + 1)).toDouble() / steps)
                    val x = (rig.car.halfWidth - 0.30) * (if (corner == 0 || corner == 3) 1 else -1)
                    val y = (rig.car.halfLength - 0.30) * (if (corner < 2) 1 else -1)
                    b.vertex(V3(x + r * cos(a), y + r * sin(a), 0.005), Rgba(0.03f, 0.03f, 0.035f, dark.toFloat()))
                }
            }
            val n = ids[0].size
            val middle = b.vertex(V3(0.0, 0.0, 0.005), Rgba(0.03f, 0.03f, 0.035f))
            for (i in 0 until n) {
                val j = (i + 1) % n
                b.face(middle, ids[0][i], ids[0][j])
                for (k in 0 until rings.size - 1) {
                    b.face(ids[k][i], ids[k + 1][i], ids[k + 1][j])
                    b.face(ids[k][i], ids[k + 1][j], ids[k][j])
                }
            }
            b.build()
        },
        transform, Blend.ALPHA,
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

    private fun birdDraws(pane: Pane, view: MainView, car: VehicleState, o: SceneOptions, blinkOn: Boolean, alert: BlindSpotAlert): List<Draw> {
        val halfH = birdHalfHeight(rig.car, pane)
        val m = Mat4.multiply(
            Mat4.ortho(halfH * pane.aspect, halfH, 1.0, 40.0),
            Mat4.lookAt(V3(0.0, 0.0, 20.0), V3(0.0, 0.0, 0.0), V3(0.0, 1.0, 0.0)),
        )
        val scene = scenery(m, floatArrayOf(0f, 0f, 1f, 0f), view, car, o, blinkOn, alert)
        if (!o.showTrajectory || view == MainView.WIDTH) return scene
        val angle = quantize(wheelAngle(car, o))
        val backwards = view == MainView.REAR || car.reversing
        val letter = halfH * LETTER
        return scene + Draw(
            cached(listOf("distances", angle, backwards, pane)) { Guides.distances(rig.car, angle, backwards, letter, letter, halfH * pane.aspect) { it } },
            m, Blend.ALPHA,
        )
    }

    private fun orbitDraws(pane: Pane, orbit: Orbit, car: VehicleState, o: SceneOptions, blinkOn: Boolean, alert: BlindSpotAlert): List<Draw> {
        val az = Math.toRadians(orbit.azimuthDeg)
        val el = Math.toRadians(orbit.elevationDeg)
        val target = V3(0.0, 0.0, 0.4)
        // From further away with a longer lens, as a short one stretches whatever end of the car is nearer. Never from
        // behind the wall of the bowl.
        val distance = maxOf(orbit.distance, minOf(orbit.distance * 1.4, 12.8))
        val lens = distance / orbit.distance
        val eye = target + V3(sin(az) * cos(el), cos(az) * cos(el), sin(el)) * distance
        val m = Mat4.multiply(
            Mat4.perspective(2 * Math.toDegrees(atan(tan(Math.toRadians(if (pane.aspect > 1) 26.0 else 35.0)) / lens)), pane.aspect, 1.5, distance + SurroundModel.radius(rig.car) + 5),
            Mat4.lookAt(eye, target, V3(0.0, 0.0, 1.0)),
        )
        return scenery(m, floatArrayOf(eye.x.toFloat(), eye.y.toFloat(), eye.z.toFloat(), 1f), MainView.THREE_D, car, o, blinkOn, alert)
    }

    private fun flatDraws(pane: Pane, spec: ViewSpec, view: MainView, car: VehicleState, o: SceneOptions, letter: Double = LETTER): List<Draw> {
        val mirrored = spec.camera == CameraId.REAR && o.mirrorRear
        val (fv, mesh) = flatView(spec, pane, mirrored)
        val draws = ArrayList<Draw>()
        draws += Draw(mesh, Mat4.IDENTITY, Blend.ADD, camera = spec.camera)
        // The path only makes sense in the direction of travel or along the sides in the width view.
        val wanted = view == MainView.FRONT || view == MainView.REAR || view == MainView.WIDTH
        if (o.showTrajectory && wanted) {
            for (g in groundOverlays(view, car, o.copy(showRadar = false))) {
                val key = listOf(System.identityHashCode(g), spec, pane, mirrored)
                draws += Draw(cached(key) { g.mapPositions(fv::project) }, Mat4.IDENTITY, Blend.ALPHA)
            }
            if (view != MainView.WIDTH) {
                val angle = quantize(wheelAngle(car, o))
                val backwards = view == MainView.REAR || car.reversing
                val labels = cached(listOf("distances", angle, backwards, spec, pane, mirrored)) {
                    Guides.distances(rig.car, angle, backwards, letter / pane.aspect, letter, 1.0) { p -> fv.project(p)?.takeIf { abs(it.x) < 1 && abs(it.y) < 1 } }
                }
                draws += Draw(labels, Mat4.IDENTITY, Blend.ALPHA)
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

    private companion object {
        /** Height of writing on the picture, as a share of half the picture. */
        const val LETTER = 0.065

        /** In the small picture of the rear camera in a [ParkingView]. */
        const val INSET_LETTER = 0.10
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
    gl_FragColor = vec4(texture2D(uTexture, st).rgb * vWeight, vWeight);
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

    const val LIT_VERTEX = """
attribute vec3 aPosition;
attribute vec3 aNormal;
attribute vec4 aColor;
attribute vec3 aSurface;
uniform mat4 uTransform;
uniform vec4 uEye;
varying vec3 vNormal;
varying vec3 vView;
varying vec4 vColor;
varying vec3 vSurface;
void main() {
    gl_Position = uTransform * vec4(aPosition, 1.0);
    vNormal = aNormal;
    vView = uEye.xyz - aPosition * uEye.w;
    vColor = aColor;
    vSurface = aSurface;
}
"""

    private const val LIT_BODY = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec3 vNormal;
varying vec3 vView;
varying vec4 vColor;
varying vec3 vSurface;
const vec3 SUN = vec3(0.32, 0.36, 0.876);

vec3 surroundings(vec3 r) {
    float up = r.z;
    vec3 sky = mix(HORIZON, ZENITH, smoothstep(0.0, 0.75, up));
    vec3 road = mix(ROAD, UNDER, smoothstep(0.0, -0.7, up));
    vec3 c = mix(road, sky, smoothstep(-0.05, 0.06, up));
    vec2 p = r.xy / max(up, 0.05);
    float rows = smoothstep(0.15, 0.55, abs(p.x)) * (1.0 - smoothstep(0.65, 1.20, abs(p.x)));
    rows *= 1.0 - smoothstep(1.2, 3.2, abs(p.y));
    return c + LIGHTS * rows * smoothstep(0.1, 0.35, up);
}

void main() {
    vec3 n = normalize(vNormal);
    vec3 v = normalize(vView);
    float facing = max(dot(n, v), 0.0);
    float open = vSurface.z;
    // Sky light from above, a little from the road, and the sun.
    float light = (0.52 + 0.22 * n.z + 0.06 * n.z * n.z) * open + 0.36 * max(dot(n, SUN), 0.0) * smoothstep(0.35, 0.85, open) + 0.10;
    vec3 c = vColor.rgb * light;
    // Metal flakes: brighter where they face the viewer or mirror the sun, darker towards the edges.
    float flakes = pow(max(dot(n, normalize(v + SUN)), 0.0), 9.0);
    c *= 0.84 + 0.18 * facing + 0.20 * flakes * smoothstep(0.02, 0.05, vSurface.x);
    // Triangles just behind the outline must not flash up.
    float edge = pow(1.0 - facing, 5.0) * smoothstep(-0.04, 0.12, dot(n, v));
    float mirror = vSurface.x + (1.0 - vSurface.x) * edge * min(1.0, vSurface.x * 14.0);
    vec3 r = reflect(-v, n);
    c = c * (1.0 - mirror) + surroundings(r) * mirror * mix(0.25, 1.0, open);
    c += vec3(1.0, 0.97, 0.9) * pow(max(dot(r, SUN), 0.0), 180.0) * min(1.0, vSurface.x * 9.0) * open;
    gl_FragColor = vec4(mix(c, vColor.rgb, vSurface.y), vColor.a);
}
"""

    /**
     * Car paint, glass and chrome: a base colour under a clear coat that mirrors an imagined parking lot, dark below,
     * bright at the horizon, with two long rows of lights overhead.
     */
    const val LIT_FRAGMENT = """
#define HORIZON vec3(0.93, 0.95, 0.98)
#define ZENITH vec3(0.36, 0.47, 0.62)
#define ROAD vec3(0.20, 0.195, 0.19)
#define UNDER vec3(0.09)
#define LIGHTS vec3(2.1, 2.06, 2.0)
""" + LIT_BODY

    /** The same in a dark studio, for a [ParkingView]: daylight on the car would not fit the black around it. */
    const val LIT_FRAGMENT_STUDIO = """
#define HORIZON vec3(0.30, 0.31, 0.33)
#define ZENITH vec3(0.10, 0.105, 0.115)
#define ROAD vec3(0.13)
#define UNDER vec3(0.05)
#define LIGHTS vec3(0.95, 0.95, 1.0)
""" + LIT_BODY

    /** For camera frames arriving through a SurfaceTexture. */
    val TEXTURED_FRAGMENT_EXTERNAL =
        "#extension GL_OES_EGL_image_external : require\n" + TEXTURED_FRAGMENT_BODY.replace("SAMPLER", "samplerExternalOES")

    val TEXTURED_FRAGMENT_2D = TEXTURED_FRAGMENT_BODY.replace("SAMPLER", "sampler2D")
}
