package com.photobooth.camera.ptp

import com.photobooth.camera.CameraIssue
import com.photobooth.camera.CameraSetupException
import com.photobooth.camera.issueOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

class EosPropValueTest {
    private fun record(type: Int, vararg ints: Int): ByteArray {
        val b = ByteBuffer.allocate(8 + ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(8 + ints.size * 4).putInt(type)
        ints.forEach { b.putInt(it) }
        return b.array()
    }

    @Test
    fun readsModeDialFromGetEventReply() {
        val data = record(0xC189, 0xD101, 5) + record(0xC189, CanonEos.PROP_AE_MODE, CanonEos.AE_MODE_MOVIE) + record(0, 0)
        assertEquals(CanonEos.AE_MODE_MOVIE, eosPropValue(data, data.size, CanonEos.PROP_AE_MODE))
    }

    @Test
    fun missingPropertyIsNull() {
        val data = record(0xC189, 0xD101, 5) + record(0, 0)
        assertNull(eosPropValue(data, data.size, CanonEos.PROP_AE_MODE))
    }

    @Test
    fun truncatedReplyStopsSafely() {
        val data = record(0xC189, CanonEos.PROP_AE_MODE, 3)
        assertNull(eosPropValue(data, data.size - 4, CanonEos.PROP_AE_MODE))
    }

    @Test
    fun issueFoundThroughCauses() {
        val e = IOException("wrapped", CameraSetupException(CameraIssue.NOT_RESPONDING, "asleep"))
        assertEquals(CameraIssue.NOT_RESPONDING, issueOf(e))
        assertNull(issueOf(IOException("plain")))
    }
}
