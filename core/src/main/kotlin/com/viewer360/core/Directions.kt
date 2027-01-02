package com.viewer360.core

import kotlin.math.roundToInt

/**
 * The next turn of a navigation app. [distance], [road] and [eta] are ready-made texts such as "350 m" and
 * "17:42 · 12 km · 25 min"; an empty [distance] means that none was named. [arrow] is whatever the app can draw.
 * [heldSince]: when this was last confirmed (ms) if the source has fallen silent, 0 while it is current.
 */
data class Turn(val arrow: Any?, val distance: String, val road: String, val eta: String, val heldSince: Long = 0L)

/** CarPlay goes first, unless it has fallen silent while Maps on the head unit is guiding. */
fun chooseTurn(carPlay: Turn?, maps: Turn?) = carPlay?.takeIf { it.heldSince == 0L || maps == null } ?: maps

/** What Google Maps writes into its notification while guiding. */
data class MapsText(val distance: String, val road: String, val eta: String) {
    companion object {
        private val DISTANCE = Regex("""\d+(?:[.,]\d+)?\s*(?:km|m|mi|ft|yd|mil|kaki)""", RegexOption.IGNORE_CASE)
        private val CLOCK = Regex("""\b\d{1,2}[:.]\d{2}\b(?:\s*[ap]\.?m\b\.?)?""", RegexOption.IGNORE_CASE)
        private val BETWEEN = Regex("""\s*[·•]\s*|\s+[-–—|]\s+""")
        private val SPACES = Regex("[\\u00a0\\u2007\\u2009\\u202f\\n]")
        private val DIRECTION_MARKS = Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]")
        private val LEADING_DASH = Regex("""^\s*[-–—|·•]\s*""")

        /** Without the spaces that do not break and the marks for the writing direction around numbers. */
        fun tidy(s: CharSequence?) = s?.toString().orEmpty().replace(SPACES, " ").replace(DIRECTION_MARKS, "").trim()

        private fun pieces(s: String) = s.split(BETWEEN).filter { it.isNotEmpty() }

        /** "13 min · 4.6 km · 11:55 ETA" in the order that CarLink uses: "11:55 · 4.6 km · 13 min". */
        private fun trip(s: String): String {
            val all = pieces(s)
            val left = all.firstOrNull(DISTANCE::matches)
            val arrival = all.lastOrNull { it != left && CLOCK.containsMatchIn(it) }
            val clock = arrival?.let { CLOCK.find(it)?.value }
            return (listOfNotNull(clock, left) + all.filter { it != left && it != arrival }).joinToString(" · ")
        }

        /**
         * "350 m" / "Jl. Sudirman" / "13 min · 4.6 km · 11:55 ETA"; older versions write "350 m - Jl. Sudirman" and put
         * the arrival in [text]. Null if this is not about a route.
         */
        fun read(title: CharSequence?, text: CharSequence?, sub: CharSequence?): MapsText? {
            val head = tidy(title)
            val body = tidy(text)
            val foot = tidy(sub)
            val distance = pieces(head).firstOrNull()?.takeIf(DISTANCE::matches)
            if (distance == null) {
                val route = pieces(foot).let { p -> p.size > 1 && p.any(DISTANCE::matches) }
                return if (route) MapsText("", listOf(head, body).filter { it.isNotEmpty() }.joinToString(" · "), trip(foot)) else null
            }
            val rest = head.removePrefix(distance).replaceFirst(LEADING_DASH, "")
            return if (rest.isEmpty()) MapsText(distance, body, trip(foot)) else MapsText(distance, rest, trip(foot.ifEmpty { body }))
        }
    }
}

/** What CarLink's navigation widget shows. Up to [NO_CARPLAY] nothing is known about the drive. */
enum class CarPlayState {
    /** Nothing yet. */
    SILENT,

    /** CarLink has not filled the widget. */
    NEVER_DRAWN,

    /** It has, but not with the texts that are expected. */
    UNREADABLE,
    NO_CARPLAY,
    NO_TURNS,
    ROUTE;

    companion object {
        /** Without a route the widget has a name in the place of the distance, so digits tell the two apart. */
        fun of(distance: String?) = when {
            distance.isNullOrEmpty() -> SILENT
            distance.any(Char::isDigit) -> ROUTE
            distance == "CarPlay" -> NO_TURNS
            else -> NO_CARPLAY // the app's own name
        }
    }
}

/**
 * Remembers the next turn while CarLink is silent about it. CarLink drops it when the iPhone has said nothing for 30
 * seconds, which is what happens at a standstill, and for a moment while a new route is worked out. A turn stays right for
 * as long as the car has not reached it, but the route may also have been ended: that shows at once and not after a
 * silence. Times are in milliseconds.
 */
class TurnMemory {
    private var turn: Turn? = null
    private var seenAt = 0L
    private var changedAt = 0L
    private var moved = 0.0
    private var lost: CarPlayState? = null
    private var quiet = false

    /** Whether [moved] is being told. Otherwise a standing car looks like any other and nothing is held for long. */
    var speedKnown = false

    /** CarLink shows [t] now, and repeats that every second. */
    fun seen(t: Turn, now: Long) {
        val old = turn
        if (old == null || lost != null || old.distance != t.distance || old.road != t.road || old.eta != t.eta) changedAt = now
        turn = t
        seenAt = now
        lost = null
        moved = 0.0
    }

    /** CarLink shows no turn any more, for the reason [state]. */
    fun lost(state: CarPlayState, now: Long) {
        if (lost == state) return
        // From quiet to "no CarPlay": the drive is over.
        quiet = state < CarPlayState.NO_CARPLAY || state == CarPlayState.NO_TURNS && (quiet && lost != null || now - changedAt >= SILENCE)
        lost = state
    }

    /** The car went on by [by] metres since the last call. */
    fun moved(by: Double) {
        if (lost != null) moved += by
    }

    fun forget() {
        turn = null
        lost = null
        quiet = false
    }

    /** What to show: the turn as it is, one that is held, or null. */
    fun current(now: Long): Turn? {
        val t = turn ?: return null
        if (lost == null) return t
        val age = now - seenAt
        val limit = if (!quiet) GLITCH else if (speedKnown && moved < STANDING) PARKED else MOVING
        val left = (metres(t.distance) ?: 100.0) - moved
        if (age !in 0 until limit || moved > 0 && left <= 0) {
            forget()
            return null
        }
        return t.copy(heldSince = seenAt, distance = if (moved < 10) t.distance else about(left))
    }

    private fun about(m: Double) = if (m >= 1000) "±%.1f km".format(m / 1000) else "±${(m / 10).roundToInt() * 10} m"

    companion object {
        /** CarLink waits 30 seconds, counted from an update that may have changed nothing. */
        private const val SILENCE = 28_000L
        private const val GLITCH = 20_000L
        private const val MOVING = 60_000L
        private const val PARKED = 600_000L
        private const val STANDING = 30.0
        private val METRES = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m)\b""")

        /** "350 m" or "1.2 km" in metres; null if it cannot be told. */
        fun metres(text: String): Double? {
            val (number, unit) = METRES.find(text)?.destructured ?: return null
            return number.replace(',', '.').toDouble() * if (unit == "km") 1000 else 1
        }
    }
}
