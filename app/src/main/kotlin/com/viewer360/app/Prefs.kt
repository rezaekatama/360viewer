package com.viewer360.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.viewer360.core.CalibrationData
import com.viewer360.core.CameraId
import com.viewer360.core.CarDimensions
import com.viewer360.core.CarMesh
import com.viewer360.core.CarModel
import com.viewer360.core.GridLayout
import com.viewer360.core.MainView
import com.viewer360.core.NumberPlate
import com.viewer360.core.Rgba
import com.viewer360.core.SceneOptions
import com.viewer360.core.ScreenLayout
import com.viewer360.core.TriggerSettings
import com.viewer360.core.VendorSettings
import com.viewer360.core.VendorView

enum class GpioMode { AS_CONFIGURED, ALWAYS, NEVER }

/** Typed access to the stored settings. Lists and numbers are kept as strings, the way the preference widgets write them. */
class Prefs(context: Context) {
    val raw: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    val demo get() = raw.getBoolean(DEMO, false)

    /** The vendor app opens camera "12", which delivers all four pictures as one 2x2 frame. */
    val cameraId get() = raw.getString(CAMERA_ID, null)?.trim().takeUnless { it.isNullOrEmpty() } ?: DEFAULT_CAMERA_ID

    val pictureSize: Pair<Int, Int>
        get() = (raw.getString(RESOLUTION, null) ?: RESOLUTIONS[0]).split("x").let { it[0].toInt() to it[1].toInt() }

    val gridChoice
        get() = GridLayout(
            quadrants = CameraId.entries.map { number(quadrantKey(it), it.ordinal) },
            mirrored = raw.getStringSet(MIRRORED, emptySet())!!.mapNotNull { n -> CameraId.entries.find { it.name == n } }.toSet(),
        )

    val grid get() = gridChoice.let { if (it.valid) it else it.copy(quadrants = GridLayout().quadrants) }

    /** Keep the camera open in the background. */
    val cameraStandby get() = raw.getBoolean(CAMERA_STANDBY, true)

    /** Found out by [CameraHub]: this camera is only quick while it is taking pictures. */
    var cameraFlow
        get() = raw.getBoolean(CAMERA_FLOW, false)
        set(value) = raw.edit().putBoolean(CAMERA_FLOW, value).apply()

    val autoService get() = raw.getBoolean(SERVICE, true)
    val gpioMode get() = GpioMode.entries.getOrElse(number(GPIO, 0)) { GpioMode.AS_CONFIGURED }

    var layout: ScreenLayout
        get() = ScreenLayout.entries.getOrElse(number(LAYOUT, 0)) { ScreenLayout.BIRD_LEFT }
        set(value) = raw.edit().putString(LAYOUT, value.ordinal.toString()).apply()

    fun sceneOptions(alternate: Boolean) = SceneOptions(
        layout = layout,
        showTrajectory = raw.getBoolean(TRAJECTORY, true),
        showRadar = raw.getBoolean(RADAR, true),
        alternate = alternate,
        mirrorRear = raw.getBoolean(MIRROR_REAR, true),
        invertSteering = raw.getBoolean(INVERT_STEERING, false),
        maxWheelAngleDeg = number(WHEEL_ANGLE, 35).coerceIn(5, 60).toDouble(),
        model = carModel,
        paint = PAINTS.getOrElse(number(PAINT, DEFAULT_PAINT)) { PAINTS[DEFAULT_PAINT] },
        carOpacity = if (raw.getBoolean(TRANSPARENT, false)) 0.45f else 1f,
        plate = NumberPlate(
            NumberPlate.cleanText(raw.getString(PLATE, null).orEmpty()),
            NumberPlate.cleanExpiry(raw.getString(PLATE_EXPIRY, null).orEmpty()).orEmpty(),
            number(PLATE_COLOUR, 0) == 1,
        ),
        blindSpotView = blindSpotView,
    )

    val blindSpotDetection get() = raw.getBoolean(BLIND_DETECTION, false)
    val blindSpotSound get() = raw.getBoolean(BLIND_SOUND, true)

    /** Has the car model ready before it is needed. */
    fun prepareCar() = sceneOptions(false).let { CarMesh.prepare(calibration.car, it.model, it.paint, it.carOpacity) }

