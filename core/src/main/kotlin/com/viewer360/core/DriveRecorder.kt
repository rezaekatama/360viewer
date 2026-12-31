package com.viewer360.core

/**
 * Picks the pictures [AutoCalibrator] needs out of the live stream: one whenever the car has moved on by
 * roughly a hand's width or two, as seen by the side cameras.
 */
class DriveRecorder(private val rig: CameraRig, private val target: Int = 18) {
    enum class Status {
        /** The car does not move, or there is nothing on the road to see it by. */
        WAITING,
        RECORDING,

        /** The pictures no longer connect; recording has started over. */
        TOO_FAST,
        DONE,
    }

    private class Frame(val set: FrameSet, val sides: List<Pyramid>)

    private val recorded = ArrayList<Frame>()
    private var forward = 0
    private var lost = 0

    val count get() = recorded.size
    val progress get() = recorded.size.toDouble() / target

    /** The picture that was kept last. */
    val last: FrameSet? get() = recorded.lastOrNull()?.set

    /** Whether the car is reversing, so that the pictures come in the opposite order. */
    val backwards get() = forward < 0

    /** In the order of forward motion, also when the car was reversing. */
    val frames: List<FrameSet> get() = recorded.map { it.set }.let { if (forward < 0) it.reversed() else it }

    fun restart() {
        recorded.clear()
        forward = 0
        lost = 0
    }

    /** Not thread safe; takes long enough that pictures arriving meanwhile should be dropped. */
    fun add(set: FrameSet): Status {
        if (recorded.size >= target) return Status.DONE
        val next = Frame(set, SIDES.map { Pyramid(set[it]) })
        val last = recorded.lastOrNull()
        if (last == null) {
            recorded += next
            return Status.WAITING
        }
        val moves = SIDES.mapIndexed { i, id -> movement(id, last.set[id], last.sides[i], next.sides[i]) }
        val seen = moves.sumOf { it.size }
        if (seen < MIN_POINTS) {
            // A few blurred pictures are normal; when it lasts, the last picture is out of reach.
            if (++lost < MAX_LOST) return if (recorded.size < 2) Status.WAITING else Status.RECORDING
            restart()
            recorded += next
            return Status.TOO_FAST
        }
        lost = 0
        // Parts of the own car stand still, so the middle of all points would be too low.
        val all = moves.flatten().sortedBy { kotlin.math.abs(it) }
        val shift = all[all.size * 7 / 10]
        val size = kotlin.math.abs(shift)
        if (size < STEP) return if (recorded.size < 2) Status.WAITING else Status.RECORDING
        val direction = if (shift > 0) 1 else -1
        if (forward != 0 && direction != forward) restart()
        else if (size > MAX_STEP) {
            restart()
            recorded += next
            return Status.TOO_FAST
        }
        forward = direction
        recorded += next
        return if (recorded.size >= target) Status.DONE else Status.RECORDING
    }

    /** Forward motion of road points through one side picture, as a fraction of its width. */
    private fun movement(id: CameraId, image: GrayImage, a: Pyramid, b: Pyramid): List<Double> {
        val cam = rig[id]
        val sx = cam.imageWidth / image.width
        val sy = cam.imageHeight / image.height
        val points = PointTracker.detect(image) { x, y -> cam.unproject((x + 0.5) * sx, (y + 0.5) * sy).z < -0.4 }
        val some = if (points.size > MAX_POINTS) points.filterIndexed { i, _ -> i % (points.size / MAX_POINTS + 1) == 0 } else points
        val sign = if (id == CameraId.LEFT) -1 else 1
        return PointTracker.follow(a, b, some).map { sign * (it.x1 - it.x0) / image.width }
    }

    private companion object {
        val SIDES = listOf(CameraId.LEFT, CameraId.RIGHT)

        // About 20 cm of road with a camera under the door mirror.
        const val STEP = 0.024
        const val MAX_STEP = 0.085
        const val MIN_POINTS = 14
        const val MAX_LOST = 4
        const val MAX_POINTS = 70
    }
}
