package com.example.vr180player

/** User adjustments on top of the Cardboard 2 viewer profile; the defaults mean unchanged. */
data class LensSettings(
    val distortion: Float = 1f,
    val spacing: Float = 1f,
    val zoom: Float = 1f,
    /** Degrees the two pictures are slid apart to push the 3D scene further away. */
    val depth: Float = 0f,
    /** Show both eyes the same picture, without 3D. */
    val flat: Boolean = false,
)