    fun triggers() = TriggerSettings(
        onTurn = raw.getBoolean(ON_TURN, true),
        onHazard = raw.getBoolean(ON_HAZARD, true),
        onDoor = raw.getBoolean(ON_DOOR, true),
        radarCm = number(RADAR_CM, 0),
        turnMaxSpeed = number(TURN_SPEED, 0),
        closeAboveSpeed = number(CLOSE_SPEED, 0),
        reverseHoldMs = number(REVERSE_HOLD, 2) * 1000L,
        turnHoldMs = number(TURN_HOLD, 2) * 1000L,
    )

    var calibration: CalibrationData
        get() = load(CALIBRATION) ?: CalibrationData()
        set(value) = raw.edit().putString(CALIBRATION, value.toJson()).remove(DRAFT).apply()

    /** Unsaved marks, kept so that leaving the calibration screen does not lose them. */
    var calibrationDraft: CalibrationData?
        get() = load(DRAFT)
        set(value) = raw.edit().putString(DRAFT, value?.toJson()).apply()

    /**
     * Calibrations from before the app knew the size of the Ayla carry that of another car, which stretches the
     * model and misplaces the cameras. Done once, so that measurements entered later are respected.
     */
    fun adoptAylaSize() {
        if (raw.getBoolean(AYLA_SIZED, false) || !drawsAyla) return
        val stored = load(CALIBRATION)
        val draft = load(DRAFT)
        stored?.let { calibration = sizedForModel(it) }
        draft?.let { calibrationDraft = sizedForModel(it) }
        raw.edit().putBoolean(AYLA_SIZED, true).apply()
    }

    /** With the Ayla as the car on screen, its real measurements count, whatever [data] came with. */
    fun sizedForModel(data: CalibrationData) = if (drawsAyla) data.fittedTo(data.car.withBodyOf(CarDimensions.AYLA)) else data

    val drawsAyla get() = carModel == CarModel.AYLA

    private val carModel get() = MODELS.getOrElse(number(MODEL, 0)) { MODELS[0] }

    /** Whether the user has been asked about taking over the original app's calibration. */
    var importOffered: Boolean
        get() = raw.getBoolean(IMPORT_OFFERED, false)
        set(value) = raw.edit().putBoolean(IMPORT_OFFERED, value).apply()

    /** The number of this start of the head unit, then the times since then at which the original app was turned off again. */
    var replacedAt: List<Long>
        get() = raw.getString(REPLACED_AT, null).orEmpty().split(' ').mapNotNull { it.toLongOrNull() }
        set(value) = raw.edit().putString(REPLACED_AT, value.joinToString(" ")).commit().let { }

    /** The view the driver chose last. */
    var lastView: MainView
        get() = MainView.entries.find { it.name == raw.getString(LAST_VIEW, null) } ?: MainView.FRONT
        set(value) = raw.edit().putString(LAST_VIEW, value.name).apply()

    /** The views whose second flavour is in use, see [DisplayController]. */
    var alternates: Set<String>
        get() = raw.getStringSet(ALTERNATES, emptySet())!!.toSet()
        set(value) = raw.edit().putStringSet(ALTERNATES, value).apply()

    /** Show the next turn of a navigation app. */
    val navigationCard get() = raw.getBoolean(NAVIGATION_CARD, true)

    /** AirCarLauncher may show the surroundings behind its car. */
    val backdrop get() = raw.getBoolean(BACKDROP, false)

    val blindSpotView get() = raw.getBoolean(BLIND_VIEW, true)

    /** Whether this app is to take the original one's place; null if never decided. */
    var replacing: Boolean?
        get() = if (raw.contains(REPLACING)) raw.getBoolean(REPLACING, false) else null
        // At once: the process may end along with the change.
        set(value) = raw.edit().putBoolean(REPLACING, value == true).commit().let { }

    /** Whether the user has been asked about turning the original app off. */
    var replacingOffered: Boolean
        get() = raw.getBoolean(REPLACING_OFFERED, false)
        set(value) = raw.edit().putBoolean(REPLACING_OFFERED, value).apply()

    /** Takes over the settings the original app has in common with this one. */
    fun adopt(view: VendorView) = raw.edit()
        .putString(WHEEL_ANGLE, view.maxWheelAngle.coerceIn(11, 35).toString())
        .putBoolean(RADAR, view.showRadar).apply()

