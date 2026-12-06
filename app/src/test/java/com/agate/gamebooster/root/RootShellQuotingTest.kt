package com.agate.gamebooster.root

import org.junit.Assert.assertEquals
import org.junit.Test

class RootShellQuotingTest {

    @Test
    fun safelyQuotesSingleQuotesAndShellMetacharacters() {
        assertEquals("'simple'", RootManager.quoteShellArg("simple"))
        assertEquals("'a'\"'\"'b'", RootManager.quoteShellArg("a'b"))
        assertEquals("'\$(rm -rf /);`id`'", RootManager.quoteShellArg("\$(rm -rf /);`id`"))
        assertEquals("'com.pkg/com.pkg.Main\$Inner'", RootManager.quoteShellArg("com.pkg/com.pkg.Main\$Inner"))
    }
}
