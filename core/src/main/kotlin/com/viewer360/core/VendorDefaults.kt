package com.viewer360.core

/** Which of the lens tables that come with the head unit the original app picks for a lens and an image sensor. */
internal object VendorLenses {
    /** Tables lie here, below the original's data folder. */
    private const val FOLDER = "param/"
    const val FALLBACK = FOLDER + "origin.brp"

    private class Choice(val other: String, vararg val bySensor: Pair<Int, String>)

    private val CHOICES = mapOf(
        0 to Choice("8255-557-0.96"), 2 to Choice("9005-558-0.96"), 3 to Choice("2706", 5 to "2706_2053"),
        5 to Choice("8296-553-0.96"), 6 to Choice("huayang_c7112"), 8 to Choice("6045_1233-596-0.964"),
        9 to Choice("3019_225", 5 to "3019_2053", 8 to "3019_307"), 10 to Choice("3308-504-0.962", 2 to "3308_225"),
        11 to Choice("7005-562-0.96"), 12 to Choice("6007"), 13 to Choice("9126_225", 5 to "9126_2053"),
        14 to Choice("8307", 2 to "8307_225", 3 to "8307-h65", 5 to "8307_2053", 13 to "8307_2093"),
        15 to Choice("9013_225", 5 to "9013_2053", 9 to "9013_1335"), 16 to Choice("9126_225", 5 to "9126_2053"),
        17 to Choice("8536_2053"), 18 to Choice("1002A_225", 5 to "1002A_2053", 22 to "1002A_GC2053"),
        19 to Choice("9003", 2 to "9003_225", 5 to "9003_2053"), 20 to Choice("6001", 2 to "6001_225"),
        21 to Choice("6048", 2 to "6048_225", 5 to "6048_2053", 7 to "6048_s226", 9 to "6048_1335", 17 to "6048_2239"),
        22 to Choice("6043_225", 5 to "6043_2053", 6 to "6043_8310"), 23 to Choice("9018_225", 5 to "9018_2053", 9 to "9018_1335"),
        24 to Choice("6053_225", 5 to "6053_2053", 9 to "6053_1335", 17 to "6053_2239"),
        25 to Choice("1002_1233", 5 to "1002_2053", 9 to "1002_1335", 18 to "1002_fh8536_gc2053"),
        26 to Choice("6028_2053"), 27 to Choice("3019B_2053"), 28 to Choice("3077_2053"),
        29 to Choice("1005_225", 5 to "1005_2053", 9 to "1005_1335"), 30 to Choice("4301_225", 9 to "4301_1335"),
        31 to Choice("4500_1335", 5 to "4500_2053"), 32 to Choice("6058_225", 9 to "6058_1335"), 34 to Choice("3019A_225"),
        35 to Choice("6051_N568D"), 36 to Choice("9057_225"), 37 to Choice("9003A_2053"), 38 to Choice("6028A_2053"),
        39 to Choice("9061_2053", 16 to "9061_539D"), 40 to Choice("4007_8310", 9 to "4007_1335", 27 to "4007_828"),
        41 to Choice("8307A_225"), 42 to Choice("2598_2053"), 44 to Choice("TL2018_2239", 2 to "TL2018_225"),
        45 to Choice("6022_307"), 49 to Choice("5022_c2496"), 51 to Choice("6068_Q100"), 53 to Choice("MC163_AR0143"),
    )

    fun table(lens: Int, sensor: Int): String {
        val c = CHOICES[lens] ?: return FALLBACK
        return FOLDER + (c.bySensor.firstOrNull { it.first == sensor }?.second ?: c.other) + ".brp"
    }
}

/** Settings of the original app that have a counterpart here. It keeps them as preferences, not in its config folder. */
data class VendorSettings(val triggers: TriggerSettings, val invertSteering: Boolean) {
    companion object {
        const val PACKAGE = "com.ivicar.avm"
        const val PREFERENCES = "Camera360"

        /** Settings never touched are absent; the original then uses the defaults repeated here. */
        fun of(stored: Map<String, *>): VendorSettings {
            fun on(key: String, default: Boolean = true) = stored[key] as? Boolean ?: default
            // -1 means off; "always" is stored as a speed no car reaches.
            fun limit(key: String, max: Int) = (stored[key] as? Int ?: -1).let { if (it in 1..max) it else 0 }
            fun seconds(key: String) = (stored[key] as? Int ?: 0).coerceIn(0, 60) * 1000L
            return VendorSettings(
                TriggerSettings(
                    onTurn = on("AVM_LEFT_RIGHT_START"), onHazard = on("AVM_DOUBLE_FLASH_START"), onDoor = on("AVM_DOOR_START"),
                    radarCm = limit("AVM_RADAR_START_DISTANCE_VIEW", 150), turnMaxSpeed = limit("AVM_TURN_START_AVM_SPEED_LIMIT", 200),
                    closeAboveSpeed = limit("AVM_SPEED_CLOSE_VIEW", 200),
                    reverseHoldMs = seconds("AVM_REVERSE_OUTPUT_DELAY_TIME"), turnHoldMs = seconds("AVM_TURN_OUTPUT_DELAY_TIME"),
                ),
                invertSteering = on("AVM_TRACK_REVERSAL", false),
            )
        }
    }
}
