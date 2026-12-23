package com.manu.reader

import kotlin.math.abs

/** Discrete pitch values, with finer control around the normal pitch. */
internal object VoicePitchScale {
    private val values = (5..9).map { it / 10f } +
        (1..8).map { (900 + it * 25) / 1000f } +
        (12..20).map { it / 10f }

    val lastIndex: Int get() = values.lastIndex

    fun pitchAt(index: Int): Float = values[index]

    fun nearestIndex(pitch: Float): Int = values.indices.minBy { abs(values[it] - pitch) }
}