    fun adopt(settings: VendorSettings) = settings.triggers.let { t ->
        raw.edit().putBoolean(ON_TURN, t.onTurn).putBoolean(ON_HAZARD, t.onHazard).putBoolean(ON_DOOR, t.onDoor)
            .putString(RADAR_CM, t.radarCm.toString()).putString(TURN_SPEED, t.turnMaxSpeed.toString())
            .putString(CLOSE_SPEED, t.closeAboveSpeed.toString())
            .putString(REVERSE_HOLD, (t.reverseHoldMs / 1000).toString()).putString(TURN_HOLD, (t.turnHoldMs / 1000).toString())
            .putBoolean(INVERT_STEERING, settings.invertSteering).apply()
    }

    /** The reverse of [adopt] for the view settings. */
    fun describe(view: VendorView) {
        view.maxWheelAngle = number(WHEEL_ANGLE, 35)
        view.showRadar = raw.getBoolean(RADAR, true)
    }

    private fun load(key: String): CalibrationData? {
        val text = raw.getString(key, null) ?: return null
        return try {
            CalibrationData.fromJson(text)
        } catch (e: Exception) {
            Log.e(TAG, "Stored calibration is unreadable, ignoring it", e)
            null
        }
    }

    private fun number(key: String, default: Int) = raw.getString(key, null)?.trim()?.toIntOrNull() ?: default

    companion object {
        const val FILE = "settings"
        const val DEFAULT_CAMERA_ID = "12"
        val RESOLUTIONS = arrayOf("2560x1440", "3840x2160", "1920x1080", "1280x720")

        const val DEMO = "demo"
        const val CAMERA_ID = "camera_id"
        const val CAMERA_STANDBY = "camera_standby"
        const val CAMERA_FLOW = "camera_flow"
        const val RESOLUTION = "resolution"
        const val MIRRORED = "mirrored"
        const val SERVICE = "service"
        const val GPIO = "gpio"
        const val LAYOUT = "layout"
        const val TRAJECTORY = "trajectory"
        const val RADAR = "radar"
        const val MIRROR_REAR = "mirror_rear"
        const val INVERT_STEERING = "invert_steering"
        const val WHEEL_ANGLE = "wheel_angle"
        const val MODEL = "car_model"

        /** Not "paint": opening the settings had stored the default of that one, so a new default would not show. */
        const val PAINT = "car_paint"
        const val TRANSPARENT = "transparent"
        const val PLATE = "plate"
        const val PLATE_EXPIRY = "plate_expiry"
        const val PLATE_COLOUR = "plate_colour"
        const val BLIND_VIEW = "blind_view"
        const val BACKDROP = "backdrop"
        const val NAVIGATION_CARD = "navigation_card"
        const val BLIND_DETECTION = "blind_detection"
        const val BLIND_SOUND = "blind_sound"
        const val ON_TURN = "on_turn"
        const val ON_HAZARD = "on_hazard"
        const val ON_DOOR = "on_door"
        const val RADAR_CM = "radar_cm"
        const val TURN_SPEED = "turn_speed"
        const val CLOSE_SPEED = "close_speed"
        const val REVERSE_HOLD = "reverse_hold"
        const val TURN_HOLD = "turn_hold"
        private const val CALIBRATION = "calibration"
        private const val AYLA_SIZED = "ayla_sized"
        private const val IMPORT_OFFERED = "import_offered"
        // Asked anew since the answer is remembered.
        private const val REPLACING_OFFERED = "replacing_offered_2"
        private const val REPLACING = "replacing"
        private const val REPLACED_AT = "replaced_at"
        private const val LAST_VIEW = "last_view"
        private const val ALTERNATES = "alternate_views"
        private const val DRAFT = "calibration_draft"

        fun quadrantKey(id: CameraId) = "quadrant_${id.name}"

        /** Same order as the string array "paints". */
        private val PAINTS = listOf(
            Rgba(0.78f, 0.80f, 0.83f), Rgba(0.96f, 0.96f, 0.95f), Rgba(0.13f, 0.13f, 0.15f),
            Rgba(0.42f, 0.44f, 0.47f), Rgba(0.72f, 0.09f, 0.10f), Rgba(0.10f, 0.27f, 0.58f),
            Rgba(0.94f, 0.26f, 0.07f),
        )
        const val DEFAULT_PAINT = 6

        /** Same order as the string array "car_models". */
        private val MODELS = listOf(CarModel.AYLA, CarModel.GENERIC)
    }
}

internal const val TAG = "Viewer360"
