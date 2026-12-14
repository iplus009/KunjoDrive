package com.novo.drive.core.media

import android.util.Rational
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PipControllerTest {

    @Test
    fun `per-activity state isolates MainActivity and IplusPlayerActivity`() {
        val controller = PipController(supported = true)
        val mainActivity = Any()
        val playerActivity = Any()
        val mainOwner = Any()
        val playerOwner = Any()
        val ratio = Rational(16, 9)

        controller.setActiveHost(mainActivity)
        controller.offerVideo(mainActivity, mainOwner, ratio, isPlaying = true)
        assertTrue(controller.availableFor(mainActivity).value)
        assertTrue(controller.available.value)

        // Standalone player activity opens, enables secure window, enters PiP, then unregisters
        controller.setActiveHost(playerActivity)
        controller.offerVideo(playerActivity, playerOwner, ratio, isPlaying = true)
        controller.setSecureWindow(playerActivity, true)
        controller.onModeChanged(playerActivity, true)

        assertFalse(controller.availableFor(playerActivity).value)
        assertTrue(controller.inPipModeFor(playerActivity).value)
        // MainActivity's state must remain untouched
        assertTrue(controller.availableFor(mainActivity).value)
        assertFalse(controller.inPipModeFor(mainActivity).value)

        controller.unregister(playerActivity)
        controller.setActiveHost(mainActivity)
        assertTrue(controller.available.value)
        assertFalse(controller.inPipMode.value)
    }

    @Test
    fun `auto-PiP is blocked when playback is paused while manual PiP stays allowed`() {
        val controller = PipController(supported = true)
        val host = Any()
        val owner = Any()
        val ratio = Rational(16, 9)

        controller.offerVideo(host, owner, ratio, isPlaying = false)
        assertTrue("Manual PiP should still be available when paused", controller.canEnter(host))
        assertFalse("Auto-PiP must be blocked when paused", controller.canAutoEnter(host))

        controller.setPlaying(host, owner, isPlaying = true)
        assertTrue("Auto-PiP should be allowed while playing", controller.canAutoEnter(host))
    }

    @Test
    fun `clearing ratio from a non-owner does not revoke active PiP`() {
        val controller = PipController(supported = true)
        val host = Any()
        val activeOwner = Any()
        val staleOwner = Any()

        controller.offerVideo(host, activeOwner, Rational(16, 9), isPlaying = true)
        controller.offerVideo(host, staleOwner, null, isPlaying = false)

        assertTrue(controller.canEnter(host))
        assertTrue(controller.canAutoEnter(host))

        controller.offerVideo(host, activeOwner, null, isPlaying = false)
        assertFalse(controller.canEnter(host))
    }

    @Test
    fun `unsupported device never allows manual or auto PiP`() {
        val controller = PipController(supported = false)
        val host = Any()
        controller.offerVideo(host, Any(), Rational(16, 9), isPlaying = true)

        assertFalse(controller.canEnter(host))
        assertFalse(controller.canAutoEnter(host))
    }
}
