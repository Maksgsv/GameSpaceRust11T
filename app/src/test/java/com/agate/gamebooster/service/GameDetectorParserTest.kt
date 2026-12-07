package com.agate.gamebooster.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDetectorParserTest {

    @Test
    fun parseForegroundWindowStatePrefersNonIgnoredCurrentFocusOverFocusedApp() {
        val dumpsysOutput = """
            mCurrentFocus=Window{1a2b3c u0 com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity}
            mFocusedApp=ActivityRecord{9d8e7f u0 com.miui.home/.launcher.Launcher t12}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertEquals("com.miHoYo.GenshinImpact", pkg)
        assertFalse(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateFallsBackToFocusedAppWhenCurrentFocusIsIgnored() {
        val dumpsysOutput = """
            mCurrentFocus=Window{111 u0 com.google.android.inputmethod.latin/com.android.inputmethod.latin.LatinIME}
            mFocusedApp=ActivityRecord{222 u0 com.tencent.ig/com.epicgames.ue4.SplashActivity t44}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertEquals("com.tencent.ig", pkg)
        assertFalse(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateMarksSelfFocusedWhenOnlyInCurrentFocus() {
        val dumpsysOutput = """
            mCurrentFocus=Window{333 u0 com.agate.gamebooster/.ui.MainActivity}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertNull(pkg)
        assertTrue(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateMarksSelfFocusedInFocusedApp() {
        val dumpsysOutput = """
            mCurrentFocus=Window{444 u0 com.android.systemui/NotificationShade}
            mFocusedApp=ActivityRecord{555 u0 com.agate.gamebooster/.ui.MainActivity t9}
        """.trimIndent()

        val (pkg, selfFocused) = GameDetectorService.parseForegroundWindowState(
            focusOutput = dumpsysOutput,
            selfPackageName = "com.agate.gamebooster"
        )

        assertNull(pkg)
        assertTrue(selfFocused)
    }

    @Test
    fun parseForegroundWindowStateHandlesBlankAndMalformedOutput() {
        assertEquals(null to false, GameDetectorService.parseForegroundWindowState("", "com.agate.gamebooster"))
        assertEquals(null to false, GameDetectorService.parseForegroundWindowState("   \n  ", "com.agate.gamebooster"))
        assertEquals(
            null to false,
            GameDetectorService.parseForegroundWindowState("mCurrentFocus=null\nmFocusedApp=none", "com.agate.gamebooster")
        )
    }

    @Test
    fun isIgnoredTransitionPackageNameClassifiesSystemAndGamePackagesWithoutIgnoringAuthenticators() {
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster.debug"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.android.systemui"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.android.webview"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.google.android.webview"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.touchtype.swiftkey.keyboard"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.vendor.inputmethod.pinyin"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.game.ime"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.oauth.login"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.example.sso.auth"))

        // Unrelated authenticator/author/timer apps must NOT be falsely ignored
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.google.android.apps.authenticator2"))
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.authy.authy"))
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.microsoft.azureauthenticator"))
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.example.imessage"))

        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.miHoYo.GenshinImpact"))
        assertFalse(GameDetectorService.isIgnoredTransitionPackageName("com.mobile.legends"))
    }

    @Test
    fun computeUsageEventWindowStartRecoversFromBackwardClockSkew() {
        val now = 1_700_000_010_000L
        assertEquals(now - 2_000L, GameDetectorService.computeUsageEventWindowStart(0L, now))
        assertEquals(now - 2_000L, GameDetectorService.computeUsageEventWindowStart(-50L, now))
        // Normal progression
        assertEquals(now - 1_500L, GameDetectorService.computeUsageEventWindowStart(now - 1_000L, now))
        // Clamps max lookback to 8 seconds
        assertEquals(now - 8_000L, GameDetectorService.computeUsageEventWindowStart(now - 30_000L, now))
        // Recovers if lastEventTimestampMs jumped ahead due to NTP/manual clock rollback
        assertEquals(now - 2_000L, GameDetectorService.computeUsageEventWindowStart(now + 60_000L, now))
    }

    @Test
    fun selectLatestForegroundEventSkipsIgnoredPackagesAndAdvancesEqualTimestampCursor() {
        // Launcher exit at t=1000 followed by SystemUI at t=1100 must NOT mask the launcher exit.
        val (pkg1, cursor1) = GameDetectorService.selectLatestForegroundEvent(
            events = sequenceOf(
                "com.miui.home" to 1000L,
                "com.android.systemui" to 1100L,
                "com.agate.gamebooster" to 1200L
            ),
            lastEventTimestampMs = 1000L
        )
        assertEquals("com.miui.home", pkg1)
        // Exact-timestamp match (1000 == lastEventTimestampMs) must advance to 1001 to prevent replay.
        assertEquals(1001L, cursor1)

        // Re-querying the exact same batch with cursor1 must not replay com.miui.home.
        val (pkg2, cursor2) = GameDetectorService.selectLatestForegroundEvent(
            events = sequenceOf(
                "com.miui.home" to 1000L,
                "com.android.systemui" to 1100L
            ),
            lastEventTimestampMs = cursor1
        )
        assertNull(pkg2)
        assertEquals(cursor1, cursor2)
    }

    @Test
    fun isPackageVisibleInActivityDumpMatchesVisibleWindowsAndRejectsStoppedEntries() {
        val dumpBehindFreeform = """
            Window #1 Window{aaa u0 com.whatsapp/.HomeActivity} windowingMode=5
            Window #2 Window{bbb u0 com.miHoYo.GenshinImpact/com.miHoYo.GetMobileInfo.MainActivity}
            mResumedActivity: ActivityRecord{ccc u0 com.whatsapp/.HomeActivity t88}
        """.trimIndent()
        assertTrue(GameDetectorService.isPackageVisibleInActivityDump(dumpBehindFreeform, "com.miHoYo.GenshinImpact"))
        assertTrue(GameDetectorService.isPackageVisibleInActivityDump(dumpBehindFreeform, "com.whatsapp"))
        assertFalse(GameDetectorService.isPackageVisibleInActivityDump(dumpBehindFreeform, "com.miHoYo.Genshin"))

        val stoppedDump = """
            ActivityRecord{ddd u0 com.tencent.ig/.MainActivity t12 visible=false state=STOPPED}
            Window{eee u0 com.tencent.ig/.MainActivity mViewVisibility=0x8}
            ActivityRecord{fff u0 com.tencent.ig/.SplashActivity finishing=true}
        """.trimIndent()
        assertFalse(GameDetectorService.isPackageVisibleInActivityDump(stoppedDump, "com.tencent.ig"))
    }

    @Test
    fun thermalSafetyTrackerEnforcesPerSensorBlindStreaksWhenThermalBypassActive() {
        val tracker = ThermalSafetyTracker(hotLimit = 2, unreadableLimit = 3)

        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(49.0f, 70.0f, 48.0f, 85.0f))
        assertEquals(1, tracker.consecutiveHotReadings)
        assertEquals(ThermalSafetyDecision.TRIP_HOT, tracker.recordReading(49.5f, 70.0f, 48.0f, 85.0f))

        // Cool readings on both sensors clear hot & blind streaks
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(40.0f, 70.0f, 48.0f, 85.0f))
        assertEquals(0, tracker.consecutiveHotReadings)
        assertEquals(0, tracker.consecutiveUnreadableReadings)

        // Dead SoC sensor with valid battery sensor MUST still trip fail-closed after 3 ticks
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(38.0f, -1f, 48.0f, 85.0f, requireSoc = true))
        assertEquals(1, tracker.consecutiveSocUnreadable)
        assertEquals(0, tracker.consecutiveBatUnreadable)
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(38.5f, Float.NaN, 48.0f, 85.0f, requireSoc = true))
        assertEquals(2, tracker.consecutiveSocUnreadable)
        assertEquals(ThermalSafetyDecision.TRIP_UNREADABLE, tracker.recordReading(39.0f, 0f, 48.0f, 85.0f, requireSoc = true))
        assertEquals(3, tracker.consecutiveUnreadableReadings)

        // Both valid cool readings clear per-sensor blind streak
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(38.0f, 68.0f, 48.0f, 85.0f, requireSoc = true))
        assertEquals(0, tracker.consecutiveSocUnreadable)
        assertEquals(0, tracker.consecutiveBatUnreadable)
        assertEquals(0, tracker.consecutiveUnreadableReadings)

        // Dead battery sensor with valid SoC sensor also trips fail-closed when requireSoc = true
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(-1f, 68.0f, 48.0f, 85.0f, requireSoc = true))
        assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(0f, 69.0f, 48.0f, 85.0f, requireSoc = true))
        assertEquals(ThermalSafetyDecision.TRIP_UNREADABLE, tracker.recordReading(Float.NaN, 70.0f, 48.0f, 85.0f, requireSoc = true))

        // When requireSoc = false, single valid sensor avoids tripping
        tracker.reset()
        repeat(4) {
            assertEquals(ThermalSafetyDecision.NONE, tracker.recordReading(38.0f, -1f, 48.0f, 85.0f, requireSoc = false))
        }
        assertEquals(0, tracker.consecutiveUnreadableReadings)
    }

    @Test
    fun directJniCooldownToleratesTransientFailuresAndReprobesAfterTimeout() {
        GameSpaceNative.resetDirectJniStateForTest()
        try {
            assertTrue(GameSpaceNative.isDirectJniAllowed(1_000L))
            GameSpaceNative.recordDirectJniFailure(1_000L)
            GameSpaceNative.recordDirectJniFailure(2_000L)
            assertTrue(GameSpaceNative.isDirectJniAllowed(2_500L))

            // Success resets failure counter
            GameSpaceNative.recordDirectJniSuccess()
            GameSpaceNative.recordDirectJniFailure(3_000L)
            assertTrue(GameSpaceNative.isDirectJniAllowed(3_100L))

            // 3 consecutive failures trigger 60s cooldown
            GameSpaceNative.recordDirectJniFailure(4_000L)
            GameSpaceNative.recordDirectJniFailure(5_000L)
            assertFalse(GameSpaceNative.isDirectJniAllowed(5_001L))
            assertFalse(GameSpaceNative.isDirectJniAllowed(5_000L + GameSpaceNative.JNI_RETRY_COOLDOWN_MS - 1L))

            // Re-enables once cooldown elapses
            assertTrue(GameSpaceNative.isDirectJniAllowed(5_000L + GameSpaceNative.JNI_RETRY_COOLDOWN_MS))
        } finally {
            GameSpaceNative.resetDirectJniStateForTest()
        }
    }
}
