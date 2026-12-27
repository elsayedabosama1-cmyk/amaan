package com.amaan.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The camera state machine on a plain JVM. These tests are the reason [CameraOwner] exists as its
 * own object: the bugs that hurt were all ordering bugs (two binds at once, a capture stealing the
 * camera from a stream, a release that never happened), and they can be pinned down here without
 * a phone or a camera.
 */
class CameraOwnerTest {

    private class FakeBinding(var openResult: Boolean = true, var captureResult: String? = "/tmp/a.jpg") : CameraOwner.Binding {
        var opens = 0
        var closes = 0
        var lastFront: Boolean? = null
        override var lastError: String = ""

        override fun open(front: Boolean): Boolean {
            opens++
            lastFront = front
            return openResult
        }

        override fun capture(): String? = captureResult

        override fun close() {
            closes++
        }
    }

    @Test
    fun captureTakesAndFreesTheCamera() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertEquals(CameraOwner.State.IDLE, owner.state)

        assertTrue(owner.beginCapture(front = true))
        assertEquals(CameraOwner.State.CAPTURING, owner.state)
        assertEquals(CameraOwner.Kind.CAPTURE, owner.kind)
        assertEquals(true, b.lastFront)

        assertEquals("/tmp/a.jpg", owner.endCapture("/tmp/a.jpg"))
        assertEquals(CameraOwner.State.IDLE, owner.state)
        assertNull(owner.kind)
        assertEquals(1, b.opens)
        assertEquals(1, b.closes)
    }

    @Test
    fun aSecondCaptureIsRefusedWhileTheFirstIsRunning() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.beginCapture(front = false))

        assertFalse(owner.beginCapture(front = false))
        assertEquals(CameraOwner.State.CAPTURING, owner.state)
        assertEquals(1, b.opens)
        assertTrue(owner.lastError.isNotBlank())
    }

    @Test
    fun aCaptureIsRefusedWhileAStreamRuns() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.beginStream(front = true))

        assertFalse(owner.beginCapture(front = true))
        assertEquals(CameraOwner.State.STREAMING, owner.state)
        assertEquals(1, b.opens)
        assertTrue(owner.lastError.contains("بث"))
    }

    @Test
    fun aStreamIsRefusedWhileACaptureRuns() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.beginCapture(front = true))

        assertFalse(owner.beginStream(front = true))
        assertEquals(CameraOwner.State.CAPTURING, owner.state)
        assertEquals(1, b.opens)
    }

    @Test
    fun endingAStreamFreesTheCameraOnce() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.beginStream(front = true))

        owner.endStream()
        assertEquals(CameraOwner.State.IDLE, owner.state)
        assertEquals(1, b.closes)

        // A second end is a no-op, not a second unbind.
        owner.endStream()
        assertEquals(1, b.closes)
    }

    @Test
    fun aFailedOpenStaysVisibleInErrorUntilReleased() {
        val b = FakeBinding(openResult = false)
        b.lastError = "أندرويد منع الكاميرا"
        val owner = CameraOwner(b)

        assertFalse(owner.beginCapture(front = true))
        assertEquals(CameraOwner.State.ERROR, owner.state)
        assertNull(owner.kind)
        assertTrue(owner.lastError.contains("أندرويد منع الكاميرا"))
        assertEquals(1, b.closes)
        assertTrue(owner.statusLine().contains("خطأ"))

        owner.release()
        assertEquals(CameraOwner.State.IDLE, owner.state)
        assertEquals(1, b.closes)
    }

    @Test
    fun aFailedCaptureKeepsTheReasonAndFreesTheCamera() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.beginCapture(front = true))
        b.lastError = "التقاط الصورة فشل"

        assertNull(owner.endCapture(null))
        assertEquals(CameraOwner.State.IDLE, owner.state)
        assertEquals("التقاط الصورة فشل", owner.lastError)
        assertEquals(1, b.closes)
    }

    @Test
    fun releaseFromIdleDoesNothing() {
        val b = FakeBinding()
        val owner = CameraOwner(b)

        owner.release()
        assertEquals(CameraOwner.State.IDLE, owner.state)
        assertEquals(0, b.opens)
        assertEquals(0, b.closes)
    }

    @Test
    fun theStatusLineAlwaysSaysSomething() {
        val b = FakeBinding()
        val owner = CameraOwner(b)
        assertTrue(owner.statusLine().isNotBlank())

        assertTrue(owner.beginStream(front = false))
        assertTrue(owner.statusLine().contains("بث"))

        owner.endStream()
        assertEquals("الكاميرا فاضية", owner.statusLine())
    }
}
