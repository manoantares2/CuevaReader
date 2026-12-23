package com.manu.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class VoicePitchScaleTest {
    @Test fun scaleHasFineStepsAroundNormalAndTenthsElsewhere() {
        val expected = listOf(
            0.5f, 0.6f, 0.7f, 0.8f, 0.9f,
            0.925f, 0.95f, 0.975f, 1f, 1.025f, 1.05f, 1.075f, 1.1f,
            1.2f, 1.3f, 1.4f, 1.5f, 1.6f, 1.7f, 1.8f, 1.9f, 2f,
        )
        assertEquals(expected.lastIndex, VoicePitchScale.lastIndex)
        expected.forEachIndexed { index, pitch ->
            assertEquals(pitch, VoicePitchScale.pitchAt(index), 0.00001f)
            assertEquals(index, VoicePitchScale.nearestIndex(pitch))
        }
    }

    @Test fun nearestPositionHandlesExistingValuesAndBounds() {
        assertEquals(0, VoicePitchScale.nearestIndex(0f))
        assertEquals(VoicePitchScale.lastIndex, VoicePitchScale.nearestIndex(3f))
        assertEquals(0.925f, VoicePitchScale.pitchAt(VoicePitchScale.nearestIndex(0.93f)), 0.00001f)
        assertEquals(1.075f, VoicePitchScale.pitchAt(VoicePitchScale.nearestIndex(1.08f)), 0.00001f)
        assertEquals(1.2f, VoicePitchScale.pitchAt(VoicePitchScale.nearestIndex(1.19f)), 0.00001f)
    }
}