package com.agate.gamebooster.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameDetectorParserTest {

    @Test
    fun isIgnoredTransitionPackageNameClassifiesSystemAndGamePackagesWithoutIgnoringAuthenticators() {
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.agate.gamebooster.debug"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("com.android.systemui"))
        assertTrue(GameDetectorService.isIgnoredTransitionPackageName("android"))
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
    fun computeUsageEventWindowStartRecoversFromBackwardClockSkewAndBoundsLookback() {
        val now = 1_700_000_010_000L
        assertEquals(0L, GameDetectorService.computeUsageEventWindowStart(0L, 0L))
        assertEquals(now - 2_000L, GameDetectorService.computeUsageEventWindowStart(0L, now))
        assertEquals(now - 2_000L, GameDetectorService.computeUsageEventWindowStart(-50L, now))
        assertEquals(0L, GameDetectorService.computeUsageEventWindowStart(0L, 500L))
        // Normal progression keeps 500ms overlap
        assertEquals(now - 1_500L, GameDetectorService.computeUsageEventWindowStart(now - 1_000L, now))
        // Clamps max lookback to 8 seconds
        assertEquals(now - 8_000L, GameDetectorService.computeUsageEventWindowStart(now - 30_000L, now))
        // Recovers if lastEventTimestampMs jumped ahead > 1s due to NTP/manual clock rollback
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

        // Equal-timestamp tie prefers latest non-ignored event and skips empty names.
        val (pkg3, cursor3) = GameDetectorService.selectLatestForegroundEvent(
            events = sequenceOf(
                "" to 2500L,
                "com.miui.home" to 2500L,
                "com.miHoYo.GenshinImpact" to 2500L,
                "com.example.game.ime" to 2600L
            ),
            lastEventTimestampMs = 2000L
        )
        assertEquals("com.miHoYo.GenshinImpact", pkg3)
        assertEquals(2501L, cursor3)
    }

    @Test
    fun exitProbeLeavesTheNextGameForTheMonitor() {
        val cursor = GameDetectorService.UsageEventCursor()
        cursor.nextMs = 10_001L
        val events = sequenceOf("com.miui.home" to 10_000L, "org.example.gameb" to 12_450L)
        assertEquals("org.example.gameb", cursor.select(events, peekFromMs = 8_500L))
        assertEquals(10_001L, cursor.nextMs)
        assertEquals("org.example.gameb", cursor.select(events))
        assertEquals(12_451L, cursor.nextMs)
        assertNull(cursor.select(events))
    }

    @Test
    fun parseProcCheckResponseHandlesValidNoiseNullsAndMalformedPayloads() {
        val (alive1, fg1) = GameDetectorService.parseProcCheckResponse(
            listOf(
                "WARNING: linker noise",
                """{"alive":["com.miHoYo.GenshinImpact","com.tencent.ig"],"foreground":"com.miHoYo.GenshinImpact"}"""
            )
        )!!
        assertEquals(setOf("com.miHoYo.GenshinImpact", "com.tencent.ig"), alive1)
        assertEquals("com.miHoYo.GenshinImpact", fg1)

        val (aliveNullFg, fgNull) = GameDetectorService.parseProcCheckResponse(
            listOf("""{"alive":["com.tencent.ig","","null"],"foreground":null}""")
        )!!
        assertEquals(setOf("com.tencent.ig"), aliveNullFg)
        assertNull(fgNull)

        val (aliveLiteralNullFg, fgLiteralNull) = GameDetectorService.parseProcCheckResponse(
            listOf("""{"alive":[],"foreground":"null"}""")
        )!!
        assertTrue(aliveLiteralNullFg.isEmpty())
        assertNull(fgLiteralNull)

        assertNull(GameDetectorService.parseProcCheckResponse(emptyList()))
        assertNull(GameDetectorService.parseProcCheckResponse(listOf("{corrupt")))
        assertFalse(GameDetectorService.isPackageVisibleOrResumedTaskViaRoot("   "))
    }

    @Test
    fun restartKeepsTargetsAndManualSessionsMonitored() {
        assertTrue(GameDetectorService.shouldMonitor(hasTargets = true, hasSession = false))
        assertTrue(GameDetectorService.shouldMonitor(hasTargets = false, hasSession = true))
        assertFalse(GameDetectorService.shouldMonitor(hasTargets = false, hasSession = false))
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
