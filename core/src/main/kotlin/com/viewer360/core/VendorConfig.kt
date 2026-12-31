package com.viewer360.core

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.math.tan

/** The configuration files are unusable; [message] says why. */
class VendorConfigException(message: String) : Exception(message)

/**
 * Exchanges calibrations with the head unit's original 360 app, which keeps them in one folder
 * (/bhd1/3603D, or the USB drive of its own backup function).
 *
 * The original stores no camera poses. It stores where eight known road points per camera appear in the
 * picture and derives everything from those, so an export writes the points as *our* cameras see them.
 */
object VendorConfig {
    const val CALIBRATION = "360CarCalibconfig"
    const val VIEW = "360CarViewconfig"
    const val FOLDER = "/bhd1/3603D"

    /** Read-only data that comes with the head unit, among it the lens tables. */
    const val SYSTEM_FOLDER = "/system/etc/aw3603D"

    fun lensFile(id: CameraId) = "${id.ordinal}.brp"

    /** Every file an import can use; all but [CALIBRATION] are optional. */
    val FILES = listOf(CALIBRATION, VIEW) + CameraId.entries.map(::lensFile)

    class Import(
        val data: CalibrationData,
        /** Mean deviation of the stored points per camera, in pixels. */
        val rmsPixels: Map<CameraId, Double>,
        /** False when there was no suitable lens table and the lens had to be estimated from the points. */
        val lensKnown: Boolean,
        val view: VendorView?,
    )

    /**
     * [lens] looks up a lens table that belongs to the head unit; relative paths start at [SYSTEM_FOLDER] or
     * [FOLDER]. Without the right table the lens is estimated from the stored points.
     */
    fun read(files: Map<String, ByteArray>, lens: (path: String) -> ByteArray? = { null }): Import {
        val stored = VendorCalibration.parse(files[CALIBRATION] ?: throw VendorConfigException("$CALIBRATION is missing"))
        if (!stored.plausible) throw VendorConfigException("$CALIBRATION holds impossible values")
        val pattern = stored.pattern ?: throw VendorConfigException("Mat type ${stored.patternType} is not supported")
        val car = stored.car()
        val world = CameraId.entries.associateWith { pattern.worldPoints(it, car) }
        val nominal = CameraRig.nominal(car)
        val start = CameraId.entries.associateWith { id ->
            val (cx, cy) = stored.centre(id)
            nominal[id].copy(cx = cx.toDouble(), cy = cy.toDouble())
        }
        fun estimate() = CameraId.entries.associateWith { Calibrator.solve(start.getValue(it), world.getValue(it), stored.marks(it)) }
        val tables = tables(stored, files, lens)
        var lensKnown = tables != null
        var solved = tables?.let { t ->
            CameraId.entries.associateWith { solveWithTable(start.getValue(it), t.getValue(it), world.getValue(it), stored.marks(it)) }
        } ?: estimate()
        // A table that contradicts the points belongs to other cameras, for instance those of another car.
        if (lensKnown && solved.values.any { it.rmsPixels > POOR_PIXELS }) {
            val free = estimate()
            if (free.values.sumOf { it.rmsPixels } < solved.values.sumOf { it.rmsPixels } / 2) {
                solved = free
                lensKnown = false
            }
        }
        val data = CalibrationData(
            car, pattern.mats(car), CameraRig(car, solved.mapValues { it.value.camera }),
            CameraId.entries.associateWith { id -> ORDER.map { stored.marks(id)[it] } }, measured = true,
        )
        return Import(data, solved.mapValues { it.value.rmsPixels }, lensKnown, files[VIEW]?.let(VendorView::parse))
    }

    /** The lens tables the original would use, in its order of preference; null if they are not at hand. */
    private fun tables(stored: VendorCalibration, files: Map<String, ByteArray>, lens: (String) -> ByteArray?): Map<CameraId, LensTable>? {
        // An unreadable table must not stop the import, the points alone go a long way.
        fun parse(bytes: ByteArray?) = try {
            bytes?.let(LensTable::parse)
        } catch (e: VendorConfigException) {
            null
        }
        fun forEach(table: (CameraId) -> LensTable?) = CameraId.entries.mapNotNull { id -> table(id)?.let { id to it } }.toMap()
            .takeIf { it.size == CameraId.entries.size }
        // Under other mat types the original ignores lens files in its folder; they may be leftovers.
        if (stored.patternType in LENS_FILE_TYPES) {
            val own = forEach { parse(files[lensFile(it)]) } ?: forEach { id -> parse(stored.lensPath(id)?.let(lens)) }
            if (own != null) return own
        }
        val shared = parse(stored.sharedLensPath?.let(lens)) ?: parse(lens(VendorLenses.table(stored.lensType, stored.sensorType)))
        return shared?.let { t -> forEach { t } }
    }

