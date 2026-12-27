package com.agate.gamebooster.floating

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingDaemonProtocolTest {

    @Test
    fun touchCommandFormatAndParseRoundTrip() {
        val wire = FloatingDaemonProtocol.formatTouch(
            displayId = 7,
            action = 2,
            x = 345.75f,
            y = 612.25f,
            downTimeMs = 100500L,
            eventTimeMs = 100548L
        )
        assertEquals("TOUCH 7 2 345.75 612.25 100500 100548", wire)

        val parsed = FloatingDaemonProtocol.parseCommand(wire) as FloatingDaemonProtocol.Command.Touch
        assertEquals(7, parsed.displayId)
        assertEquals(2, parsed.action)
        assertEquals(345.75f, parsed.x, 0.01f)
        assertEquals(612.25f, parsed.y, 0.01f)
        assertEquals(100500L, parsed.downTimeMs)
        assertEquals(100548L, parsed.eventTimeMs)
    }

    @Test
    fun multiTouchCommandFormatAndParseRoundTrip() {
        val pointers = listOf(
            FloatingDaemonProtocol.PointerSample(id = 0, x = 120.5f, y = 240.0f),
            FloatingDaemonProtocol.PointerSample(id = 3, x = 410.25f, y = 510.75f)
        )
        // ACTION_POINTER_DOWN for index 1 = (1 << 8) | 5 = 261
        val wire = FloatingDaemonProtocol.formatMultiTouch(
            displayId = 4,
            action = 261,
            downTimeMs = 55000L,
            eventTimeMs = 55032L,
            pointers = pointers
        )
        assertEquals("MTOUCH 4 261 55000 55032 2 0 120.50 240.00 3 410.25 510.75", wire)

        val parsed = FloatingDaemonProtocol.parseCommand(wire) as FloatingDaemonProtocol.Command.MultiTouch
        assertEquals(4, parsed.displayId)
        assertEquals(261, parsed.action)
        assertEquals(55000L, parsed.downTimeMs)
        assertEquals(55032L, parsed.eventTimeMs)
        assertEquals(2, parsed.pointers.size)
        assertEquals(0, parsed.pointers[0].id)
        assertEquals(120.5f, parsed.pointers[0].x, 0.01f)
        assertEquals(3, parsed.pointers[1].id)
        assertEquals(510.75f, parsed.pointers[1].y, 0.01f)
    }

    @Test
    fun multiTouchSingleNonZeroPointerIdPreservesIdOnRelease() {
        // After lifting finger id=0 during a 2-finger gesture, finger id=1 remains as pointerCount=1.
        val wire = FloatingDaemonProtocol.formatMultiTouch(
            displayId = 4,
            action = 1, // ACTION_UP
            downTimeMs = 55000L,
            eventTimeMs = 55110L,
            pointers = listOf(FloatingDaemonProtocol.PointerSample(id = 1, x = 415.0f, y = 520.0f))
        )
        assertEquals("MTOUCH 4 1 55000 55110 1 1 415.00 520.00", wire)

        val parsed = FloatingDaemonProtocol.parseCommand(wire) as FloatingDaemonProtocol.Command.MultiTouch
        assertEquals(4, parsed.displayId)
        assertEquals(1, parsed.action)
        assertEquals(1, parsed.pointers.size)
        assertEquals(1, parsed.pointers[0].id)
        assertEquals(415.0f, parsed.pointers[0].x, 0.01f)
        assertEquals(520.0f, parsed.pointers[0].y, 0.01f)
    }

    @Test
    fun keyLaunchPingQuitFormatAndParseRoundTrip() {
        val keyWire = FloatingDaemonProtocol.formatKey(displayId = 5, keyCode = 4)
        assertEquals("KEY 5 4", keyWire)
        assertEquals(
            FloatingDaemonProtocol.Command.Key(displayId = 5, keyCode = 4),
            FloatingDaemonProtocol.parseCommand(keyWire)
        )

        val launchWire = FloatingDaemonProtocol.formatLaunch(5, "com.whatsapp/.Main")
        assertEquals("LAUNCH 5 com.whatsapp/.Main", launchWire)
        assertEquals(
            FloatingDaemonProtocol.Command.Launch(5, "com.whatsapp/.Main"),
            FloatingDaemonProtocol.parseCommand(launchWire)
        )

        assertEquals(FloatingDaemonProtocol.Command.Ping, FloatingDaemonProtocol.parseCommand("  ping "))
        assertEquals(FloatingDaemonProtocol.Command.Quit, FloatingDaemonProtocol.parseCommand("QUIT"))
    }

    @Test
    fun parseCommandRejectsMalformedAndUnsafeInputs() {
        assertNull(FloatingDaemonProtocol.parseCommand(null))
        assertNull(FloatingDaemonProtocol.parseCommand(""))
        assertNull(FloatingDaemonProtocol.parseCommand("UNKNOWN 1 2"))
        assertNull(FloatingDaemonProtocol.parseCommand("TOUCH 5 0 100")) // missing fields
        assertNull(FloatingDaemonProtocol.parseCommand("TOUCH 5 0 NaN 100 1 2"))
        assertNull(FloatingDaemonProtocol.parseCommand("MTOUCH 5 2 10 20 0")) // zero pointers
        assertNull(FloatingDaemonProtocol.parseCommand("MTOUCH 5 2 10 20 11 0 1 2")) // > 10 pointers
        assertNull(FloatingDaemonProtocol.parseCommand("MTOUCH 5 2 10 20 2 0 10 20")) // truncated pointer
        assertNull(FloatingDaemonProtocol.parseCommand("KEY abc 4"))
        // Shell injection attempt in LAUNCH component must be rejected
        assertNull(FloatingDaemonProtocol.parseCommand("LAUNCH 5 com.app/.Main;rm"))
        assertFalse(FloatingDaemonProtocol.isValidComponentName("com.app/.Main && id"))
        assertFalse(FloatingDaemonProtocol.isValidPackageName("bad;pkg"))
        assertTrue(FloatingDaemonProtocol.isValidPackageName("com.whatsapp"))
        assertTrue(FloatingDaemonProtocol.isValidComponentName("org.telegram.messenger/org.telegram.ui.LaunchActivity"))
    }

    @Test
    fun evaluateAmStartResultDistinguishesSuccessWarningsAndErrors() {
        val cleanOk = FloatingDaemonProtocol.evaluateAmStartResult(
            exitCode = 0,
            output = "Starting: Intent { cmp=com.whatsapp/.Main }"
        )
        assertTrue(cleanOk.success)

        // Benign warning when delivering to already-running top instance must still count as success
        val warningOk = FloatingDaemonProtocol.evaluateAmStartResult(
            exitCode = 0,
            output = "Starting: Intent { cmp=com.whatsapp/.Main }\nWarning: Activity not started, intent has been delivered to currently running top-most instance."
        )
        assertTrue(warningOk.success)

        val secErr = FloatingDaemonProtocol.evaluateAmStartResult(
            exitCode = 0,
            output = "java.lang.SecurityException: Permission Denial: starting Intent on display 7"
        )
        assertFalse(secErr.success)

        val missingActivity = FloatingDaemonProtocol.evaluateAmStartResult(
            exitCode = 0,
            output = "Error type 3\nError: Activity class {com.foo/com.foo.Bar} does not exist."
        )
        assertFalse(missingActivity.success)

        val nonZero = FloatingDaemonProtocol.evaluateAmStartResult(
            exitCode = 1,
            output = "Starting: Intent {}"
        )
        assertFalse(nonZero.success)
    }

    @Test
    fun launchResponseFormattingAndParsingSanitizeNewlines() {
        val okLine = FloatingDaemonProtocol.formatLaunchOk(9)
        assertEquals("LAUNCH_OK 9", okLine)
        assertTrue(FloatingDaemonProtocol.parseLaunchResponse(okLine)?.success == true)

        val errLine = FloatingDaemonProtocol.formatLaunchErr("SecurityException:\nline2\rline3")
        assertFalse(errLine.contains('\n'))
        assertFalse(errLine.contains('\r'))
        val parsedErr = FloatingDaemonProtocol.parseLaunchResponse(errLine)
        assertFalse(parsedErr?.success ?: true)
        assertTrue(parsedErr?.reason?.contains("SecurityException:") == true)
    }

    @Test
    fun virtualDisplayFlagTiersDegradeFromTrustedTouchToPublicOwnContentOnly() {
        val tiers = VirtualDisplayFactory.FLAG_TIERS
        assertTrue(tiers.size >= 3)

        // First tier tries TRUSTED + SUPPORTS_TOUCH + PUBLIC + OWN_CONTENT_ONLY
        val first = tiers.first().flags
        assertTrue((first and VirtualDisplayFactory.FLAG_TRUSTED) != 0)
        assertTrue((first and VirtualDisplayFactory.FLAG_SUPPORTS_TOUCH) != 0)
        assertTrue((first and VirtualDisplayFactory.FLAG_PUBLIC) != 0)
        assertTrue((first and VirtualDisplayFactory.FLAG_OWN_CONTENT_ONLY) != 0)

        // Second tier drops TRUSTED while keeping SUPPORTS_TOUCH
        val second = tiers[1].flags
        assertEquals(0, second and VirtualDisplayFactory.FLAG_TRUSTED)
        assertTrue((second and VirtualDisplayFactory.FLAG_SUPPORTS_TOUCH) != 0)

        // Every tier MUST include PUBLIC and OWN_CONTENT_ONLY so it never mirrors the default display
        for (tier in tiers) {
            assertTrue("${tier.label} missing PUBLIC", (tier.flags and VirtualDisplayFactory.FLAG_PUBLIC) != 0)
            assertTrue(
                "${tier.label} missing OWN_CONTENT_ONLY",
                (tier.flags and VirtualDisplayFactory.FLAG_OWN_CONTENT_ONLY) != 0
            )
        }
    }
}
