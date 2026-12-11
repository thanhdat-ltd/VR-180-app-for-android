package com.example.vr180player

/** User adjustments on top of the Cardboard 2 viewer profile; 1 means unchanged. */
data class LensSettings(
    val distortion: Float = 1f,
    val spacing: Float = 1f,
    val zoom: Float = 1f,
)
