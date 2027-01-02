package com.viewer360.core

/**
 * The car in its surroundings as AirCarLauncher shows it at low speed: seen from behind while it goes ahead, and from
 * [back] in reverse gear. The launcher chooses where from, and what the car looks like.
 */
data class ParkingView(
    val ahead: PhotoView,
    val back: PhotoView,
    val paint: Rgba,
    val plate: NumberPlate = NumberPlate(),
    /** Where the picture of the rear camera goes in reverse gear, null for nowhere. */
    val inset: Pane? = null,
)