    /** Deviation beyond which something does not belong together. */
    const val POOR_PIXELS = 6.0

    /**
     * Files describing [data] for the original app. Settings we know nothing about are taken over from
     * [existing], the present content of the folder.
     */
    fun write(data: CalibrationData, existing: Map<String, ByteArray> = emptyMap(), view: (VendorView) -> Unit = {}): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        val base = existing[CALIBRATION]?.let { runCatching { VendorCalibration.parse(it) }.getOrNull() }?.takeIf { it.plausible }
        out[CALIBRATION] = VendorCalibration.describing(data, base ?: VendorCalibration.defaults()).toBytes()
        for (id in CameraId.entries) out[lensFile(id)] = LensTable.of(data.rig[id]).toBytes()
        existing[VIEW]?.let { runCatching { VendorView.parse(it) }.getOrNull() }?.let {
            view(it)
            out[VIEW] = it.toBytes()
        }
        return out
    }

    /** Mat types for which the original reads 0.brp to 3.brp from its folder. */
    internal val LENS_FILE_TYPES = setOf(30, 35, 36, 37)

    /** The original lists the corners of a mat row by row, we go round clockwise. Works in both directions. */
    internal val ORDER = intArrayOf(0, 1, 3, 2, 4, 5, 7, 6)

    /**
     * A table maps pinhole pixels to fisheye pixels, but not which focal length that pinhole has.
     * Only the points tell, so try several and keep what explains both best.
     */
    private fun solveWithTable(start: FisheyeCamera, table: LensTable, world: List<V3>, marks: List<DoubleArray>): CalibrationResult {
        fun attempt(pinhole: Double): Pair<Double, CalibrationResult> {
            val lens = table.fit(pinhole)
            val base = start.copy(focal = lens.focal, k1 = lens.k1, k2 = lens.k2)
            val r = Calibrator.solve(base, world, marks, Calibrator.LENS_KNOWN)
            return 3 * lens.error + r.rmsPixels to r
        }
        val natural = table.naturalPinhole()
        val coarse = (-6..6).map { natural * 1.08.pow(it) }.map { it to attempt(it) }.minBy { it.second.first }
        val fine = (-3..3).map { attempt(coarse.first * 1.02.pow(it)) }.minBy { it.first }
        return fine.second
    }
}

/** Content of 360CarCalibconfig: a C structure of little-endian words, 720p picture coordinates. */
class VendorCalibration private constructor(private val b: ByteBuffer) {
    /** Where the original expects the mats, all measured from the car's centre. */
    internal class Pattern(val inner: Double, val size: Double, val front: (halfLength: Double) -> Double, val rear: (halfLength: Double) -> Double) {
        fun mats(car: CarDimensions) =
            MatLayout(size, front(car.halfLength) - car.halfLength, rear(car.halfLength) - car.halfLength, inner - car.halfWidth)

        /** In the original's order. */
        fun worldPoints(id: CameraId, car: CarDimensions) = mats(car).pointsFor(id, car).let { p -> VendorConfig.ORDER.map { p[it] } }
    }

    val lensType get() = b.getInt(0)
    val sensorType get() = b.getInt(4)
    val patternType get() = b.getInt(24)
    internal val pattern get() = patternOf(patternType)

    private fun f(word: Int) = b.getFloat(4 * word).toDouble()

    private fun f(word: Int, value: Double) {
        b.putFloat(4 * word, value.toFloat())
    }

    val width get() = f(2)
    val length get() = f(3)
    val height get() = f(4)
    fun cameraHeight(id: CameraId) = f(13 + id.ordinal)

    fun car() = CarDimensions(
        length = length, width = width, height = height, wheelbase = f(7), rearOverhang = f(9),
        // The original measures from the front mats.
        mirrorFromFront = (f(12) - f(10)).coerceIn(0.2, length / 2 + 0.5),
        frontCameraHeight = cameraHeight(CameraId.FRONT), rearCameraHeight = cameraHeight(CameraId.REAR),
        sideCameraHeight = (cameraHeight(CameraId.LEFT) + cameraHeight(CameraId.RIGHT)) / 2,
    )

    fun centre(id: CameraId) = b.getInt(4 * (21 + 2 * id.ordinal)) to b.getInt(4 * (22 + 2 * id.ordinal))

