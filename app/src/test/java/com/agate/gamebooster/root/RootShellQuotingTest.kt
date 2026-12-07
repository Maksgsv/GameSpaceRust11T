package com.agate.gamebooster.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellQuotingTest {

    @Test
    fun safelyQuotesSingleQuotesAndShellMetacharacters() {
        assertEquals("'simple'", RootManager.quoteShellArg("simple"))
        assertEquals("'a'\"'\"'b'", RootManager.quoteShellArg("a'b"))
        assertEquals("'\$(rm -rf /);`id`'", RootManager.quoteShellArg("\$(rm -rf /);`id`"))
        assertEquals("'com.pkg/com.pkg.Main\$Inner'", RootManager.quoteShellArg("com.pkg/com.pkg.Main\$Inner"))
    }

    @Test
    fun quotesEmptyStringsNewlinesAndStripsNulBytes() {
        assertEquals("''", RootManager.quoteShellArg(""))
        assertEquals("'line1\nline2\ttab'", RootManager.quoteShellArg("line1\nline2\ttab"))
        assertEquals("'abcdef'", RootManager.quoteShellArg("abc\u0000def"))
        assertEquals("''", RootManager.quoteShellArg("\u0000\u0000"))
        assertEquals("'a'\"'\"'b'", RootManager.quoteShellArg("a\u0000'b\u0000"))
    }

    @Test
    fun usageMonitorSetupCommandUsesSetFAndDynamicPackageAndUserFlag() {
        assertEquals(0, UsageMonitorHelper.resolveCurrentUserId(10_234))
        assertEquals(10, UsageMonitorHelper.resolveCurrentUserId(1_010_234))
        assertEquals(0, UsageMonitorHelper.resolveCurrentUserId(-1))

        val cmd = UsageMonitorHelper.buildSetupCommand("com.agate.gamebooster.debug", userId = 10)
        assertTrue(cmd.contains("set -f"))
        assertTrue(cmd.contains("set +f"))
        assertTrue(cmd.contains("'com.agate.gamebooster.debug/com.agate.gamebooster.service.GameDetectorService'"))
        assertTrue(cmd.contains("cmd appops set --user 10 'com.agate.gamebooster.debug' GET_USAGE_STATS allow"))
        assertTrue(cmd.contains("cmd appops set --user 10 'com.agate.gamebooster.debug' SYSTEM_ALERT_WINDOW allow"))
        assertTrue(cmd.contains("pm grant --user 10 'com.agate.gamebooster.debug' android.permission.POST_NOTIFICATIONS"))
        assertTrue(cmd.contains("settings --user 10 get secure enabled_accessibility_services"))
        assertFalse(cmd.contains("'com.agate.gamebooster/"))
    }
}
