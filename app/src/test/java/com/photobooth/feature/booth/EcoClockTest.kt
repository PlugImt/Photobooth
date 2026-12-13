package com.photobooth.feature.booth

import org.junit.Assert.assertEquals
import org.junit.Test

class EcoClockTest {
    @Test
    fun pingPongGoesUpThenDown() {
        assertEquals(0f, pingPong(0, 1000), 1e-6f)
        assertEquals(0.5f, pingPong(500, 1000), 1e-6f)
        assertEquals(1f, pingPong(1000, 1000), 1e-6f)
        assertEquals(0.5f, pingPong(1500, 1000), 1e-6f)
        assertEquals(0f, pingPong(2000, 1000), 1e-6f)
    }

    @Test
    fun sawtoothWraps() {
        assertEquals(0.25f, sawtooth(250, 1000), 1e-6f)
        assertEquals(0.25f, sawtooth(1250, 1000), 1e-6f)
    }
}