    fun marks(id: CameraId): List<DoubleArray> = List(8) { i ->
        val at = 4 * (29 + 2 * (8 * id.ordinal + i))
        doubleArrayOf(b.getInt(at).toDouble(), b.getInt(at + 4).toDouble())
    }

    /** Lens table path of one camera, null when the lens is chosen by [lensType] and [sensorType]. */
    fun lensPath(id: CameraId) = if (b.get(0x205).toInt() == 0) null else text(0x206 + 0x80 * id.ordinal)

    /** Path of one table for all cameras, null when the lens is chosen by [lensType] and [sensorType]. */
    val sharedLensPath: String? get() = if (b.get(0x184).toInt() == 0) null else text(0x185)

    private fun text(at: Int) = (0 until 0x80).map { b.get(at + it) }.takeWhile { it.toInt() != 0 }.toByteArray().decodeToString()

    private fun text(at: Int, value: String) {
        val t = value.toByteArray().copyOf(0x80)
        for (i in t.indices) b.put(at + i, t[i])
    }

    /** Whether the original would accept the values this app depends on instead of correcting them. */
    val plausible: Boolean
        get() {
            val sizes = listOf(width, length, height).all { it in 0.1..10.0 }
            val structure = f(7) in 0.1..length && f(9) in 0.01..length && f(10) in -0.01..length && f(12) in -0.01..length
            val cameras = CameraId.entries.all { id ->
                val (cx, cy) = centre(id)
                cameraHeight(id) in 0.1..height && cx in 100..853 && cy in 0..720 &&
                    marks(id).all { it[0] in 0.0..1280.0 && it[1] in 0.0..720.0 }
            }
            return sizes && structure && cameras
        }

    fun toBytes(): ByteArray = b.array().copyOf()

    companion object {
        /** What the original reads back; it writes [WRITTEN] bytes, the rest being unrelated memory. */
        const val USED = 0x408
        const val WRITTEN = 0x540

        fun parse(bytes: ByteArray): VendorCalibration {
            if (bytes.size < USED) throw VendorConfigException("${VendorConfig.CALIBRATION} is too short (${bytes.size} bytes)")
            return VendorCalibration(ByteBuffer.wrap(bytes.copyOf(maxOf(bytes.size, WRITTEN))).order(ByteOrder.LITTLE_ENDIAN))
        }

        internal fun defaults() = VendorCalibration(ByteBuffer.allocate(WRITTEN).order(ByteOrder.LITTLE_ENDIAN)).apply {
            b.putInt(0, 0x12) // lens and sensor only matter while there are no lens files
            b.putInt(4, 2)
            f(5, 1.2)
        }

        internal fun patternOf(type: Int): Pattern? {
            fun beside(inner: Double, size: Double, gap: Double) = Pattern(inner, size, { it + gap }, { it + gap })
            return when (type) {
                3, 7, 10, 35 -> beside(1.3, 0.6, 0.3)
                6, 14, 37 -> beside(1.3, 1.0, 0.1)
                20, 30, 38 -> beside(1.3, 1.0, 0.25)
                23 -> Pattern(1.2, 1.2, { 2.68 }, { 2.72 })
                in 1..13, 36 -> beside(1.1, 1.0, 0.1)
                else -> null
            }
        }

        internal fun describing(data: CalibrationData, base: VendorCalibration): VendorCalibration {
            val car = data.car
            val rig = data.rig
            val (type, marks) = VendorConfig.LENS_FILE_TYPES.mapNotNull { t ->
                val points = patternOf(t)!!
                val seen = CameraId.entries.associateWith { id -> points.worldPoints(id, car).map { rig[id].project(it) } }
                if (seen.values.flatten().all { it != null && it[0] in 1.0..1279.0 && it[1] in 1.0..719.0 }) t to seen else null
            }.map { (t, seen) -> Triple(t, seen, roundingError(patternOf(t)!!, car, rig, seen)) }
                // Pixels are stored as whole numbers; take the arrangement that suffers least from it.
                .minByOrNull { it.third }?.let { it.first to it.second }
                ?: throw VendorConfigException("The cameras do not see the places where the original app expects its mats")

            val out = VendorCalibration(ByteBuffer.wrap(base.toBytes()).order(ByteOrder.LITTLE_ENDIAN))
            with(out) {
                f(2, car.width); f(3, car.length); f(4, car.height)
                if (f(5) !in 0.0..car.length) f(5, 1.2)
                b.putInt(24, type)
                f(7, car.wheelbase)
                if (f(8) !in 0.1..car.width) f(8, car.width * 0.85)
                f(9, car.rearOverhang)
                val pattern = patternOf(type)!!
                val gap = pattern.front(car.halfLength) - car.halfLength
                f(10, gap); f(11, pattern.rear(car.halfLength) - car.halfLength); f(12, gap + car.mirrorFromFront)
                for (id in CameraId.entries) {
                    val c = rig[id]
                    val i = id.ordinal
                    f(13 + i, c.position.z.coerceIn(0.1, car.height))
                    // Counted toward the left there.
                    f(17 + i, if (id == CameraId.FRONT || id == CameraId.REAR) (-c.position.x).coerceIn(-car.halfWidth, car.halfWidth) else 0.0)
                    b.putInt(4 * (21 + 2 * i), c.cx.roundToInt()); b.putInt(4 * (22 + 2 * i), c.cy.roundToInt())
                    marks.getValue(id).forEachIndexed { k, p ->
                        b.putInt(4 * (29 + 2 * (8 * i + k)), p!![0].roundToInt())
                        b.putInt(4 * (30 + 2 * (8 * i + k)), p[1].roundToInt())
                    }
                }
                b.put(0x184, 0)
                b.put(0x205, 1)
                for (id in CameraId.entries) text(0x206 + 0x80 * id.ordinal, "${VendorConfig.FOLDER}/${VendorConfig.lensFile(id)}")
            }
            return out
        }

        /** Largest shift, in metres, of a road point beside the car when the original reads the rounded points back. */
        private fun roundingError(pattern: Pattern, car: CarDimensions, rig: CameraRig, seen: Map<CameraId, List<DoubleArray?>>): Double =
            CameraId.entries.maxOf { id ->
                val c = rig[id]
                val stored = c.copy(cx = c.cx.roundToInt().toDouble(), cy = c.cy.roundToInt().toDouble())
                val h = Homography.fit(
                    seen.getValue(id).map { stored.pinhole(it!![0].roundToInt().toDouble(), it[1].roundToInt().toDouble()) },
                    pattern.worldPoints(id, car).map { doubleArrayOf(it.x, it.y) },
                )
                pattern.worldPoints(id, car).zip(seen.getValue(id)).maxOf { (w, p) ->
                    val q = h.map(stored.pinhole(p!![0], p[1]))
                    hypot(q[0] - w.x, q[1] - w.y)
                }
            }

        private fun FisheyeCamera.pinhole(px: Double, py: Double): DoubleArray {
            val r = hypot(px - cx, py - cy)
            if (r < 1e-9) return doubleArrayOf(0.0, 0.0)
            val s = tan(angleAt(r)) / r
            return doubleArrayOf((px - cx) * s, (py - cy) * s)
        }
    }
}

