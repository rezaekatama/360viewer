package com.viewer360.core

data class TriggerSettings(
    val onTurn: Boolean = true,
    val onHazard: Boolean = true,
    val onDoor: Boolean = true,
    /** Open when an obstacle is closer than this many centimetres; 0 disables. */
    val radarCm: Int = 0,
    /** Turn signals do not open the view at or above this speed; 0 = no limit. */
    val turnMaxSpeed: Int = 0,
    /** Close the view above this speed; 0 disables. */
    val closeAboveSpeed: Int = 0,
    val reverseHoldMs: Long = 1500,
    val turnHoldMs: Long = 1500,
)

sealed interface TriggerAction {
    /** Bring the view to the front; [view] null keeps whatever was selected. */
    data class Show(val view: MainView?) : TriggerAction

    /** Change what is displayed without opening anything. */
    data class Select(val view: MainView) : TriggerAction

    data class HideAfter(val delayMs: Long) : TriggerAction
}

/**
 * Decides when the surround view appears by itself and when it goes away again.
 *
 * Priority: reverse gear > turn signal > hazard lights > doors > radar. A view the driver opened by
 * hand is never closed by the end of a trigger, only by the speed limit.
 */
class TriggerPolicy(var settings: TriggerSettings = TriggerSettings()) {
    private var last = VehicleState()

    /** True while the view is up because of a trigger rather than the driver. */
    var openedByTrigger = false
        private set

    fun onOpenedByDriver() {
        openedByTrigger = false
    }

    fun onClosed() {
        openedByTrigger = false
    }

    fun update(now: VehicleState, visible: Boolean): List<TriggerAction> {
        val before = last
        last = now
        val out = ArrayList<TriggerAction>()
        fun show(view: MainView?) {
            if (!visible) openedByTrigger = true
            out += TriggerAction.Show(view)
        }
        fun finish(view: MainView, hold: Long) {
            // Another trigger may still want the view open.
            out += TriggerAction.Select(view)
            if (openedByTrigger && !holds(now)) out += TriggerAction.HideAfter(hold)
        }

        if (now.reversing) {
            if (!before.reversing) show(MainView.REAR)
            return out
        }
        if (settings.closeAboveSpeed > 0 && now.speedKmh > settings.closeAboveSpeed) {
            if (visible) out += TriggerAction.HideAfter(0)
            return out
        }

        val turning = now.turningLeft || now.turningRight
        val turnStarted = (now.turningLeft && !before.turningLeft) || (now.turningRight && !before.turningRight)
        // A signal that was already on when the car left reverse takes over from the rear view.
        if (turning && (turnStarted || before.reversing)) {
            val slowEnough = settings.turnMaxSpeed <= 0 || now.speedKmh < settings.turnMaxSpeed
            val side = if (now.turningLeft) MainView.LEFT else MainView.RIGHT
            if (settings.onTurn && slowEnough) show(side) else if (visible) out += TriggerAction.Select(side)
            return out
        }
        if (before.reversing) {
            finish(MainView.FRONT, settings.reverseHoldMs)
            return out
        }
        if (now.hazard && !before.hazard) {
            if (settings.onHazard) show(MainView.WIDTH)
            return out
        }
        if (!turning && (before.turningLeft || before.turningRight)) finish(MainView.FRONT, settings.turnHoldMs)
        if (!now.hazard && before.hazard) finish(MainView.FRONT, settings.turnHoldMs)

        if (settings.onDoor && now.doors.openedSince(before.doors)) show(null)
        else if (settings.onDoor && !now.doors.anyOpen && before.doors.anyOpen && openedByTrigger && !holds(now)) {
            out += TriggerAction.HideAfter(settings.turnHoldMs)
        }

        if (tooClose(now) && !tooClose(before)) show(null)
        else if (!tooClose(now) && tooClose(before) && openedByTrigger && !holds(now)) {
            out += TriggerAction.HideAfter(settings.turnHoldMs)
        }
        return out
    }

    private fun tooClose(s: VehicleState): Boolean {
        val d = s.nearestObstacle ?: return false
        return settings.radarCm > 0 && d * 100 <= settings.radarCm
    }

    /** Whether any condition that opens the view is still present. */
    private fun holds(s: VehicleState) = s.reversing || (settings.onTurn && (s.turningLeft || s.turningRight)) ||
        (settings.onHazard && s.hazard) || (settings.onDoor && s.doors.anyOpen) || tooClose(s)
}
