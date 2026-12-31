package com.viewer360.core

/** What the surfaces of the stored car model are made of. The order is part of the file format. */
enum class AylaMaterial(
    internal val colour: Rgba,
    /** Share of the surroundings reflected when looking straight at it. */
    internal val mirror: Float = 0f,
    /** 1 shines by itself. */
    internal val glow: Float = 0f,
) {
    PAINT(Rgba(1f, 0f, 0f), 0.06f),
    PIANO(Rgba(0.035f, 0.036f, 0.042f), 0.05f),
    TRIM(Rgba(0.095f, 0.097f, 0.105f), 0.008f),
    GLASS(Rgba(0.045f, 0.055f, 0.065f), 0.085f),
    CHROME(Rgba(0.62f, 0.64f, 0.67f), 0.55f),
    GAP(Rgba(0.02f, 0.015f, 0.015f)),
    WELL(Rgba(0.022f, 0.022f, 0.025f)),
    LAMP_INSIDE(Rgba(0.10f, 0.105f, 0.12f), 0.07f),
    LAMP_REFLECTOR(Rgba(0.60f, 0.63f, 0.68f), 0.32f),
    LAMP_LENS(Rgba(0.25f, 0.27f, 0.31f), 0.24f),
    LED(Rgba(0.96f, 0.98f, 1f), 0f, 1f),
    INDICATOR_LEFT(Rgba(0.60f, 0.60f, 0.62f), 0.12f),
    INDICATOR_RIGHT(Rgba(0.60f, 0.60f, 0.62f), 0.12f),
    TAIL_DARK(Rgba(0.30f, 0.015f, 0.03f), 0.07f),
    TAIL_RED(Rgba(0.62f, 0.03f, 0.04f), 0.07f),
    TAIL_GLOW(Rgba(1f, 0.20f, 0.12f), 0f, 0.85f),
    REVERSE(Rgba(0.66f, 0.66f, 0.68f), 0.14f),
    PLATE(Rgba(0.03f, 0.03f, 0.035f), 0.02f),
    PLATE_TEXT(Rgba(0.80f, 0.80f, 0.80f)),
    TYRE(Rgba(0.055f, 0.055f, 0.060f), 0.004f),
    ALLOY(Rgba(0.90f, 0.91f, 0.93f), 0.16f),
    ALLOY_BLACK(Rgba(0.045f, 0.045f, 0.052f), 0.05f),
    BRAKE(Rgba(0.26f, 0.26f, 0.27f), 0.10f),
    ALERT(Rgba(0.98f, 0.12f, 0.10f), 0f, 0.8f),
}