/** Projective map between two planes, as the original uses it between the road and the undistorted picture. */
internal class Homography(private val h: DoubleArray) {
    fun map(p: DoubleArray): DoubleArray {
        val w = h[6] * p[0] + h[7] * p[1] + 1
        return doubleArrayOf((h[0] * p[0] + h[1] * p[1] + h[2]) / w, (h[3] * p[0] + h[4] * p[1] + h[5]) / w)
    }

    companion object {
        fun fit(from: List<DoubleArray>, to: List<DoubleArray>): Homography {
            val a = Array(8) { DoubleArray(8) }
            val b = DoubleArray(8)
            for ((p, q) in from.zip(to)) for (axis in 0..1) {
                val row = DoubleArray(8)
                val o = 3 * axis
                row[o] = p[0]; row[o + 1] = p[1]; row[o + 2] = 1.0
                row[6] = -p[0] * q[axis]; row[7] = -p[1] * q[axis]
                for (i in 0..7) {
                    for (j in 0..7) a[i][j] += row[i] * row[j]
                    b[i] += row[i] * q[axis]
                }
            }
            return Homography(solveLinear(a, b))
        }
    }
}

/**
 * Content of a .brp lens table: factors between the distance from the centre in the camera picture and in an
 * ideal pinhole picture, sampled at equal steps, in both directions. All numbers are 32 bit floats.
 */
class LensTable private constructor(
    private val step: Float,
    private val toPinhole: FloatArray,
    private val pinholeStep: Float,
    private val unused: FloatArray,
    private val aspect: Float,
    private val toPicture: FloatArray,
) {
    internal class Lens(val focal: Double, val k1: Double, val k2: Double, /** Typical deviation from the table, pixels. */ val error: Double)

    /** Focal length of the pinhole picture if the table does not magnify its centre. */
    internal fun naturalPinhole(): Double {
        val f = (20..400).map { it * 5.0 }.minBy { fit(it).error }
        return (-9..9).map { f + it * 0.5 }.minBy { fit(it).error }
    }

    /** Expresses the table as our lens formula, given the focal length of its pinhole picture. */
    internal fun fit(pinhole: Double): Lens {
        val angles = DoubleArray(80) { Math.toRadians(1.0 + it) }.filter { pinhole * tan(it) / pinholeStep < toPicture.size - 1 }
        if (angles.size < 40) return Lens(pinhole, 0.0, 0.0, Double.MAX_VALUE)
        val radius = angles.map { t -> (pinhole * tan(t)).let { it * toPicture[(it / pinholeStep).toInt()] } }
        val a = Array(3) { DoubleArray(3) }
        val b = DoubleArray(3)
        for ((t, r) in angles.zip(radius)) {
            val row = doubleArrayOf(t, t * t * t, t * t * t * t * t)
            for (i in 0..2) {
                for (j in 0..2) a[i][j] += row[i] * row[j]
                b[i] += row[i] * r
            }
        }
        val c = solveLinear(a, b)
        val sq = angles.zip(radius).sumOf { (t, r) -> (t * (c[0] + t * t * (c[1] + t * t * c[2])) - r).let { it * it } }
        return Lens(c[0], c[1] / c[0], c[2] / c[0], sqrt(sq / angles.size))
    }

    fun toBytes(): ByteArray {
        val b = ByteBuffer.allocate(4 * (7 + toPinhole.size + toPicture.size)).order(ByteOrder.LITTLE_ENDIAN)
        b.putFloat(step).putFloat(toPinhole.size.toFloat())
        toPinhole.forEach(b::putFloat)
        b.putFloat(pinholeStep)
        unused.forEach(b::putFloat)
        b.putFloat(aspect).putFloat(toPicture.size.toFloat())
        toPicture.forEach(b::putFloat)
        return b.array()
    }

    companion object {
        private const val STEP = 0.1
        private const val LAST_ANGLE = 89.5

        fun parse(bytes: ByteArray): LensTable {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            fun next(): Float = if (b.remaining() >= 4) b.float else throw VendorConfigException("Lens table is cut off")
            fun step() = next().also { if (!(it > 0 && it < 100)) throw VendorConfigException("Not a lens table") }
            fun table(): FloatArray {
                val n = next()
                if (!(n >= 2 && n <= b.remaining() / 4)) throw VendorConfigException("Not a lens table")
                return FloatArray(n.toInt()) { b.float }
            }
            val s1 = step()
            val t1 = table()
            val s2 = step()
            val unused = floatArrayOf(next(), next())
            return LensTable(s1, t1, s2, unused, next(), table())
        }

        /** Describes the lens of [camera]. The pinhole picture gets the same focal length. */
        fun of(camera: FisheyeCamera): LensTable {
            val last = Math.toRadians(LAST_ANGLE)
            fun radius(t: Double) = camera.focal * t * (1 + t * t * (camera.k1 + t * t * camera.k2))
            val toPinhole = FloatArray((radius(last) / STEP).toInt()) { i ->
                // The original takes the entry below the wanted radius, so describe the middle of each step.
                val r = (i + 0.5) * STEP
                (camera.focal * tan(camera.angleAt(r)) / r).toFloat()
            }
            val toPicture = FloatArray((camera.focal * tan(last) / STEP).toInt()) { i ->
                val r = (i + 0.5) * STEP
                (radius(atan(r / camera.focal)) / r).toFloat()
            }
            return LensTable(STEP.toFloat(), toPinhole, STEP.toFloat(), floatArrayOf(0f, 0f), 1f, toPicture)
        }
    }
}

/** Content of 360CarViewconfig. Only the settings that have a counterpart here; everything else is kept as it is. */
class VendorView private constructor(private val b: ByteBuffer) {
    /** Steering angle of the front wheels at full lock, in degrees. */
    var maxWheelAngle: Int
        get() = b.getShort(0x40e).toInt()
        set(v) {
            b.putShort(0x40e, v.coerceIn(11, 35).toShort())
        }

    var showRadar: Boolean
        get() = b.getInt(0x420) != 0
        set(v) {
            b.putInt(0x420, if (v) 1 else 0)
        }

    fun toBytes(): ByteArray = b.array().copyOf()

    companion object {
        const val SIZE = 0x670

        fun parse(bytes: ByteArray): VendorView {
            if (bytes.size < SIZE) throw VendorConfigException("${VendorConfig.VIEW} is too short (${bytes.size} bytes)")
            return VendorView(ByteBuffer.wrap(bytes.copyOf()).order(ByteOrder.LITTLE_ENDIAN))
        }
    }
}
